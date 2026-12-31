import 'package:flutter_test/flutter_test.dart';
import 'package:flutter/widgets.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
 testWidgets('Offline model inventory, unified mode, one-use retention, no automatic cloud', (t)async{
  final bus=TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  var raw='off';
  final calls=<String>[];
  bus.setMockMethodCallHandler(Store.channel,(call)async{
    if(call.method=='aiSettings')return {'mode':'both','modelStates':{'SigLIP 2':'已内置 · 已执行','Marqo FashionCLIP':'已内置 · 未加载',
      'SegFormer B0':'已内置 · 未加载','Pose Lite':'已内置 · 已执行','Hand':'已内置 · 未加载'},'device':true,'outfit':true,'segment':true,'active':true,
      'provider':'DeepSeek','pipeline':'local revision','rawMode':raw,'rawBytes':4123};
    if(call.method=='aiAction'){
      final p=call.arguments as Map;
      calls.add(p['action']);
      if(p['action']=='rawMode')raw=p['value'];
      return '已更新';
    }
    return null;
  });
  final s=Store();
  s.appearance['motion']='off';
  addTearDown(()async{await t.pumpWidget(const SizedBox());s.dispose();bus.setMockMethodCallHandler(Store.channel,null);t.view.reset();});
  t.view.devicePixelRatio=1;t.view.physicalSize=const Size(360,780);
  await t.pumpWidget(prism.PrismApp(localizationsDelegates:const [LibraryUiDelegate()],
    builder:(c,child)=>prism.ViewScope(size:MediaQuery.sizeOf(c),isMobile:true,child:child!),home:AiPage(s)));
  await t.pumpAndSettle();
  Future<void> press(String k) async{
    final f=find.text(k);await t.ensureVisible(f);await t.pumpAndSettle();await t.tap(f);await t.pumpAndSettle();
    expect(t.takeException(),isNull);
  }
  expect(find.text('本机 + DeepSeek'),findsOneWidget);
  await press('本地视觉模型');
  expect(find.textContaining('Pose Lite'),findsOneWidget);
  expect(find.textContaining('SegFormer'),findsWidgets);expect(find.textContaining('Marqo'),findsWidgets);
  await t.binding.handlePopRoute();await t.pumpAndSettle();
  await t.scrollUntilVisible(find.text('保留 AI 原文'),275,scrollable:find.byType(Scrollable).first,maxScrolls:12);
  await press('保留 AI 原文');await press('只留下一次');
  expect(raw,'once');expect(calls,['rawMode']);
 });
}
