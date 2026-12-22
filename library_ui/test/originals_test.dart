import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(Store.channel, null));

  testWidgets(
    'Missing media requests explicit selection and a retained live clip opens by its own id',
    (tester) async {
      int? preview;
      int? picked;
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'localDetail')
          return {
            'title': '移动测试',
            'slides': [
              {'id': 2, 'available': false, 'type': '图片', 'video': false},
            ],
            'originals': [
              {
                'id': 3,
                'available': true,
                'type': '第 1 项 · 动态原件',
                'kept': true,
                'video': true,
              },
            ],
          };
        if (call.method == 'pickOriginal') picked = call.arguments['id'];
        if (call.method == 'preview') {
          preview = call.arguments['id'];
          return true;
        }
        return null;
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
          home: LocalWorkPage(store: store, work: const {'id': 1}),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('1 / 2 个文件'), findsOneWidget);
      expect(find.text('保留'), findsNothing);
      expect(find.text('原位置不可访问\n点此重新关联'), findsOneWidget);
      await tester.tap(find.text('查看实况原件'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('第 1 项 · 动态原件'));
      await tester.pumpAndSettle();
      expect(preview, 3);
      await tester.ensureVisible(find.textContaining('点此重新关联'));
      await tester.pumpAndSettle();
      await tester.tap(find.textContaining('点此重新关联').hitTestable());
      await tester.pumpAndSettle();
      expect(picked, isNull);
      expect(find.textContaining('不受相册密码保护'), findsOneWidget);
      await tester.tap(find.text('选择原件'));
      await tester.pumpAndSettle();
      expect(picked, 2);
      await tester.pumpWidget(const prism.PrismApp());
      store.dispose();
    },
  );

  testWidgets(
    'Record-only deletion never requests file removal; destructive action needs confirmation',
    (tester) async {
      final flags = <bool>[];
      final selection = {5: '100:first', 8: '101:second'};
      final snapshots = <Object?>[];
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'delete') {
          flags.add(call.arguments['files'] as bool);
          snapshots.add(call.arguments['ids']);
          snapshots.add(call.arguments['revisions']);
        }
        return null;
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
          home: Builder(
            builder: (context) => GestureDetector(
              onTap: () => remove(context, store, selection),
              child: const Text('入口'),
            ),
          ),
        ),
      );
      Future<void> tap(String text) async {
        await tester.tap(find.text(text));
        await tester.pumpAndSettle();
      }

      await tap('入口');
      selection[8] = '102:replacement';
      await tap('只删记录');
      expect(flags, [false]);
      expect(snapshots, [
        [5, 8],
        ['100:first', '101:second'],
      ]);
      await tap('入口');
      await tap('连同文件删除');
      await tap('取消');
      expect(flags, [false]);
      await tap('入口');
      await tap('连同文件删除');
      selection.clear();
      await tap('确认删除');
      expect(flags, [false, true]);
      expect(snapshots, [
        [5, 8],
        ['100:first', '101:second'],
        [5, 8],
        ['100:first', '102:replacement'],
      ]);
      await tester.pumpWidget(const prism.PrismApp());
      store.dispose();
    },
  );

  testWidgets('Archived media opens without any download record', (
    tester,
  ) async {
    String? opened;
    messenger.setMockMethodCallHandler(Store.channel, (call) async {
      if (call.method == 'savedOriginals')
        return [
          {'key': 'kept.mp4', 'saved': 12345, 'bytes': 1048576},
        ];
      if (call.method == 'viewOriginal') opened = call.arguments['key'];
      return null;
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
        home: SavedOriginalsPage(store: store),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.textContaining('1.00 MiB'), findsOneWidget);
    await tester.tap(find.text('视频'));
    await tester.pumpAndSettle();
    expect(opened, 'kept.mp4');
    await tester.pumpWidget(const prism.PrismApp());
    store.dispose();
  });
}
