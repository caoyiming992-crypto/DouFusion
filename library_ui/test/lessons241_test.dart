import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main(){
  TestWidgetsFlutterBinding.ensureInitialized();
  final bus=TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  testWidgets('DF250-073 one local action imports only authorized samples then fills unmarked works',(t)async{
    final store=Store();
    final actions=<Map>[];
    bus.setMockMethodCallHandler(Store.channel,(call)async{
      if(call.method=='study241')return {'version':9,'enabled':true,'personal':true,
        'held':2,'legacy':4,'works':12,'votes':18,'blocked':{'独立验证':2},'status':{}};
      if(call.method=='aiAction'){
        actions.add(call.arguments);return '已安排本机整理';
      }
      return null;
    });
    addTearDown(()async{await t.pumpWidget(const SizedBox());store.dispose();bus.setMockMethodCallHandler(Store.channel,null);});
    await t.pumpWidget(prism.PrismApp(
      localizationsDelegates: const [LibraryUiDelegate()],
      builder:(c,child)=>prism.ViewScope(size:MediaQuery.sizeOf(c),isMobile:true,child:child!),
      home:StudyPage241(store,organize:true)));
    await t.pumpAndSettle();
    final start=find.text('开始学习并补标');
    for(int n=0;n<8&&start.hitTestable().evaluate().isEmpty;n++){
      await t.drag(find.byType(ListView).hitTestable().last,const Offset(0,-180));
      await t.pumpAndSettle();
    }
    expect(start.hitTestable(),findsOneWidget);
    await t.tap(start);await t.pumpAndSettle();
    expect(actions.single,{'action':'study241','key':'begin','value':'unmarked','version':9,'legacy':false,'hold':false});
  });
  for(final (width,height,brightness,scale) in [
    (360,760,Brightness.light,1.0),
    (393,850,Brightness.dark,1.32),
    (430,890,Brightness.light,1.5),
    (802,360,Brightness.dark,1.08)
  ]){
    testWidgets('history study flow from shelf at $width × $height',(t)async{
      var requests=0,version=1; var started=false;
      var automatic=true;
      var opened=false;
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
          case 'mode240':return {...mode,'active':automatic};
          case 'overview240':return overview;
          case 'study241':return {
            'version':version,'works':8,'votes':10,'learned':1,'pending':9,'legacy':4,'held':2,'enabled':true,'blocked':{'旧版用途不明':4,'独立验证':2},
            'status':started?{'state':'运行','mode':'all','phase':5,'title':'补全遗漏标签','loaded':5,'total':8,'done':6,'activeMs':4200,'suggested':2,'added':1}:{}};
          case 'aiAction':
            if(p?['action']=='study241'){
              expect(p!['version'],2);expect(p['key'],'begin');expect(p['value'],'all');
              expect(p['hold'],false);expect(p['legacy'],false);
              requests++;started=true;return '已安排本机整理';
            }
            if(p!['action']=='startLocal'){requests++;return '新增 5 件 · 本机队列 506 件 · 免费';}
            if(p['action']=='mode240'){automatic=p['value'];return '已更新';}
          case 'tasks231':return {'overview':overview,'items':[{'work':7,'text':'课堂测试','status':'提取中','priority':0,'provider':'本机','lanes':[{'provider':'本机','status':'提取中'}]}]};
          case 'groupCenter':return {'tags':[{'tag':'汽车','cover':7,'count':1}],'shortcuts':{'limit':4,'all':false}};
          case 'local23':return {'learn':true,'stats':{},'history':{}};
          case 'events231':return [];
          case 'catalog231':return {'words':[{'tag':'汽车','name':'汽车','n':1}]};
          case 'groupPreview':return {'count':1};
          case 'summary240':return {'items':[]};
          case 'open':opened=true;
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
      await tap('我的审美');
      await tap('学习全部历史标注');
      expect(find.text('历史标注'),findsOneWidget);
      expect(find.textContaining('8 件作品'),findsOneWidget);
      await reveal(find.textContaining('转入旧标注'));
      expect(find.textContaining('转入旧标注'),findsOneWidget);
      await tap('转入旧标注 · 4 件');
      await tap('把独立验证转为学习 · 2 件');
      version=2;
      await t.tap(find.bySemanticsLabel('刷新').hitTestable().first);await t.pumpAndSettle();
      await reveal(find.textContaining('请重新选择转入范围'));
      expect(find.textContaining('请重新选择转入范围'),findsOneWidget);
      await tap('全库智能整理');
      await tap('学习全部历史标注');
      await t.drag(find.byType(ListView).hitTestable().last,const Offset(0,1200));await t.pumpAndSettle();
      expect(started,true);
      expect(requests,1);
      expect(find.textContaining('补全遗漏标签'),findsOneWidget);
      expect(find.textContaining('处理 6 / 8'),findsOneWidget);
      expect(find.textContaining('5 件进入学习'),findsOneWidget);
      expect(opened,false);
      await t.binding.handlePopRoute();
      await t.pumpAndSettle();
      expect(t.takeException(),isNull);
    });
  }
}
