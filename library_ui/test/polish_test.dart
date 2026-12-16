import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final bus = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final requests = <Map>[];
  Future<Store> show(
    WidgetTester t,
    Widget Function(Store) screen, {
    bool off = false,
  }) async {
    requests.clear();
    bus.setMockMethodCallHandler(Store.channel, (call) async {
      if (call.method == 'works' || call.method == 'creators') {
        requests.add(call.arguments as Map);
        return [];
      }
      if (call.method == 'home')
        return {
          'stats': {
            'works': 20000,
            'photoWorks': 4,
            'photoBytes': 1048576,
            'bytes': 127000000000,
          },
          'recent': [],
          'collections': [],
        };
      return null;
    });
    t.view.physicalSize = const Size(360, 780);
    t.view.devicePixelRatio = 1;
    final store = Store();
    if (off) store.appearance['motion'] = 'off';
    addTearDown(() async {
      await t.pumpWidget(const prism.PrismApp());
      store.dispose();
      t.view.reset();
      bus.setMockMethodCallHandler(Store.channel, null);
    });
    await t.pumpWidget(
      prism.PrismApp(
        localizationsDelegates: const [LibraryUiDelegate()],
        builder: (context, child) => prism.ViewScope(
          size: MediaQuery.sizeOf(context),
          isMobile: true,
          child: child!,
        ),
        home: screen(store),
      ),
    );
    await t.pumpAndSettle();
    return store;
  }

  testWidgets(
    'Changing categories is idempotent, filters reverse without extra queries',
    (t) async {
      await show(t, (s) => WorkPage(store: s));
      expect(requests, hasLength(1));
      await t.tap(find.text('全部'));
      await t.pumpAndSettle();
      expect(requests, hasLength(1));
      await t.tap(find.text('实况'));
      await t.pumpAndSettle();
      expect(requests.last['kind'], 'motion');
      await t.tap(find.text('筛选'));
      await t.pump();
      await t.pump(const Duration(milliseconds: 80));
      final box = find.byKey(const ValueKey('media-filters'));
      final mid = t.getSize(box).height;
      expect(mid, greaterThan(0));
      await t.tap(find.text('筛选'));
      await t.pump();
      await t.pump(const Duration(milliseconds: 80));
      expect(t.getSize(box).height, lessThan(mid));
      await t.pumpAndSettle();
      expect(find.text('全部日期'), findsNothing);
      expect(requests, hasLength(2));
      expect(t.takeException(), isNull);
    },
  );

  testWidgets(
    'No motion opens immediately and category changes keep collection scope',
    (t) async {
      await show(t, (s) => WorkPage(store: s, collection: 8), off: true);
      await t.tap(find.text('筛选'));
      await t.pump();
      expect(find.text('全部日期'), findsOneWidget);
      await t.tap(find.text('细分类型'));
      await t.pumpAndSettle();
      await t.tap(find.text('纯静态图集'));
      await t.pumpAndSettle();
      expect(requests.last['collection'], 8);
      expect(requests.last['kind'], 'staticAlbum');
      await t.tap(find.text('重置'));
      await t.pumpAndSettle();
      expect(requests.last['collection'], 8);
      expect(requests.last['kind'], '');
      expect(t.takeException(), isNull);
    },
  );

  testWidgets('Creator segments send a single scoped filter each', (t) async {
    await show(t, (s) => CreatorPage(store: s));
    await t.tap(find.text('已置顶'));
    await t.pumpAndSettle();
    expect(requests.last['filter'], 'pinned');
    await t.tap(find.text('已收藏'));
    await t.pumpAndSettle();
    expect(requests.last['filter'], 'favorite');
    expect(requests, hasLength(3));
  });

  testWidgets('Storage row opens the exact matching category', (t) async {
    await show(t, (s) => Dashboard(store: s, show: (_) {}));
    expect(find.text('1.00 MiB'), findsOneWidget);
    await t.tap(find.text('1.00 MiB'));
    await t.pumpAndSettle();
    expect(requests.single['kind'], 'photosOnly');
    expect(t.takeException(), isNull);
  });
}
