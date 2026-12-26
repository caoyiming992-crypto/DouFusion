import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:prism_ui/prism_ui.dart' as prism;
import 'package:library_ui/ui_localizations.dart';

void main(){
  testWidgets('a drag previews positions but commits once and can be cancelled',(t)async{
    final changes=<String>[];
    var value='ultra';
    await t.pumpWidget(prism.PrismApp(
      localizationsDelegates:const [LibraryUiDelegate()],
      builder:(c,child)=>prism.ViewScope(size:MediaQuery.sizeOf(c),isMobile:true,child:child!),
      home:Center(child:SizedBox(width:324,child:StatefulBuilder(builder:(c,update)=>
        prism.SegmentedControl<String>(
          value:value,stretches:true,size:prism.TonalButtonSize.bar,
          segments:const [('off','关闭'),('standard','标准'),('ultra','Ultra')],
          onChanged:(s)=>update((){changes.add(s);value=s;}),
        )))),
    ));
    await t.pumpAndSettle();
    final target=t.getCenter(find.text('标准'));
    final right=t.getCenter(find.text('Ultra'));
    final left=t.getCenter(find.text('关闭'));
    final drag=await t.startGesture(right);
    await drag.moveTo(target);
    await t.pump(const Duration(milliseconds:80));
    await drag.moveTo(left);
    await t.pump();
    expect(changes,isEmpty);
    await drag.moveTo(target);
    await drag.up();
    await t.pumpAndSettle();
    expect(changes,['standard']);
    final cancel=await t.startGesture(target);
    await cancel.moveTo(left);
    await t.pump();
    await cancel.cancel();
    await t.pumpAndSettle();
    expect(changes,['standard']);
    await t.tap(find.text('Ultra'));await t.pumpAndSettle();
    expect(changes,['standard','ultra']);
    await t.drag(find.text('Ultra'),const Offset(-8,103));
    await t.pumpAndSettle();
    expect(changes,['standard','ultra']);
  });
}
