import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';

void main(){
  for(final frame in [const Size(4032,3024),const Size(1080,1920)]){
    for(final view in [const Size(360,480),const Size(802,242)]){
      test('upright source ↔ viewport $frame $view',(){
        for(final scale in [1.0,1.8,6.0]){
          final a=RegionMap241(frame,view,scale,const Offset(-39,108));
          for(final p in [Offset.zero,const Offset(.71,.16),const Offset(1,1)]){
            final error=a.local(a.screen(p))-p;
            expect(error.distance*frame.longestSide,lessThan(.001));
          }
          expect(a.visible.intersect(Offset.zero & view),a.visible);
        }
        final a=RegionMap241(frame,view,1,Offset.zero);
        expect(a.visible.contains(const Offset(.01,.01)),isFalse);
        expect(a.local(a.visible.center),const Offset(.5,.5));
      });
    }
  }
  testWidgets('drag only inside image, move body, resize handle, pinch does not commit',(t)async{
    Rect? box;
    await t.pumpWidget(Directionality(textDirection:TextDirection.ltr,child:
      Center(child:SizedBox.square(dimension:320,child:BoxCanvas241(
        size:const Size(640,320),child:const ColoredBox(color:Color(0xff776655)),
        initial:null,onChange:(v)=>box=v)))));
    final top=t.getTopLeft(find.byType(BoxCanvas241));
    await t.dragFrom(top+const Offset(10,10),const Offset(120,80));await t.pump();
    expect(box,isNull);
    await t.dragFrom(top+const Offset(80,120),const Offset(160,80));await t.pump();
    expect(box,const Rect.fromLTRB(.25,.25,.75,.75));
    await t.dragFrom(top+const Offset(160,160),const Offset(32,16));await t.pump();
    expect(box!.left,closeTo(.35,.001));
    await t.dragFrom(top+const Offset(112,136),const Offset(-32,-16));await t.pump();
    expect(box!.left,closeTo(.25,.001));
    final previous=box;
    final one=await t.startGesture(top+const Offset(120,160),pointer:1);
    final two=await t.startGesture(top+const Offset(200,160),pointer:2);
    await one.moveBy(const Offset(-35,0));await two.moveBy(const Offset(35,0));
    await t.pump();await one.up();await two.up();await t.pump();
    expect(box,previous);
  });
}
