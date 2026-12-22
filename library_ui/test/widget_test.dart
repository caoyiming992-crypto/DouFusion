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

  testWidgets('Paused library drops unused thumbnails and keeps its navigation state', (tester) async {
    messenger.setMockMethodCallHandler(Store.channel, (call) async => null);
    final store = Store();
    final binding = tester.binding;
    binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    Store.thumbCache[12] = Future.value(null);
    store.appearance['quality'] = 'standard';
    binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    expect(Store.thumbCache, hasLength(1));
    binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    expect(Store.thumbCache, isEmpty);
    expect(store.appearance['quality'], 'standard');
    binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    store.dispose();
  });

  testWidgets(
    'Creator rows display a public handle and hide internal identity',
    (tester) async {
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method != 'creators') return null;
        return [
          {
            'key': 'DOUYIN:internal_x',
            'id': 'internal_x',
            'name': '公开博主',
            'publicId': 'name.888',
            'works': 2,
          },
          {
            'key': 'DOUYIN:internal_y',
            'id': 'internal_y',
            'name': '历史博主',
            'publicId': '',
            'works': 1,
          },
        ];
      });
      final store = Store();
      await tester.pumpWidget(
        prism.PrismApp(
          localizationsDelegates: const [LibraryUiDelegate()],
          builder: (context, child) => prism.ViewScope(
            size: MediaQuery.sizeOf(context),
            isMobile: true,
            child: child!,
          ),
          home: CreatorPage(store: store),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('公开博主'), findsOneWidget);
      expect(find.text('历史博主'), findsOneWidget);
      expect(find.textContaining('@name.888'), findsOneWidget);
      expect(find.textContaining('internal_'), findsNothing);
      await tester.pumpWidget(const prism.PrismApp());
      store.dispose();
    },
  );

  test(
    'Shared covers reuse an in-flight request and retry missing cache entries',
    () async {
      var calls = 0;
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'thumb') calls++;
        return null;
      });
      final first = Store.thumb(1, 'file');
      final second = Store.thumb(2, 'file');
      expect(identical(first, second), true);
      await first;
      await Store.thumb(2, 'file');
      expect(calls, 2);
    },
  );

  test(
    'An inactive library feed coalesces three invalidations into one reload',
    () async {
      var queries = 0;
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method != 'works') return null;
        queries++;
        return [];
      });
      final store = Store();
      final feed = PageFeed(
        store,
        'works',
        400,
        (tables) => tables.contains('resources'),
      );
      await Future<void>.delayed(Duration.zero);
      expect(queries, 1);
      feed.setVisible(false);
      for (var i = 0; i < 3; i++) {
        store.changes.value = {'resources', '$i'};
      }
      await Future<void>.delayed(Duration.zero);
      expect(queries, 1);
      feed.setVisible(true);
      await Future<void>.delayed(Duration.zero);
      expect(queries, 2);
      feed.dispose();
      store.dispose();
    },
  );

  testWidgets(
    'Confirm dispatches one parse before painting the new route and owns cancellation',
    (tester) async {
      const url = 'https://v.douyin.com/controlled-work/';
      final requests = <int>[];
      final cancelled = <int>[];
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'resolveWorkLink') {
          expect(call.arguments['link'], url);
          requests.add(call.arguments['request'] as int);
          return {'title': 'first result', 'kind': '图集', 'key': 'k'};
        }
        if (call.method == 'cancelWorkLink')
          cancelled.add(call.arguments['request'] as int);
        return null;
      });
      final store = Store();
      store.appearance = {
        ...store.appearance,
        'motion': 'off',
        'quality': 'off',
      };
      await tester.pumpWidget(
        prism.PrismApp(
          localizationsDelegates: const [LibraryUiDelegate()],
          builder: (context, child) => prism.ViewScope(
            size: MediaQuery.sizeOf(context),
            isMobile: true,
            child: child!,
          ),
          home: Dashboard(store: store, show: (_) {}),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('解析链接'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(EditableText).last, url);
      await tester.pump();
      expect(requests, isEmpty);
      await tester.tap(find.text('确定'));
      await tester.idle();
      expect(requests, hasLength(1));
      await tester.pumpAndSettle();
      expect(find.text('first result'), findsOneWidget);
      expect(requests, hasLength(1));
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      expect(cancelled, requests);
      await tester.pumpWidget(const prism.PrismApp());
      store.dispose();
    },
  );
}
