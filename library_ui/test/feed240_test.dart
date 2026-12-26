import 'package:flutter_test/flutter_test.dart';
import 'package:flutter/widgets.dart';
import 'package:library_ui/main.dart';
import 'package:library_ui/ui_localizations.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

void main(){
 for(final layout in ['dense','grid'])testWidgets('A deep $layout wall preserves viewport and refreshes just the pages shown after invalidation',(t)async{
   final bus=TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
   final pages=<int>[];
   int revision=0;
   bus.setMockMethodCallHandler(Store.channel,(call)async{
     if(call.method=='works'){
       final start=call.arguments['offset'] as int;
       pages.add(start);
       return List.generate(40,(index)=>{'id':start+index+1,'kind':'image','revision':'old','title':'r$revision 作品${start+index}'});
     }
     return null;
   });
   final s=Store();
   s.appearance['motion']='off';s.appearance['workLayout']=layout;
   addTearDown(()async{await t.pumpWidget(const SizedBox());s.dispose();bus.setMockMethodCallHandler(Store.channel,null);t.view.reset();});
   t.view.devicePixelRatio=1;t.view.physicalSize=const Size(390,840);
   await t.pumpWidget(prism.PrismApp(localizationsDelegates:const [LibraryUiDelegate()],
       builder:(c,child)=>prism.ViewScope(size:MediaQuery.sizeOf(c),isMobile:true,child:child!),home:WorkPage(store:s)));
   await t.pumpAndSettle();
   final scroll=t.widget<CustomScrollView>(find.byType(CustomScrollView).first).controller!;
   for(int i=1;i<=4;i++){
     scroll.jumpTo(scroll.position.maxScrollExtent-70);
     await t.pumpAndSettle();
     expect(pages.last,40*i);
   }
   scroll.jumpTo(scroll.position.maxScrollExtent*.66);await t.pumpAndSettle();
   final offset=scroll.offset;
   pages.clear();revision++;
   s.changes.value={'resources'};
   await t.pumpAndSettle();
   expect(scroll.offset,closeTo(offset,1));
   expect(pages,isNot(contains(0)));
   expect(pages.length,inInclusiveRange(1,2));
   expect(layout=='grid'?find.textContaining('r1 作品'):find.bySemanticsLabel(RegExp('r1 作品')),findsWidgets);
   scroll.jumpTo(0);await t.pumpAndSettle();
   expect(layout=='grid'?find.text('r1 作品0'):find.bySemanticsLabel(RegExp('r1 作品0 ·')),findsOneWidget);
   expect(pages.where((e)=>e==0),hasLength(1));
   expect(t.takeException(),isNull);
 });
}
