import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  testWidgets('each quote reason opens exactly the roots it counted', (t) async {
    const size = Size(360, 780);
    await t.binding.setSurfaceSize(size);
    final bus = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    const buckets = {
      '已标注':[2,1], '验证保留':[3], '已隔离':[4], '已忽略':[5], '原件不可用':[6],
      '完成':[7], '未处理':[8], '正在练习':[9],
    };
    final views=<List<int>>[];
    var charged=0;
    bus.setMockMethodCallHandler(Store.channel,(call) async {
      switch(call.method){
        case 'aiSettings':return {'provider':'OpenAI'};
        case 'plan231':return {
          'buckets':{for (final e in buckets.entries)e.key:e.value.length},
          'members':buckets,'ids':[8],'can':1,'ready':true,'stamp':'fixture',
        };
        case 'works':
          views.add((call.arguments['orderIds'] as List).cast<int>());
          return <Map>[];
        case 'aiAction':charged++;
      }
      return null;
    });
    final store = Store();
    addTearDown(()async{
      await t.pumpWidget(const SizedBox());
      bus.setMockMethodCallHandler(Store.channel,null);
      await t.binding.setSurfaceSize(null);
    });
    await t.pumpWidget(prism.PrismApp(
      localizationsDelegates: const [LibraryUiDelegate()],
      builder:(context, child)=>prism.ViewScope(size:size,isMobile:true,child:child!),
      home:AiPage(store,panel:'历史作品分析'),
    ));
    await t.pumpAndSettle();
    Future<void> tap(String name)async{
      for(int i=0;i<6&&find.text(name).evaluate().isEmpty;i++){
        await t.dragFrom(const Offset(180,500),const Offset(0,-295));
        await t.pumpAndSettle();
      }
      expect(find.text(name),findsAtLeastNWidgets(1),reason:name);
      final f=find.text(name).last;
      await t.ensureVisible(f);await t.pumpAndSettle();
      await t.tap(f);await t.pumpAndSettle();
    }
    await tap('选择条数与报价');
    for(final e in buckets.entries){
      await tap(e.key);
      expect(views.last,e.value);
      expect(find.byType(WorkPage),findsOneWidget);
      Navigator.of(t.element(find.byType(WorkPage))).pop();
      await t.pumpAndSettle();
      expect(find.text('范围明细 · 9 件'),findsOneWidget);
      expect(t.takeException(),isNull);
    }
    expect(charged,0);
    await t.pumpWidget(const SizedBox());
    store.dispose();
  });
}
