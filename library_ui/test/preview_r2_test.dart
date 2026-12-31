import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final bus=TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => bus.setMockMethodCallHandler(Store.channel, null));
  testWidgets('Only repaired work and its cover alias are evicted', (tester) async {
    final calls=<int>[];
    bus.setMockMethodCallHandler(Store.channel,(call) async {
      if(call.method=='thumb'){
        calls.add(call.arguments['id'] as int);
        return Uint8List.fromList([1,2,3]);
      }
      return null;
    });
    final store=Store();
    addTearDown(store.dispose);
    await Store.thumb(73,'album');
    await Store.thumb(74,null);
    await Store.thumb(75,'unchanged');
    await bus.handlePlatformMessage(Store.channel.name,
      Store.channel.codec.encodeMethodCall(const MethodCall('changed',['preview:73','preview:74','preview_frames'])),(_){});
    await Store.thumb(73,'album');
    await Store.thumb(74,null);
    await Store.thumb(75,'unchanged');
    expect(calls,[73,74,75,73,74]);
  });
  testWidgets('Repair reports missing and failed sources separately without enabling full copies',(tester) async {
    await tester.binding.setSurfaceSize(const Size(360,760));
    addTearDown(()=>tester.binding.setSurfaceSize(null));
    final calls=<String>[];
    final state=<String,Object?>{'mode':1,'done':5,'added':2,'skipped':2,'missing':1,'finished':true,
      'issues':[{'work':1,'kind':'照片','title':'测试图集','reason':'读取权限不足'}]};
    bus.setMockMethodCallHandler(Store.channel,(call) async {
      if(call.method=='previewSettings')return state;
      if(call.method=='previewAction'){
        calls.add(call.arguments['action'] as String);
        state.addAll({'backfill':true,'done':0,'total':2,'added':0,'skipped':0,'wait':'下载优先'});
        return true;
      }
      return null;
    });
    final store=Store();
    addTearDown(store.dispose);
    await tester.pumpWidget(prism.PrismApp(localizationsDelegates:const [LibraryUiDelegate()],
      builder:(c,child)=>prism.ViewScope(size:MediaQuery.sizeOf(c),isMobile:true,child:child!),
      home:PreviewSettings(store,repair:true)));
    await tester.pumpAndSettle();
    expect(find.textContaining('缺源 1 · 失败 1'),findsOneWidget);
    expect(find.textContaining('读取权限不足'),findsOneWidget);
    await tester.tap(find.text('只重试未补存的文件'));
    await tester.pumpAndSettle();
    expect(calls,['retry']);
    expect(find.textContaining('下载优先'),findsOneWidget);
    expect(find.textContaining('0/2'),findsOneWidget);
    expect(tester.takeException(),isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
