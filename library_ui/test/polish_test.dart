import 'package:flutter/widgets.dart';
import 'package:flutter/services.dart';
import 'package:prism_ui/prism_list.dart';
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
    List<RowData> workRows = const [],
    Object? Function(String, Map)? queue,
  }) async {
    requests.clear();
    bus.setMockMethodCallHandler(Store.channel, (call) async {
      if (queue != null && call.method.startsWith('queue')) {
        return queue(call.method, call.arguments as Map);
      }
      if (call.method == 'works' || call.method == 'creators') {
        requests.add(call.arguments as Map);
        return workRows;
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

  testWidgets('queue progress refreshes on resume only while mounted', (
    t,
  ) async {
    final visibility = <bool>[];
    var reads = 0;
    var progress = 20;
    final store = await show(
      t,
      (s) => DownloadQueuePage(store: s),
      queue: (name, args) {
        if (name == 'queueVisibility') {
          visibility.add(args['visible'] as bool);
          return null;
        }
        reads++;
        return [
          {
            'task': 'one',
            'title': '作品',
            'status': 'DOWNLOADING',
            'progress': progress,
          },
        ];
      },
    );
    expect(find.text('下载中 · 20%'), findsOneWidget);
    expect(visibility, [true]);
    final binding = t.binding;
    void pause() {
      binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
      binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    }

    void resume() {
      binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
      binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    }

    pause();
    progress = 80;
    store.changes.value = {'download_tasks'};
    await t.pump(const Duration(seconds: 2));
    expect(reads, 1);
    resume();
    await t.pumpAndSettle();
    expect(find.text('下载中 · 80%'), findsOneWidget);
    expect(reads, 2);
    pause();
    progress = 95;
    resume();
    await t.pumpAndSettle();
    expect(find.text('下载中 · 95%'), findsOneWidget);
    await t.pumpWidget(const prism.PrismApp());
    expect(visibility, [true, false]);
    store.changes.value = {'download_tasks'};
    await t.pump(const Duration(seconds: 3));
    expect(reads, 3);
  });

  testWidgets('queue actions identify the task shown before replacement', (
    t,
  ) async {
    const original = {
      'task': 'work',
      'saved': 1812000012345,
      'status': 'FAILED',
      'retries': 2,
    };
    var current = original;
    final actions = <Map>[];
    final store = await show(
      t,
      (s) => DownloadQueuePage(store: s),
      queue: (name, args) {
        if (name == 'queueAction') actions.add(args);
        if (name != 'queue') return null;
        return [
          {...current, 'title': '图集'},
        ];
      },
    );
    await t.tap(find.text('图集'));
    await t.pumpAndSettle();
    current = {
      ...original,
      'saved': 1812000014321,
      'status': 'DOWNLOADING',
      'retries': 3,
    };
    store.changes.value = {'download_tasks'};
    await t.pumpAndSettle();
    await t.tap(find.text('移除任务记录'));
    await t.pumpAndSettle();
    expect(actions.single, {...original, 'retry': false});
    await t.tap(find.text('图集'));
    await t.pumpAndSettle();
    await t.tap(find.text('取消下载'));
    await t.pumpAndSettle();
    expect(actions.last, {...current, 'retry': false});
    current = {...current, 'status': 'FAILED'};
    store.changes.value = {'download_tasks'};
    await t.pumpAndSettle();
    await t.tap(find.text('图集'));
    await t.pumpAndSettle();
    await t.tap(find.text('重试'));
    await t.pumpAndSettle();
    expect(actions.last, {...current, 'retry': true});
    expect(actions, hasLength(3));
  });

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
      final mid = t.getTopLeft(box).dy;
      expect(t.getSize(box).height, greaterThan(0));
      await t.binding.handlePopRoute();
      await t.pump();
      await t.pump(const Duration(milliseconds: 80));
      if (box.evaluate().isNotEmpty)
        expect(t.getTopLeft(box).dy, greaterThanOrEqualTo(mid));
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
      expect(find.text('纯静态图集'), findsOneWidget);
      await t.pumpAndSettle();
      await t.tap(find.text('纯静态图集'));
      await t.pumpAndSettle();
      expect(requests.last['collection'], 8);
      expect(requests.last['kind'], 'staticAlbum');
      await t.tap(find.text('筛选 1'));
      await t.pumpAndSettle();
      await t.tap(find.text('清空'));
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
    await t.tap(find.text('存储占用'));
    await t.pumpAndSettle();
    expect(find.text('1.00 MiB'), findsOneWidget);
    await t.tap(find.text('1.00 MiB'));
    await t.pumpAndSettle();
    expect(
      requests.singleWhere((r) => r.containsKey('kind'))['kind'],
      'photosOnly',
    );
    expect(t.takeException(), isNull);
  });
  testWidgets(
    'Order applies to the entire feed and survives opening another page',
    (t) async {
      final store = await show(t, (s) => WorkPage(store: s), off: true);
      expect(requests.single['sort'], 'saved');
      await t.tap(find.text('最近下载'));
      await t.pumpAndSettle();
      await t.tap(find.text('体积从小到大'));
      await t.pumpAndSettle();
      expect(requests.length, 2);
      expect(requests.last['sort'], 'smallest');
      expect(requests.last['offset'], 0);
      expect(store.appearance['workOrder'], 'smallest');
      await t.tap(find.bySemanticsLabel('双列布局'));
      await t.pumpAndSettle();
      expect(store.appearance['workLayout'], 'grid');
      await t.tap(find.bySemanticsLabel('列表布局'));
      await t.pumpAndSettle();
      expect(store.appearance['workLayout'], 'list');
      expect(requests.length, 2);
      await t.tap(find.text('体积从小到大'));
      await t.pumpAndSettle();
      await t.tap(find.text('最早发布'));
      await t.pumpAndSettle();
      expect(requests.last['sort'], 'publishedOldest');
      expect(requests.last['kind'], '');
    },
  );

  testWidgets(
    'Creator sort keeps identity filters and suppresses duplicate reloads',
    (t) async {
      final store = await show(t, (s) => CreatorPage(store: s), off: true);
      await t.tap(find.text('已置顶'));
      await t.pumpAndSettle();
      await t.tap(find.text('最近下载'));
      await t.pumpAndSettle();
      await t.tap(find.text('最早加入'));
      await t.pumpAndSettle();
      expect(requests.last['sort'], 'earliest');
      expect(requests.last['filter'], 'pinned');
      expect(store.appearance['creatorOrder'], 'earliest');
      await t.tap(find.text('最早加入'));
      await t.pumpAndSettle();
      await t.tap(find.text('最早加入').last);
      await t.pumpAndSettle();
      expect(requests, hasLength(3));
    },
  );

  testWidgets(
    'Grid keeps byte size separate from author and long description',
    (t) async {
      await show(
        t,
        (s) => WorkTile(
          row: const {
            'id': 774,
            'title': '很长的文案，很长的文案，很长的文案，很长的文案',
            'author': '很长很长的作者',
            'kind': 'mixed',
            'count': 5,
            'size': 7340032,
          },
          grid: true,
          open: () {},
        ),
        off: true,
      );
      expect(find.text('7.00 MiB'), findsOneWidget);
      expect(find.text('很长很长的作者'), findsOneWidget);
      expect(find.text('混合实况 5'), findsOneWidget);
    },
  );

  testWidgets('Collections keep folders and tags in distinct reorder ranges', (
    t,
  ) async {
    final store = await show(t, (s) => CollectionsPage(store: s));
    store.collections.value = const [
      {'id': 1, 'name': '我的收藏', 'works': 1},
      {'id': 5, 'name': '旅行', 'works': 5},
      {'id': 9, 'name': '春天', 'tag': true},
    ];
    await t.pumpAndSettle();
    expect(find.text('收藏夹'), findsOneWidget);
    expect(find.text('标签'), findsOneWidget);
    expect(
      t.getTopLeft(find.text('旅行')).dy,
      lessThan(t.getTopLeft(find.text('标签')).dy),
    );
    expect(find.byType(ReorderableDragStartListener), findsNothing);
  });

  testWidgets(
    'Saved sort is applied to the first query and unsupported preferences are ignored',
    (t) async {
      await show(t, (s) {
        s.appearance.addAll({'workOrder': 'oldest', 'workLayout': 'list'});
        expect(s.order('workOrder', {'saved': 'recent'}), 'saved');
        return WorkPage(store: s, author: 'DOUYIN:author', collection: 5);
      }, off: true);
      expect(requests, hasLength(1));
      expect(requests.single['sort'], 'oldest');
      expect(requests.single['author'], 'DOUYIN:author');
      expect(requests.single['collection'], 5);
      expect(find.bySemanticsLabel('三列布局'), findsOneWidget);
    },
  );

  testWidgets(
    'Each collection drag writes one complete order and rolls back a failed save',
    (t) async {
      final sent = <List>[];
      const items = <RowData>[
        {'id': 1, 'name': '默认'},
        {'id': 3, 'name': '城市'},
        {'id': 5, 'name': '海边'},
        {'id': 6, 'name': '山景', 'tag': true},
        {'id': 7, 'name': '冬天', 'tag': true},
      ];
      final store = await show(t, (s) => CollectionsPage(store: s), off: true);
      store.collections.value = items;
      bus.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'reorder') {
          sent.add((call.arguments as Map)['ids'] as List);
          if (sent.length == 2)
            throw PlatformException(code: 'failed', message: '写入已取消');
        }
        if (call.method == 'collections')
          return [items[0], items[2], items[1], items[3], items[4]];
        return null;
      });
      await t.pumpAndSettle();
      final lists = find.byType(SliverPrismReorderableList);
      expect(lists, findsNWidgets(2));
      t.widget<SliverPrismReorderableList>(lists.first).onReorderItem!(0, 1);
      await t.pumpAndSettle();
      expect(sent.single, [1, 5, 3, 6, 7]);
      expect(store.collections.value.map((e) => e['id']), [1, 5, 3, 6, 7]);
      t.widget<SliverPrismReorderableList>(lists.last).onReorderItem!(1, 0);
      await t.pumpAndSettle();
      expect(sent.last, [1, 5, 3, 7, 6]);
      expect(store.collections.value.map((e) => e['id']), [1, 5, 3, 6, 7]);
      expect(find.text('排序未保存'), findsOneWidget);
      expect(t.takeException(), isNull);
    },
  );

  testWidgets(
    'Bulk actions remain visible when selecting far below the filters',
    (t) async {
      await show(
        t,
        (s) => WorkPage(store: s),
        off: true,
        workRows: List.generate(
          26,
          (i) => <String, Object?>{
            'id': i + 1,
            'revision': 'v$i',
            'kind': 'image',
            'title': '内容 $i',
            'author': '作者',
            'size': 1024,
          },
        ),
      );
      await t.tap(find.bySemanticsLabel('双列布局'));
      await t.pumpAndSettle();
      final list = find.byType(CustomScrollView).first;
      await t.drag(list, const Offset(0, -1150));
      await t.pumpAndSettle();
      final target = find.byType(WorkTile).hitTestable().first;
      await t.longPress(target);
      await t.pumpAndSettle();
      for(final label in ['打标签','教 AI','分析','更多']) { expect(find.text(label).hitTestable(),findsOneWidget); }
      await t.tap(find.text('更多'));
      await t.pumpAndSettle();
      expect(find.text('加入收藏夹').hitTestable(), findsOneWidget);
      expect(find.text('分享').hitTestable(), findsOneWidget);
      expect(find.text('删除').hitTestable(), findsOneWidget);
      expect(requests, hasLength(1));
      expect(t.takeException(), isNull);
    },
  );

  testWidgets('First page headers and filters scroll on landscape keyboards', (
    t,
  ) async {
    await show(t, (s) => WorkPage(store: s), off: true);
    t.view.physicalSize = const Size(660, 320);
    t.view.viewInsets = const FakeViewPadding(bottom: 122);
    await t.pumpAndSettle();
    await t.ensureVisible(find.text('筛选'));
    await t.pumpAndSettle();
    await t.tap(find.text('筛选'));
    await t.pumpAndSettle();
    expect(find.text('全部日期'), findsOneWidget);
    expect(t.takeException(), isNull);
  });
  testWidgets(
    'Small screens keep row actions and scalable statistics within bounds',
    (t) async {
      final store = await show(t, (s) => CollectionsPage(store: s));
      t.view.physicalSize = const Size(320, 620);
      t.platformDispatcher.textScaleFactorTestValue = 1.32;
      addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
      store.collections.value = [
        for (int i = 1; i <= 5; i++)
          {
            'id': i,
            'tag': i > 3,
            'name': '很长的收藏夹和标签名称 $i',
            'updated': 1797680012000,
            'works': 450,
          },
      ];
      await t.pumpAndSettle();
      expect(find.byType(ReorderableDragStartListener), findsWidgets);
      expect(t.takeException(), isNull);
    },
  );

  testWidgets(
    'The same menu can reopen after an interrupted close without losing selection',
    (t) async {
      await show(t, (s) => WorkPage(store: s));
      for (int i = 0; i < 3; i++) {
        await t.tap(find.text('最近下载').first);
        await t.pump();
        await t.pump(Duration(milliseconds: i == 0 ? 36 : 80));
        await t.tapAt(const Offset(7, 655));
        await t.pumpAndSettle();
        expect(t.takeException(), isNull);
      }
      await t.tap(find.text('最近下载').first);
      await t.pumpAndSettle();
      await t.tap(find.text('最早发布'));
      await t.pumpAndSettle();
      expect(requests, hasLength(2));
      expect(requests.last['sort'], 'publishedOldest');
      expect(find.text('最早发布'), findsOneWidget);
    },
  );
}
