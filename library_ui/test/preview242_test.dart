import 'package:flutter/widgets.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(Store.channel, null));
  testWidgets('Visible cover is re-read only at durable completion', (
    tester,
  ) async {
    var requests = 0, queries = 0, durationReads = 0;
    final work = {'id': 7, 'kind': 'video', 'title': '本地测试'};
    messenger.setMockMethodCallHandler(Store.channel, (call) async {
      switch (call.method) {
        case 'appearance':
          return {'motion': 'off', 'quality': 'off'};
        case 'home':
          return {
            'recent': [work],
            'stats': {'works': 1},
            'collections': [],
          };
        case 'groupCenter':
          return {
            'tags': [],
            'shortcuts': {'limit': 4},
          };
        case 'overview240':
          return {};
        case 'mode240':
          return {'mode': 'local'};
        case 'thumb':
          if (call.arguments['id'] == 7) requests++;
          return null;
        case 'collections':
        case 'authors':
          return [];
        case 'previewDurations':
          expect(call.arguments['ids'], [7]);
          durationReads++;
          return [{'root': 7, 'ms': 4000}];
        case 'works':
          queries++;
          return [work];
      }
      return null;
    });
    await tester.binding.setSurfaceSize(const Size(393, 900));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(const LibraryApp());
    await tester.pumpAndSettle();
    Future<void> invalidate(List<String> fields) async {
      await messenger.handlePlatformMessage(
        Store.channel.name,
        Store.channel.codec.encodeMethodCall(MethodCall('changed', fields)),
        (_) {},
      );
      await tester.pumpAndSettle();
    }

    final before = requests;
    final queriesBefore = queries;
    expect(before, greaterThan(0));
    await invalidate(['preview_progress']);
    expect(requests, before);
    await invalidate(['preview_progress', 'preview_ready', 'preview_frames']);
    expect(requests, greaterThan(before));
    expect(queries, queriesBefore);
    expect(find.bySemanticsLabel(RegExp('视频.*00:04')), findsOneWidget);
    await invalidate(['preview_frames']);
    expect(durationReads, 1);
    expect(queries, queriesBefore);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const prism.PrismApp());
  });
  testWidgets(
    'History progress is live, pausable and settles without polling',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(360, 1000));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      final state = <String, Object?>{
        'n': 0,
        'bytes': 0,
        'mode': 1,
        'quality': 78,
        'count': 4,
        'skipped': 0,
      };
      final actions = <String>[];
      var reads = 0;
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'previewSettings') {
          reads++;
          return state;
        }
        if (call.method == 'previewAction') {
          String key = call.arguments['action'];
          actions.add(key);
          if (key == 'history') state['backfill'] = true;
          if (key == 'pause') state['paused'] = call.arguments['value'] == 1;
          return true;
        }
        return null;
      });
      final store = Store();
      addTearDown(store.dispose);
      await tester.pumpWidget(
        prism.PrismApp(
          localizationsDelegates: const [LibraryUiDelegate()],
          builder: (context, child) => prism.ViewScope(
            size: MediaQuery.sizeOf(context),
            isMobile: true,
            child: child!,
          ),
          home: PreviewSettings(store),
        ),
      );
      await tester.pumpAndSettle();
      Future<void> tap(String key) async {
        await tester.ensureVisible(find.text(key));
        await tester.pumpAndSettle();
        await tester.tap(find.text(key));
        await tester.pumpAndSettle();
      }

      await tap('补存历史预览');
      state.addAll({'done': 32, 'total': 563, 'wait': '下载优先'});
      store.changes.value = {'preview_progress'};
      await tester.pumpAndSettle();
      expect(find.textContaining('32/563'), findsOneWidget);
      expect(find.textContaining('下载优先'), findsOneWidget);
      await tap('暂停补存');
      await tap('继续补存');
      expect(actions, ['history', 'pause', 'pause']);
      state.addAll({
        'n': 811,
        'bytes': 123456,
        'done': 563,
        'added': 450,
        'skipped': 3,
        'wait': '',
        'backfill': false,
      });
      store.changes.value = {'preview_progress', 'preview_ready'};
      await tester.pumpAndSettle();
      expect(find.textContaining('811 帧'), findsOneWidget);
      expect(find.textContaining('跳过 3'), findsOneWidget);
      expect(find.text('补存历史预览'), findsOneWidget);
      final atEnd = reads;
      await tester.pump(const Duration(seconds: 8));
      expect(reads, atEnd);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const prism.PrismApp());
    },
  );
}
