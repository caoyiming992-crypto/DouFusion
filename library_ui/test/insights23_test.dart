import 'dart:convert';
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

  for (final size in [
    const Size(360, 800),
    const Size(412, 824),
    const Size(412, 915),
  ]) {
    testWidgets(
      '23 local correction, learning and quote without consent $size',
      (t) async {
        await t.binding.setSurfaceSize(size);
        addTearDown(() => t.binding.setSurfaceSize(null));
        final writes = <String>[];
        messenger.setMockMethodCallHandler(Store.channel, (call) async {
          if (call.method == 'thumb') {
            return base64Decode('iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFklEQVR4nGNQD0h+7hPFwMDAcClPHAAb9QO/rNZ0kAAAAABJRU5ErkJggg==');
          }
          if (call.method == 'localDetail')
            return {'title': '本地示例', 'slides': [], 'originals': []};
          if(call.method=='catalog231')return {'words':[{'tag':'偏好甲','name':'偏好甲'},{'tag':'偏好乙','name':'偏好乙'}],'learn':true};
          if (call.method == 'train23')
            return {
              'work': writes.contains('edit231')||call.arguments['id'] == 2 ? 2 : 1,
              'queue': [
                {'work': 1, 'verify': 0},
                {'work': 2, 'verify': 1},
              ],
              'words': ['偏好甲', '偏好乙'],
              'positions': [],
              'votes': [],
            };
          if (call.method == 'aiDetail')
            return {
              'state': {'status': '完成', 'summary': '画面示例'},
              'visible': ['舞蹈', '双人造型反差'],
              'hits': [],
              'review': {},
              'calls': [],
            };
          if (call.method == 'local23')
            return {
              'history': {'remaining': 2, 'profiles': 2, 'state': '暂停'},
              'learn': true,
              'personal': true,
              'checks': [
                {
                  'tag': '偏好甲',
                  'pass': false,
                  'threshold': 0.30,
                  'n': 2,
                  'positive': 2,
                  'good': 2,
                  'predicted': 2,
                  'negative': 0,
                  'missed': 0,
                },
              ],
            };
          if (call.method == 'aiSettings')
            return {
              'provider': 'OpenAI',
              'day': 1,
              'month': 5,
              'remaining': 567,
            };
          if (call.method == 'plan231')
            return {
              'provider': 'OpenAI',
              'ready':true,'stamp':'fixture','buckets':{'上次取消':566,'完成':4,'待补齐':1},'model': 'demo',
              'frames': 8,
              'ids': [1, 2],
              'calls': 2,
              'cost': 0.00226,
              'available': 1,
              'upper': 0.02,
              'valid': true,
              'can': 2,
              'samples': 0,
              'skipped': 0,
            };
          if (call.method == 'aiAction') {
            writes.add(call.arguments['action']);
            return call.arguments['action']=='edit231'?'已保存 1 项':'已更新';
          }
          return null;
        });
        final store = Store();
        Future<void> show(Widget home) async {
          await t.pumpWidget(
            prism.PrismApp(
              key: UniqueKey(),
              localizationsDelegates: const [LibraryUiDelegate()],
              builder: (context, child) => prism.ViewScope(
                size: size,
                isMobile: true,
                child: MediaQuery(
                  data: MediaQuery.of(context).copyWith(
                    textScaler: TextScaler.linear(size.width < 400 ? 1.3 : 1),
                  ),
                  child: child!,
                ),
              ),
              home: home,
            ),
          );
          await t.pumpAndSettle();
        }

        Future<void> tap(String label) async {
          final f = find.text(label).first;
          await t.ensureVisible(f);
          await t.tap(f);
          await t.pumpAndSettle();
        }

        await show(LocalWorkPage(store: store, work: const {'id': 1}));
        await tap('标签与纠正');
        await tap('符合');
        await tap('只改本条');
        expect(writes, ['manual']);
        await tap('我的审美');
        await tap('继续');
        expect(find.textContaining('审美练习'), findsOneWidget);
        for (var n=0;n<30 && find.text('保存并下一件').evaluate().isEmpty;n++) {
          await t.runAsync(()=>Future<void>.delayed(const Duration(milliseconds:12)));
          await t.pumpAndSettle();
        }
        expect(find.text('保存并下一件'), findsOneWidget);
        expect(t.widgetList<RawImage>(find.byType(RawImage)).any((r)=>r.image!=null),isTrue);
        await tap('明确不符合');
        await tap('偏好甲');
        await tap('保存并下一件');
        expect(find.textContaining('独立验证'), findsOneWidget);
        expect(writes, ['manual', 'edit231']);
        final before = List.of(writes);
        await show(AiPage(store, panel: '历史作品分析'));
        await tap('选择条数与报价');
        expect(find.textContaining('上次取消的作品 · 566'),findsOneWidget);
        await tap('云端分析');
        expect(find.textContaining('0.002260'), findsOneWidget);
        await t.ensureVisible(find.textContaining('0.002260'));
        await tap('确认并开始分析 2 件');
        await tap('取消');
        expect(writes, before);
        await t.pumpWidget(const prism.PrismApp());
        store.dispose();
      },
    );
  }
}
