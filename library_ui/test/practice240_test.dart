import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';

void main() {
  testWidgets('Practice must display the selected frame before accepting a label', (t) async {
    final bus=TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final frame=Completer<Uint8List?>();
    var edits=0;
    bus.setMockMethodCallHandler(Store.channel,(call)async{
      switch(call.method) {
        case 'appearance':return {'motion':'off','quality':'off'};
        case 'home':return {'recent':[],'stats':{}};
        case 'works':return [];
        case 'mode240':return {'mode':'local','active':true};
        case 'overview240':return {};
        case 'groupCenter':return {'tags':[]};
        case 'summary240':return {'practice':1,'items':[],'learning':true};
        case 'train23':return {'work':74,'queue':[{'work':74,'verify':0}],'positions':[{'item':74,'ms':540}]};
        case 'catalog231':return {'words':[{'tag':'汽车','name':'汽车','n':1}],'learn':true,'current':[]};
        case 'aiFrame':return frame.future;
        case 'aiAction':edits++;
      }
      return null;
    });
    t.view.devicePixelRatio=1;t.view.physicalSize=const Size(393,856);
    addTearDown(() async{
      await t.pumpWidget(const SizedBox());t.view.reset();bus.setMockMethodCallHandler(Store.channel,null);
    });
    await t.pumpWidget(const LibraryApp());await t.pumpAndSettle();
    for(final s in ['我的审美','继续练习']){
      await t.tap(find.text(s));await t.pumpAndSettle();
    }
    expect(find.text('跳过'),findsOneWidget);
    expect(find.text('保存并下一件'),findsNothing);
    expect(find.text('汽车'),findsNothing);
    frame.complete(null);await t.pumpAndSettle();
    expect(find.text('无法读取'),findsOneWidget);
    expect(find.text('保存并下一件'),findsNothing);
    expect(edits,0);
  });
}
