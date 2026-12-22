import 'dart:async';

import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main() {
  testWidgets(
    '231 cancelled range, re-quote sizes, stale result and explicit cost consent',
    (t) async {
      const size = Size(393, 873);
      await t.binding.setSurfaceSize(size);
      addTearDown(() => t.binding.setSurfaceSize(null));
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      final asks = <int>[];
      final submitted = <Map>[];
      final delayed = Completer<void>();
      bool delay = false;
      messenger.setMockMethodCallHandler(Store.channel, (call) async {
        if (call.method == 'aiSettings')
          return {'provider': 'OpenAI', 'day': 10, 'month': 100};
        if (call.method == 'plan231') {
          final args = call.arguments;
          final limit = args['limit'] as int;
          final n = args['range'] == '上次取消' ? (limit == 0 ? 566 : limit) : 0;
          final local = args['local'] == true;
          asks.add(n);
          if (delay && n == 50) await delayed.future;
          return {
            'provider': 'OpenAI',
            'model': 'demo',
            'stamp': 'range-$n',
            'ready': true,
            'buckets': {'上次取消': 566, '完成': 4, '待补齐': 1},
            'ids': [for (int i = 0; i < n; i++) 566 - i],
            'frames': n,
            'calls': n,
            'can': local || n <= 16 ? n : 16,
            'available': 5,
            'upper': n * .30,
            'cost': n * .10,
            'valid': true,
            'samples': 0,
            'skipped': 0,
          };
        }
        if (call.method == 'aiAction') {
          submitted.add(call.arguments);
          return '已加入 16 件';
        }
        if (call.method == 'tasks231') return {'items': []};
        return null;
      });
      addTearDown(
        () => messenger.setMockMethodCallHandler(Store.channel, null),
      );
      final store = Store();
      await t.pumpWidget(
        prism.PrismApp(
          localizationsDelegates: const [LibraryUiDelegate()],
          builder: (context, child) =>
              prism.ViewScope(size: size, isMobile: true, child: child!),
          home: AiPage(store, panel: '历史作品分析'),
        ),
      );
      await t.pumpAndSettle();
      Future<void> tap(String text) async {
        final f = find.text(text).last;
        await t.ensureVisible(f);
        await t.pumpAndSettle();
        await t.tap(f);
        await t.pumpAndSettle();
      }

      await tap('选择条数与报价');
      expect(asks, [0, 20]);
      for (final n in [10, 20, 50, 100, 566]) {
        await tap(n == 566 ? '全部' : '$n 件');
        expect(asks.last, n);
        expect(find.text('确认并开始分析 $n 件'), findsOneWidget);
      }
      await tap('自定');
      await t.enterText(find.byType(EditableText).last, '37');
      await tap('确定');
      expect(asks.last, 37);
      delay = true;
      await tap('50 件');
      await tap('20 件');
      delayed.complete();
      await t.pumpAndSettle();
      expect(find.text('确认并开始分析 20 件'), findsOneWidget);
      await tap('云端分析');
      expect(find.text('确认并开始分析 20 件'), findsNothing);
      await tap('改为 16 件并重新报价');
      expect(asks.last, 16);
      await tap('确认并开始分析 16 件');
      await tap('取消');
      expect(submitted, isEmpty);
      await tap('确认并开始分析 16 件');
      await tap('确认开始');
      expect(submitted.single['ids'], List.generate(16, (i) => 566 - i));
      expect(submitted.single['stamp'], 'range-16');
      expect(submitted.single['action'], 'submit231');
      await t.pumpWidget(const SizedBox());
      store.dispose();
      expect(t.takeException(), isNull);
    },
  );
}
