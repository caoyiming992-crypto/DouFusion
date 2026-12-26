import 'package:flutter_test/flutter_test.dart';
import 'package:flutter/widgets.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(Store.channel, null));
  for (final dark in [true, false]) {
    testWidgets(
      'Prism settings at 360, large type, provider isolation and offline storage $dark',
      (t) async {
        t.view.physicalSize = const Size(360, 780);
        t.view.devicePixelRatio = 1;
        addTearDown(t.view.resetPhysicalSize);
        addTearDown(t.view.resetDevicePixelRatio);
        t.platformDispatcher.platformBrightnessTestValue = dark
            ? Brightness.dark
            : Brightness.light;
        addTearDown(t.platformDispatcher.clearPlatformBrightnessTestValue);
        var provider = 'OpenAI';
        var precision = '均衡';
        final requests = <String>[];
        messenger.setMockMethodCallHandler(Store.channel, (call) async {
          if (call.method == 'aiSettings')
            return {
              'provider': provider,
              'hasKey': provider == 'OpenAI',
              'model': provider == 'OpenAI' ? 'gpt-6-luna' : 'deepseek-flash',
            };
          if (call.method == 'ruleInfo') return {'profile': precision};
          if (call.method == 'previewSettings')
            return {'mode': 2, 'quality': 78, 'count': 4, 'bytes': 8192};
          if (call.method == 'aiAction') {
            if (call.arguments['action'] == 'precision') {
              precision = call.arguments['value'];
            }
            requests.add(call.arguments['action']);
            if (call.arguments['action'] == 'switch')
              provider = call.arguments['value'];
            return '已更新';
          }
          return null;
        });
        final store = Store();
        store.appearance['quality'] = dark ? 'ultra' : 'off';
        Widget app(Widget page) => prism.PrismApp(
          localizationsDelegates: const [LibraryUiDelegate()],
          builder: (context, child) => prism.ViewScope(
            size: MediaQuery.sizeOf(context),
            isMobile: true,
            child: MediaQuery(
              data: MediaQuery.of(context)
                  .copyWith(textScaler: const TextScaler.linear(1.28)),
              child: child!,
            ),
          ),
          home: page,
        );
        await t.pumpWidget(app(AiPage(store)));
        await t.pumpAndSettle();
        expect(find.textContaining('••••'), findsOneWidget);
        await t.tap(find.text('DeepSeek').first);
        await t.pumpAndSettle();
        expect(find.text('未配置'), findsOneWidget);
        await t.tap(find.text('API 密钥'));
        await t.pumpAndSettle();
        expect(find.text('填写个人 API Key'), findsOneWidget);
        await t.binding.handlePopRoute();
        await t.pumpAndSettle();
        await t.scrollUntilVisible(
          find.text('高级设置'),
          240,
          scrollable: find.byType(Scrollable).first,
        );
        await t.ensureVisible(find.text('高级设置'));
        await t.pumpAndSettle();
        await t.tap(find.text('高级设置').hitTestable());
        await t.pumpAndSettle();
        expect(find.text('思考模式'), findsOneWidget);
        expect(requests, ['switch']);
        await t.scrollUntilVisible(
          find.text('查看与更新单价'),
          450,
          scrollable: find.byType(Scrollable).first,
        );
        await t.pumpAndSettle();
        expect(find.text('查看与更新单价').hitTestable(), findsOneWidget);
        await t.tap(find.text('查看与更新单价'));
        await t.pumpAndSettle();
        await t.scrollUntilVisible(
          find.text('空闲输出'),
          350,
          scrollable: find.byType(Scrollable).first,
        );
        await t.pumpAndSettle();
        expect(t.takeException(), isNull);
        await t.pumpWidget(const prism.PrismApp());
        await t.pumpWidget(app(AiPage(store, panel: '高级设置')));
        await t.pumpAndSettle();
        await t.tap(find.text('标签规则与抽帧').hitTestable());
        await t.pumpAndSettle();
        await t.tap(find.text('四帧').hitTestable());
        await t.pumpAndSettle();
        expect(precision, '四帧');
        expect(requests.last, 'precision');
        expect(find.textContaining('重复帧不会补足'), findsOneWidget);
        expect(t.takeException(), isNull);
        await t.binding.handlePopRoute();
        await t.pumpAndSettle();
        await t.pumpWidget(const prism.PrismApp());
        await t.pumpWidget(app(PreviewSettings(store)));
        await t.pumpAndSettle();
        expect(find.text('完整副本和预览'), findsOneWidget);
        expect(find.text('应用锁'), findsOneWidget);
        await t.pumpWidget(const prism.PrismApp());
        store.dispose();
      },
    );
  }
}
