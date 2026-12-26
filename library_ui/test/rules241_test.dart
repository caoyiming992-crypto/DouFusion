import 'dart:convert';
import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main(){
  TestWidgetsFlutterBinding.ensureInitialized();
  final bus=TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  for(final (width,height,brightness,scale) in [
    (360,760,Brightness.light,1.0),
    (393,850,Brightness.dark,1.32),
    (430,890,Brightness.light,1.5),
    (802,360,Brightness.dark,1.08)
  ]){
    testWidgets('rules dry-run from actual shelf from shelf at $width × $height',(t)async{
      Map? preview;String token='';
      final calls=<String>[];
      final work={'id':7,'kind':'video','title':'课堂测试','author':'匿名作品','labels':['公路','汽车'],'duration':11000,'analysis':'完成'};
      final overview={'waiting':506,'running':1,'attention':24,'ended':0,'eligible':5,'learn':2};
      final mode={'mode':'local','provider':'DeepSeek','active':true,'allowed':false};
      bus.setMockMethodCallHandler(Store.channel,(call)async{
        calls.add(call.method);
        final p=call.arguments as Map?;
        switch(call.method){
          case 'appearance':return {'motion':'off','quality':'off','accent':'#A950BD'};
          case 'home':return {'recent':[work],'stats':{'works':1},'collections':[]};
          case 'works':return [work];
          case 'mode240':return mode;
          case 'overview240':return overview;
          case 'tagShelf':return {'tags':[{'tag':'汽车','n':1,'count':1,'cover':7}]};
          case 'rules241':
            if(p?['work']!=7)return {'rules':[]};
            final saved={'tree':['all','m|汽车'],'tags':['公路'],'auto':true,'scope':'work','name':'初次判断'};
            return {'rules':[{'id':'r','enabled':1,'rev':2,'live':1,'bound':1,'matches':1,'spec':jsonEncode({...saved,'name':'新草稿','auto':false})}],
              'proofs':[{'id':'r','rev':1,'spec':jsonEncode(saved),'result':jsonEncode({'reason':'手标证据来自原规则'})}]};
          case 'dryScope':return {'all':5};
          case 'ruleHint241':return {'note':'按本机视觉证据判断'};
          case 'aiAction':
            expect(p?['action'],'dry241');
            expect(p?['key'],'start');
            preview=p?['spec']; token=p?['token'];
            return '试运行 5 件 · 不修改正式标签';
          case 'dry241':return {'tasks':[{'token':token,'batch':1,'spec':jsonEncode(preview),'stage':'试运行','state':'可应用','total':5,'tested':5}],
            'counts':[{'category':'保持','n':5,'added':0,'removed':0}],
            'items':[{'id':7,'result':jsonEncode({'state':'保持','hints':['公路'],'reason':'本机证据'})}]};
          case 'catalog231':return {'words':[for(final tag in ['汽车','公路']){'tag':tag,'name':tag,'n':1}]};
        }
        return null;
      });
      t.view.devicePixelRatio=1;
      t.view.physicalSize=Size(width.toDouble(),height.toDouble());
      t.platformDispatcher.textScaleFactorTestValue=scale;
      t.platformDispatcher.platformBrightnessTestValue=brightness;
      addTearDown(()async{
        await t.pumpWidget(const SizedBox());
        t.view.reset();
        t.platformDispatcher.clearAllTestValues();
        bus.setMockMethodCallHandler(Store.channel,null);
      });
      await t.pumpWidget(const LibraryApp());
      await t.pumpAndSettle();
      expect(t.takeException(),isNull);
      expect(find.text('新下载自动打标签'),findsOneWidget);
      expect(find.textContaining('本机'),findsWidgets);
      expect(calls,contains('works'));
      expect(find.byType(prism.NavigationDock),findsNothing);
      Future<void> reveal(Finder target)async{
        for(int turn=0;turn<10&&target.evaluate().isEmpty;turn++){
          await t.drag(find.byType(ListView).hitTestable().last,const Offset(0,-160));
          await t.pumpAndSettle();
        }
      }
      Future<void> tap(String text) async{
        final target=find.text(text);
        await reveal(target);
        if(target.hitTestable().evaluate().isEmpty){
          await t.ensureVisible(target.first);await t.pumpAndSettle();
        }
        final locate=target.hitTestable().first;
        await t.tap(locate);await t.pumpAndSettle();
        expect(t.takeException(),isNull);
      }
      await tap('标签');
      await tap('识别规则');
      final shelf=find.byType(RulePage241);
      final from=t.widget<RulePage241>(shelf);
      final nav=Navigator.of(t.element(shelf));
      nav.push(PageRouteBuilder(pageBuilder:(c,a,b)=>RulePage241(from.store,ids:const [7])));
      await t.pumpAndSettle();
      expect(find.text('本作依据 · v1 · 初次判断'),findsOneWidget);
      expect(find.text('手标证据来自原规则'),findsOneWidget);
      expect(find.text('新草稿'),findsOneWidget);
      nav.pop();await t.pumpAndSettle();
      await tap('新建');
      await tap('选择输出标签');
      await tap('公路');
      await tap('确定选择');
      await tap('加条件');
      await tap('本机画面');
      await tap('汽车');
      await tap('确定选择');
      await tap('试一下');
      await tap('最近 5 件');
      expect(preview?['tree'],['all','v|汽车']);
      expect(preview?['tags'],['公路']);
      expect(preview?['auto'],false);
      expect(find.text('本机试运行'),findsOneWidget);
      expect(find.text('应用到这批'),findsOneWidget);
      expect(calls.where((v)=>v=='aiAction').length,1);
    });
  }
}
