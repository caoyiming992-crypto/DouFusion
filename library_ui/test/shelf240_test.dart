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
    testWidgets('real shelf + shortcuts + local history + settings + dock at $width × $height',(t)async{
      var requests=0;String quick="";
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
          case 'works':
            if(p?['rule'] case {'q': final String text})quick=text;
            return [work];
          case 'mode240':return {...mode,'active':automatic};
          case 'overview240':return overview;
          case 'aiAction':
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
      Future<void> tap(String text) async{
        final target=find.text(text);
        if(target.hitTestable().evaluate().isEmpty){
          await t.ensureVisible(target.first);await t.pumpAndSettle();
        }
        final locate=target.hitTestable().first;
        await t.tap(locate);await t.pumpAndSettle();
        expect(t.takeException(),isNull);
      }
      final tabTop=t.getTopLeft(find.text('作品').hitTestable().last).dy;
      final firstTag=t.getBottomLeft(find.text('汽车').first).dy;
      expect(firstTag,lessThan(tabTop-24),reason:'a shortcut must clear the floating dock at $width');
      await tap('汽车');
      expect(find.text('移除分组'),findsOneWidget);
      expect(find.text('汽车 · 汽车'),findsNothing);
      await t.binding.handlePopRoute();await t.pumpAndSettle();
      await tap('分析历史 5 件');
      expect(requests,1);
      expect(find.text('分析任务'),findsOneWidget);
      expect(find.textContaining('506'),findsWidgets);
      await tap('标签');expect(find.text('按标签找作品'),findsOneWidget);
      if(width==393){
        final field=find.byType(EditableText).hitTestable().first;
        await t.enterText(field,'  公路  ');await t.pump();
        expect(find.text('搜索作品'),findsOneWidget);
        await t.tap(find.text('搜索作品'));await t.pumpAndSettle();
        expect(quick,'公路');
        await t.binding.handlePopRoute();await t.pumpAndSettle();
      }
      await tap('我的审美');expect(find.text('从我的纠正中学习'),findsOneWidget);
      await tap('作品');expect(find.text('新下载自动打标签'),findsOneWidget);
      expect(requests,1);
      expect(automatic,true);
      expect(opened,false);
    });
  }

  testWidgets('suggestion enters editor as one explicit choice, not a confirmed label',(t)async{
    final row={'id':3,'kind':'image','title':'近例','labels':['车辆']};
    var saved=false;
    bus.setMockMethodCallHandler(Store.channel,(call)async{
      final p=call.arguments as Map?;
      switch(call.method){
        case 'appearance':return {'motion':'off','quality':'off'};
        case 'works':return [row];
        case 'mode240':return {'mode':'local','active':true};
        case 'overview240':return {};
        case 'localDetail':return row;
        case 'groupCenter':return {'tags':[],'shortcuts':{'limit':4,'all':false}};
        case 'aiDetail':return {'lanes':[{'provider':'本机','status':'完成'}],
          'visible':['车辆',if(saved)'示例甲'],
          'hits':[if(saved){'tag':'示例甲','manual':1}],
          // AiReview.detail merges eligible neighbors into the candidate set.
          'review':{'candidates':[if(!saved){'tag':'示例甲','name':'示例甲','why':'三条正例','rank':1}],
            'neighbors':[
            if(!saved){'tag':'示例甲','eligible':true,'why':'三条正例'},
            {'tag':'示例乙','eligible':false}
          ]}};
        case 'catalog231':return {'words':[{'tag':'示例甲','name':'示例甲'}],'learn':true,'current':[]};
        case 'aiAction':
          expect(p!['action'],'edit231');
          expect(p['ids'],[3]);expect(p['changes'],{'示例甲':1});
          saved=true;return {'saved':true,'message':'已记录 1 项','batch':22};
      }
      return null;
    });
    t.view.devicePixelRatio=1;t.view.physicalSize=const Size(393,850);
    addTearDown(()async{await t.pumpWidget(const SizedBox());t.view.reset();bus.setMockMethodCallHandler(Store.channel,null);});
    await t.pumpWidget(const LibraryApp());await t.pumpAndSettle();
    await t.tap(find.byType(Art).hitTestable().first);await t.pumpAndSettle();
    expect(find.text('作品标签 · 1'),findsOneWidget);expect(find.textContaining('示例乙'),findsNothing);
    await t.tap(find.text('建议 · 示例甲'));await t.pumpAndSettle();
    expect(find.text('人工标注 · 1'),findsOneWidget);
    expect(saved,isFalse);
    await t.tap(find.text('保存 · 1 件'));await t.pumpAndSettle();
    expect(saved,isTrue);
    await t.tap(find.text('好'));await t.pumpAndSettle();
    expect(find.text('✓ 示例甲'),findsOneWidget);
    expect(find.text('建议 · 示例甲'),findsNothing);
  });
  for (final practice in [true,false]) {
    testWidgets('record receipt advances practice or closes editor (practice=$practice)',(t) async {
      var edits=0;bool undone=false;
      final work={'id':7,'kind':'video','title':'课堂测试','author':'匿名作品','labels':['车辆'],'duration':11000};
      bus.setMockMethodCallHandler(Store.channel,(call) async{
        final p=call.arguments as Map?;
        switch(call.method){
          case 'appearance':return {'motion':'off','quality':'off'};
          case 'home':return {'recent':[work],'stats':{'works':1}};
          case 'works':return [work];
          case 'mode240':return {'mode':'local','active':true};
          case 'overview240':return {};
          case 'groupCenter':return {'tags':[],'shortcuts':{'limit':4,'all':false}};
          case 'summary240':return {'practice':1,'items':[],'learning':true};
          case 'train23':return {'work':7,'video':true,'positions':[{'item':7,'ms':500}],'queue':edits>0?[]:[{'work':7,'verify':0}]};
          case 'aiFrame':return base64Decode('iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFklEQVR4nGNQD0h+7hPFwMDAcClPHAAb9QO/rNZ0kAAAAABJRU5ErkJggg==');
          case 'catalog231':return {'title':'课堂测试','words':[{'tag':'汽车','name':'汽车','n':1},{'tag':'车辆','name':'车辆','n':1}],
            'version':undone?'edited':'initial',
            'learn':true,'current':[{'tag':'车辆','manual':practice?(undone?-1:1):0}]};
          case 'aiAction':
            if(p?['action']=='undo'){undone=true;return '已撤销';}
            expect(p!['action'],'edit231');
            expect(p['version'],practice?'edited':'initial');
            expect(p['advance'],practice);
            expect(p['ids'],[7]);expect(p['teach'],true);
            expect(p['changes'],{'汽车':1});
            expect(p['receipt'],isTrue);edits++;return {'saved':true,'batch':91,'message':'已记录 1 项 · 1 项已用于学习'};
        }
        return null;
      });
      t.view.devicePixelRatio=1;t.view.physicalSize=const Size(360,760);
      addTearDown(()async{await t.pumpWidget(const SizedBox());t.view.reset();bus.setMockMethodCallHandler(Store.channel,null);});
      await t.pumpWidget(const LibraryApp());await t.pumpAndSettle();
      Future<void> tap(String s) async {
        final f=find.text(s).first;await t.ensureVisible(f);await t.pumpAndSettle();await t.tap(f);await t.pumpAndSettle();
        expect(t.takeException(),isNull);
      }
      if(practice){
        await tap('我的审美');
        await tap('继续练习');
        for(int n=0;n<30&&find.text('保存并下一件').evaluate().isEmpty;n++){
          await t.runAsync(()=>Future<void>.delayed(const Duration(milliseconds:12)));
          await t.pumpAndSettle();
        }
        expect(find.text('保存并下一件'),findsOneWidget);
        expect(t.widgetList<RawImage>(find.byType(RawImage)).any((r)=>r.image!=null),isTrue);
        await tap('撤销');
        expect(undone,isTrue);
        for(int k=0;k<30&&find.text('排除 · 车辆').evaluate().isEmpty;k++){
          await t.runAsync(()=>Future<void>.delayed(const Duration(milliseconds:12)));
          await t.pumpAndSettle();
        }
        expect(find.text('排除 · 车辆'),findsWidgets);
      }
      else{await t.longPress(find.byType(Art).hitTestable().first);await t.pumpAndSettle();}
      await tap('汽车');await tap(practice?'保存并下一件':'保存 · 1 件');
      expect(edits,1);
      expect(find.text('搜索标签、别名或新建'),findsNothing);
      expect(find.text(practice?'本轮结束 · 人工决定已保存':'已记录 1 项 · 1 项已用于学习'),findsOneWidget);
    });
  }
}
