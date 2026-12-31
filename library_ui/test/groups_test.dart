import 'package:flutter/widgets.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final bus = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final prefs = <String, Object?>{};
  final calls = <MethodCall>[];
  Map<String, Object?> config = {};
  final rules = <Map>[];
  setUp(() {
    config = {};
    calls.clear();
    prefs.clear();
    rules.clear();
    bus.setMockMethodCallHandler(Store.channel, (call) async {
      calls.add(call);
      switch (call.method) {
        case 'appearance':
          return {...prefs};
        case 'setAppearance':
          prefs.addAll(Map<String, Object?>.from(call.arguments));
          prefs.removeWhere((k, v) => v == null);
          return null;
        case 'creatorGroups':
          return {
            'names': ['摄影'],
            'tags': ['旅行', '穿搭'],
            'counts': {'旅行': 2},
            'current': {},
          };
        case 'saveShortcuts':
          config = Map<String, Object?>.from(call.arguments);
          return true;
        case 'groupCenter':
          return {
            'shortcuts': config,
            if (config['manual'] == true) 'tiles': config['tiles'],
            'tags': [],
            'rules': rules,
            'aliases': {'眼镜娘': '眼镜'},
            'states': [],
          };
        case 'groupPreview':
          return {'count': 0, 'samples': []};
        case 'groupEdit':
          if (call.arguments['op'] == 'save')
            rules.add({...call.arguments['data'], 'id': 'g1'});
          return '';
        case 'works':
        case 'creators':
          return [];
        case 'home':
          return {
            'stats': {'works': 0},
            'collections': [],
            'recent': [],
          };
      }
      return null;
    });
  });
  tearDown(() => bus.setMockMethodCallHandler(Store.channel, null));
  Future<void> tap(WidgetTester t, String text) async {
    final f = find.text(text).first;
    if (f.hitTestable().evaluate().isEmpty) {
      await t.ensureVisible(f);
      await t.pumpAndSettle();
    }
    await t.tap(f);
    await t.pumpAndSettle();
  }

  Future<void> boot(WidgetTester t, Widget Function(Store) page) async {
    final store = Store();
    addTearDown(() async {
      await t.pumpWidget(const SizedBox());
      store.dispose();
      t.view.reset();
    });
    t.view.physicalSize = const Size(412, 915);
    t.view.devicePixelRatio = 1;
    await t.pumpWidget(
      prism.PrismApp(
        localizationsDelegates: const [LibraryUiDelegate()],
        builder: (c, child) => prism.ViewScope(
          size: MediaQuery.sizeOf(c),
          isMobile: true,
          child: child!,
        ),
        home: page(store),
      ),
    );
    await t.pumpAndSettle();
  }

  testWidgets('pinned shortcut saves, opens directly and survives cancel', (
    t,
  ) async {
    config = {
      'manual': true,
      'tiles': [
        {
          'ref': 'g:combo',
          'name': '合并项',
          'kind': 'video',
          'count': 8,
          'rule': {
            'all': ['旅行', '穿搭'],
            'exclude': ['眼镜'],
          },
        },
      ],
    };
    rules.add({
      'id': 'combo',
      'name': '合并项',
      'all': ['旅行', '穿搭'],
      'exclude': ['眼镜'],
    });
    await boot(t, (s) => Dashboard(store: s, show: (_) {}));
    expect(find.text('8 件'), findsOneWidget);
    await t.longPress(find.text('合并项'));
    await t.pumpAndSettle();
    await tap(t, '保存');
    expect(calls.where((c) => c.method == 'saveShortcuts'), hasLength(1));
    await tap(t, '编辑');
    await t.binding.handlePopRoute();
    await t.pumpAndSettle();
    expect(calls.where((c) => c.method == 'saveShortcuts'), hasLength(1));
    await tap(t, '合并项');
    expect(find.byType(WorkPage), findsOneWidget);
    final page = t.widget<WorkPage>(find.byType(WorkPage));
    expect(page.initialKind, 'video');
    expect(page.initialRule['exclude'], ['眼镜']);
    expect(page.initialRule['all'], ['旅行', '穿搭']);
    expect(t.takeException(), isNull);
  });

  testWidgets('creator string tags stay isolated when switching tabs', (
    t,
  ) async {
    await boot(t, (s) => GroupCenter(s));
    await tap(t, '博主分类');
    expect(t.takeException(), isNull);
    expect(find.text('旅行'), findsOneWidget);
    expect(find.text('2 位'), findsOneWidget);
    await tap(t, '私人偏好');
    await tap(t, '博主分类');
    await tap(t, '作品分组');
    await t.tap(find.text('博主分类'));
    await t.pump();
    await t.tap(find.text('作品分组'));
    await t.pumpAndSettle();
    expect(find.text('组合筛选'), findsOneWidget);
    expect(t.takeException(), isNull);
  });
  testWidgets(
    'home group, canonical tags, conflict, save zero and reopen in management',
    (t) async {
      await boot(t, (s) => Dashboard(store: s, show: (_) {}));
      await tap(t, '全部标签');
      await tap(t, '组合筛选');
      await tap(t, '保存为分组');
      expect(find.textContaining('至少选择'), findsOneWidget);
      await tap(t, '眼镜娘');
      await tap(t, '对镜拍');
      await tap(t, '高级 · 排除与同画面');
      await tap(t, '同画面');
      await tap(t, '＋');
      await tap(t, '对镜拍');
      expect(find.textContaining('冲突'), findsOneWidget);
      await tap(t, '拍摄');
      await tap(t, '直播带货');
      await t.pump(const Duration(milliseconds: 200));
      await t.pumpAndSettle();
      final filter = calls
          .lastWhere((m) => m.method == 'groupPreview')
          .arguments['rule'];
      expect(filter['all'], ['眼镜', '对镜拍']);
      expect(filter['no'], ['直播带货']);
      expect(filter['same'], true);
      expect(filter['scope250'], 'frame');
      await tap(t, '保存为分组');
      await t.enterText(find.byType(EditableText).last, '双条件');
      await tap(t, '确定');
      expect(rules.single['name'], '双条件');
      expect(find.text('双条件'), findsOneWidget);
      expect(calls.where((c) => c.method == 'aiAction'), isEmpty);
    },
  );
  testWidgets(
    'resource keeps video scope when matching only exclusions and clearing',
    (t) async {
      await boot(t, (s) => WorkPage(store: s));
      await tap(t, '视频');
      await tap(t, '智能分组');
      expect(
        calls
            .lastWhere((m) => m.method == 'groupCenter')
            .arguments['scope']['kind'],
        'video',
      );
      await tap(t, '组合筛选');
      await tap(t, '高级 · 排除与同画面');
      await tap(t, '＋');
      await tap(t, '旅行');
      await t.pump(const Duration(milliseconds: 220));
      await t.pumpAndSettle();
      await tap(t, '查看 0 件作品');
      final page = calls.lastWhere((m) => m.method == 'works').arguments;
      expect(page['kind'], 'video');
      expect(page['rule']['no'], ['旅行']);
      expect(page['rule']['all'], isEmpty);
      await tap(t, '移除分组');
      expect(
        calls
            .lastWhere((m) => m.method == 'works')
            .arguments
            .containsKey('rule'),
        false,
      );
    },
  );
  testWidgets('routed settings follow persisted glass value without re-entry', (t) async {
    await boot(t, (s) => SettingsPage(store: s));
    Rect? track;
    for (final (choice, value) in [('标准','standard'),('关闭','off'),('Ultra','ultra')]) {
      final group = find.ancestor(of:find.text('Ultra'),matching:find.byType(prism.SegmentedControl<String>));
      await t.ensureVisible(group);
      await t.pumpAndSettle();
      await t.tap(find.descendant(of:group,matching:find.text(choice)));
      await t.pumpAndSettle();
      expect(prefs['quality'],value);
      track ??= t.getRect(group);
      expect(t.getRect(group),track);
      expect(t.widget<prism.SegmentedControl<String>>(group).value,value);
    }
  });
  for (final dark in [true, false]) {
    testWidgets('accent invalid/cancel/extreme/reload/remove $dark', (t) async {
      t.platformDispatcher.platformBrightnessTestValue = dark
          ? Brightness.dark
          : Brightness.light;
      addTearDown(t.platformDispatcher.clearPlatformBrightnessTestValue);
      await boot(t, (s) => SettingsPage(store: s));
      await tap(t, '主题色');
      await t.enterText(find.byType(EditableText), '#zzzzzz');
      await t.pumpAndSettle();
      expect(find.textContaining('十六进制'), findsOneWidget);
      await tap(t, '取消');
      expect(prefs, isEmpty);
      for (final color in ['#FFFFFF', '#000000', '#DE1943']) {
        await tap(t, '主题色');
        await t.enterText(find.byType(EditableText), color);
        await t.pumpAndSettle();
        await tap(t, '应用');
        expect(prefs['accent'], color);
      }
      await tap(t, '主题色');
      await tap(t, '恢复默认');
      expect(prefs.containsKey('accent'), false);
      expect(calls.where((c) => c.method == 'aiAction'), isEmpty);
    });
  }
  testWidgets(
    'custom tint survives store recreation; default restored without writing a color',
    (t) async {
      prefs['accent'] = '#121212';
      await boot(t, (s) => SettingsPage(store: s));
      await tap(t, '主题色');
      expect(
        t.widget<EditableText>(find.byType(EditableText)).controller.text,
        '#121212',
      );
      await tap(t, '恢复默认');
      expect(prefs, isEmpty);
    },
  );
}
