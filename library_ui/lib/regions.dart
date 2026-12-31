part of 'main.dart';

Future<Set<String>?> _pick241(BuildContext c,Store store,Iterable<String> selected)=>
    _sheet<Set<String>>(c,store,(_)=>_Labels231(store,const [],selection:selected.toSet()));

// The PNG is already in upright orientation. Use the same extent when drawing
// and hit testing, including letterboxing, translation and scale.
class RegionMap241 {
  final Size view;
  late final Rect content;
  RegionMap241(Size source,this.view,double zoom,Offset shift){
    final extent=applyBoxFit(BoxFit.contain,source,view).destination*zoom;
    double clamp(double delta,double gap){
      final limit=max(0.0,gap*.5);
      return delta.clamp(-limit,limit);
    }
    final pan=Offset(clamp(shift.dx,extent.width-view.width),clamp(shift.dy,extent.height-view.height));
    content=(view.center(Offset.zero)+pan-extent.center(Offset.zero)) & extent;
  }
  Rect get visible=>content.intersect(Offset.zero & view);
  Offset screen(Offset p)=>Offset(content.left+p.dx*content.width,content.top+p.dy*content.height);
  Offset local(Offset point)=>Offset(
    (.5+(point.dx-content.center.dx)/content.width).clamp(0,1),
    (.5+(point.dy-content.center.dy)/content.height).clamp(0,1));
}

class BoxCanvas241 extends StatefulWidget {
  const BoxCanvas241({super.key,required this.size, required this.initial,required this.child, required this.onChange});
  final Size size;
  final Rect? initial;
  final Widget child;
  final ValueChanged<Rect?> onChange;
  @override State<BoxCanvas241> createState()=>_BoxCanvas241();
}
class _BoxCanvas241 extends State<BoxCanvas241>{
  late Rect? box=widget.initial;
  Rect? startBox;
  final points=<int,Offset>{};
  Offset pan=Offset.zero,anchor=Offset.zero;
  double zoom=1,base=1;
  int grip=-1;
  bool pinching=false;
  List<Offset> corners(Rect b)=>[b.topLeft,b.topRight,b.bottomRight,b.bottomLeft];
  void down(PointerDownEvent event,RegionMap241 map){
    final p=event.localPosition;
    points[event.pointer]=p;
    if(points.length>1){
      if(points.length==2){
        final a=points.values.first;
        base=zoom/max(1.0,(a-p).distance);
        anchor=map.local((a+p)/2);
        pinching=true;
        setState(()=>box=startBox);
      }
      return;
    }
    startBox=box;
    grip=-1;
    if(!map.visible.contains(p))return;
    anchor=map.local(p);
    final prev=box;
    if(prev!=null){
      final handles=corners(prev);
      var best=22.0;
      for(int i=0;i<4;i++){
        final distance=(map.screen(handles[i])-p).distance;
        if(distance<best){grip=i;best=distance;}
      }
      if(grip>=0){anchor=handles[(grip+2)%4];return;}
      if(prev.contains(anchor)){grip=4;return;}
    }
    grip=5;
  }
  void move(PointerMoveEvent event,RegionMap241 map){
    if(!points.containsKey(event.pointer))return;
    final p=event.localPosition;
    points[event.pointer]=p;
    if(pinching){
      if(points.length!=2)return;
      final a=points.values.first,b=points.values.last;
      setState((){
        zoom=(base*(a-b).distance).clamp(1,6);
        final now=RegionMap241(widget.size,map.view,zoom,Offset.zero);
        pan=(a+b)/2-now.screen(anchor);
      });
      return;
    }
    if(grip<0)return;
    final pos=map.local(p);
    setState((){
      if(grip==4){
        final b=startBox!,d=pos-anchor;
        box=b.shift(Offset(d.dx.clamp(-b.left,1-b.right),d.dy.clamp(-b.top,1-b.bottom)));
      }else{
        box=Rect.fromPoints(anchor,pos);
      }
    });
  }
  void up(PointerEvent e){
    points.remove(e.pointer);
    if(points.isNotEmpty)return;
    if(e is PointerCancelEvent)setState(()=>box=startBox);
    if(!pinching&&box!=startBox)widget.onChange(box);
    pinching=false;
    grip=-1;
  }
  @override Widget build(BuildContext c)=>LayoutBuilder(builder:(c,constraints){
    final map=RegionMap241(widget.size,constraints.biggest,zoom,pan);
    // Prism listens for full-width route drags. Claim drawing contacts inside
    // the visible image only, leaving the surrounding route gesture intact.
    return Listener(behavior:HitTestBehavior.opaque,onPointerDown:(e)=>down(e,map),onPointerMove:(e)=>move(e,map),
      onPointerUp:up,onPointerCancel:up,child:ClipRect(child:Stack(fit:StackFit.expand,children:[
        Positioned.fromRect(rect:map.content,child:RawGestureDetector(
          gestures:{EagerGestureRecognizer:GestureRecognizerFactoryWithHandlers<EagerGestureRecognizer>(
            EagerGestureRecognizer.new,(_) {})},behavior:HitTestBehavior.opaque,
          child:RepaintBoundary(child:widget.child))),
        if(box!=null)IgnorePointer(child:CustomPaint(painter:_BoxPaint241(Rect.fromPoints(map.screen(box!.topLeft),map.screen(box!.bottomRight))))),
      ])));
  });
}
class _BoxPaint241 extends CustomPainter{
  _BoxPaint241(this.area);
  final Rect area;
  @override void paint(Canvas c,Size size){
    final dark=Paint()..color=const Color(0xb3000000);
    final line=Paint()..color=const Color(0xffffffff);
    c.drawRect(area,dark..style=PaintingStyle.stroke..strokeWidth=4);
    c.drawRect(area,line..style=PaintingStyle.stroke..strokeWidth=2);
    for(final p in [area.topLeft,area.topRight,area.bottomLeft,area.bottomRight]){
      c.drawCircle(p,6,dark..style=PaintingStyle.fill);
      c.drawCircle(p,4.5,line..style=PaintingStyle.fill);
    }
  }
  @override bool shouldRepaint(_BoxPaint241 old)=>area!=old.area;
}

class RegionPage241 extends StatefulWidget {
  const RegionPage241(this.store,this.work,{super.key,this.player});
  final int work;
  final Store store;
  final RowData? player;
  @override State<RegionPage241> createState()=>_RegionState241();
}
class _RegionState241 extends State<RegionPage241>{
  RowData frame={},edit={};
  Set<String> tags={};
  Rect? box;
  MemoryImage? photo;
  String issue='',message='';
  bool person=false,busy=false,loading=false,negative=false;
  int duration=0,revision=0;
  int get current=>number(frame,'us');
  Store get store=>widget.store;
  int get work=>widget.work;
  String time(int us)=>us<0?'静图':'${(us/1000000).toStringAsFixed(3)} 秒';
  @override void initState(){super.initState();unawaited(open());}
  Future<void> open(){
    final source=widget.player;
    if(source==null)return seek();
    final ms=number(source,'seekMs');
    return seek(item:number(source,'item'),track:ms<0?'still':'frame',us:ms*1000);
  }
  @override void dispose(){
    if(ticket.isNotEmpty)unawaited(Store.call('cancelClip',{'token':ticket}).then((_){}));
    photo?.evict();
    super.dispose();
  }
  Future<void> seek({int? slot,int? item,String? track,int us=0,int step=0,RowData? previous})async{
    if(loading||busy)return;
    setState((){loading=true;issue=message='';});
    try{
      final result=_map(await Store.call('boxFrame',{'id':work,'us':us,'step':step,
        if(item!=null)'item':item,if(slot!=null)'slot':slot,if(track!=null)'track':track}));
      if(!mounted)return;
      final old=previous;
      if(old!=null&&old['point']!=result['point']){
        issue='关联的画面已改变，请重新选帧';return;
      }
      photo?.evict();
      photo=MemoryImage(result.remove('picture')! as Uint8List);
      frame=result;
      revision++;
      duration=0;
      if(old!=null){
        negative=number(old,'vote')<0;
        tags={label(old,'tag')};
        person=label(old,'actor').isNotEmpty;
        edit=old;
        duration=max(0,number(old,'endUs')-max(current,0));
        double pos(String key)=>(old[key] as num).toDouble();
        box=Rect.fromLTRB(pos('x'),pos('y'),pos('r'),pos('b'));
      }else{
        box=null;
        edit={};
      }
    }on PlatformException catch(e){
      issue=e.message??'读取失败，重新选择原件';
    }finally{if(mounted)setState(()=>loading=false);}
  }
  Future<void> history()async{
    final data=_map(await Store.call('boxes241',{'id':work}));
    if(!mounted)return;
    final items=Store.rowList(data['items']);
    if(items.isEmpty){await _report(context,store,'还没有框选记录。拖框并保存后，可以在此修改或撤销。');return;}
    final chosen=await _sheet<RowData>(context,store,(c)=>ListView(
      padding:const EdgeInsets.all(15),children:[
        _heading(c,'本作品的框选记录'),
        for(final row in items)
          _panel(c,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
            LibraryRow(title:Text('${row["tag"]} · ${number(row,"vote")==1?"符合":"局部反例"}'),
              subtitle:Text('第 ${number(row,"slot")+1} 项 · ${time(number(row,"us"))} · ${row["state"]} ${label(row,"reason")}')),
            Wrap(children:[
              for(final choice in ['查看与改框',if(row['state']=='失败')'重试','撤销此框'])
                _jump(choice,()=>Navigator.pop(c,{'method':choice,'row':row})),
            ]),
          ])),
      ]));
    if(!mounted||chosen==null)return;
    final row=_map(chosen['row']);
    if(chosen['method']=='查看与改框'){
      await seek(item:number(row,'item'),track:label(row,'track'),us:number(row,'us'),previous:row);
      return;
    }
    final drop=chosen['method']=='撤销此框';
    final note=await _ai('box241',{'ids':[work],'key':drop?'undo':'again','row':row['id']});
    if(!mounted)return;
    if(drop&&row['id']==edit['id'])clear();
    store.changes.value={'learning','ai_hit'};
    setState(()=>message=note);
  }
  String ticket='';
  RowData selection(){
    final b=box;
    return {...frame,if(b!=null)'rect':[b.left,b.top,b.right,b.bottom],if(duration>0)'endUs':current+duration};
  }
  Future<void> export(bool movie)async{
    if(busy||loading)return;
    if(movie&&duration==0){setState(()=>issue='先选择片段长度');return;}
    if(!await _confirmCopy(context,store,movie?'另存视频到系统相册？':'另存画面到系统相册？',
       movie?'无损复制，保留可用音轨。起点取前一个关键帧，片尾可能多出解码所需的参考帧。':'按当前预览分辨率保存 PNG。相册副本不会受应用锁保护。','另存')||!mounted||busy)return;
    ticket='clip-${DateTime.now().microsecondsSinceEpoch}';
    setState((){busy=true;issue=message='';});
    try{
      final saved=_map(await Store.call('save250',{'box':selection(),'movie':movie,'token':ticket}));
      message=movie?'已另存 · 从 ${time(number(saved,"startUs"))} 开始':'已另存当前画面';
    }on PlatformException catch(e){issue=e.message??'无法另存，请检查原件与可用空间';}
    finally{ticket='';if(mounted)setState(()=>busy=false);}
  }
  void clear()=>setState((){revision++;edit={};box=null;duration=0;person=false;message='';});
  Future<void> save()async{
    if(busy||loading)return;
    if(photo==null||box==null||box!.isEmpty){setState(()=>issue='请在画面中拖出一个框');return;}
    if(tags.isEmpty){await select();if(!mounted||tags.isEmpty)return;}
    final v=box!;
    setState((){busy=true;issue=message='';});
    try{
      final consent=await _learn250(context,store);
      if(!mounted)return;
      if(consent!=true){
        setState((){busy=false;if(consent==false)issue='本机学习已关闭。可在「我的纠正」开启，或在详情中只改本条。';});
        return;
      }
    }on PlatformException catch(e){
      if(mounted)setState((){busy=false;issue=e.message??'无法读取本机学习设置';});
      return;
    }
    final note=await _ai('box241',{
      'ids':[work],'key':'save','box':{...frame,'rect':[v.left,v.top,v.right,v.bottom],
        if(duration>0)'endUs':current+duration,if(edit.isNotEmpty)...{'edit':edit['id'],'editStamp':edit['stamp']}},
      'tags':tags.toList(),'sign':negative?-1:1,'person':person,
      'token':'${DateTime.now().microsecondsSinceEpoch}-${UniqueKey().hashCode}',
    });
    if(!mounted)return;
    if(note.startsWith('已记')){
      clear();
      tags={};
      store.changes.value={'learning','ai_hit'};
    }
    setState((){busy=false;message=note;});
  }
  Future<void> select()async{
    final words=await _pick241(context,store,tags);
    if(words!=null&&mounted)setState(()=>tags=words);
  }

  Widget timeline(BuildContext c){
    final now=number(frame,'us'),motion=frame['track']=='frame';
    final choices=Store.rowList(frame['choices']);
    final worthChoosing=choices.length>1||choices.any((r)=>r['motion']==true&&r['still']==true);
    return _strip231([
      if(motion)_jump('上一帧',()=>seek(item:number(frame,'item'),us:now,step:-1,track:'frame')),
      Text(time(now),style:prism.AppTextStyle.body.of(c)),
      if(motion)_jump('下一帧',()=>seek(item:number(frame,'item'),us:now,step:1,track:'frame')),
      if(worthChoosing)for(final choice in choices)
        for(final pair in [('still','静图'),('frame','动态')])
          if(choice[pair.$1=='still'?'still':'motion']==true)Padding(
            padding:const EdgeInsets.symmetric(vertical:6),
            child:prism.Chip(label:'${number(choice,"slot")+1} · ${pair.$2}',
            selected:frame['slot']==choice['slot']&&frame['track']==pair.$1,
            onPressed:()=>seek(slot:number(choice,'slot'),track:pair.$1))),
    ]);
  }
  Widget controls(BuildContext c){
    final motion=frame['track']=='frame';
    final limit=number(frame,'duration')-current;
    return ListView(padding:const EdgeInsets.fromLTRB(12,3,12,12),children:[
      if(issue.isNotEmpty||message.isNotEmpty)
        Text(issue.isNotEmpty?issue:message,style:prism.AppTextStyle.callout.of(c)),
      if(loading)_caption240(c,'正在读取本地原帧…')
      else if(photo==null)_jump('重试',open)
      else ...[
        timeline(c),
        _strip231([
          _jump('另存画面',()=>export(false)),
          if(motion)...[
            _jump('从头播放',()=>_playHit(c,store,{'item':frame['item'],'atMs':0})),
            if(duration>0)_jump('循环片段',()=>Store.call('preview',{'id':frame['item'],'seekMs':current~/1000,'loopEndMs':(current+duration)~/1000})),
            _jump('另存片段',()=>export(true)),
          ],
        ]),
        _caption240(c,'框选后找相似 · 不参与学习'),
        _strip231([for(final name in ['上装','下装','鞋','全图',if(motion)'动作'])
          _jump(name=='全图'?'整体穿搭':name,(){
            if(box==null||box!.isEmpty){setState(()=>issue='请先在上方画面拖出选框');return;}
            find250(c,store,box:selection(),focus:name);
          })]),
        _strip231([
          if(edit.isEmpty)...[
            _jump(tags.isEmpty?'选择标签':'已选 ${tags.length} 项',select),
            for(final (value,name) in [(false,'这里符合'),(true,'这个区域不是')])
              prism.Chip(label:name,selected:negative==value,onPressed:()=>setState(()=>negative=value)),
          ],
          if(edit.isNotEmpty)Text('${tags.single} · ${negative?"局部反例":"正例"}'),
          _jump(edit.isEmpty?'重画':'放弃修改',clear),
        ]),
        if(tags.isNotEmpty)Text(tags.join('、')),
        if(motion)...[
          _caption240(c,'动作需选同轨片段，当前帧作为起点'),
          _strip231([
            for(final n in {0,600000,1200000,2000000,2800000,if(duration>0)duration})
              if(n==0||n<=limit)prism.Chip(label:n==0?'单帧':'+${n/1000000} 秒',selected:n==duration,
                onPressed:()=>setState(()=>duration=n)),
          ]),
          if(limit<600000)_caption240(c,'片段不足 0.6 秒，请向前选帧'),
        ],
        if(!negative)LibraryRow(title:const Text('框内标签同属一个主体'),
          subtitle:const Text('只在能明确归属时开启'),
          trailing:_toggle240(store,'确认同一主体',person,(v)=>setState(()=>person=v)),
          onTap:()=>setState(()=>person=!person)),
        _caption240(c,negative?'只教区域反例。要排除整件作品，请返回标签编辑。':'单指框选，拖角调整，双指缩放移动。保存后可撤销。'),
      ]
    ]);
  }
  @override Widget build(BuildContext c){
    final image=photo;
    final side=MediaQuery.orientationOf(c)==Orientation.landscape;
    final canvas=ColoredBox(color:const Color(0xff101114),child:image==null?
        const Center(child:Text('本地画面',style:TextStyle(color:Color(0xffffffff)))):
        BoxCanvas241(key:ValueKey(revision),size:Size(number(frame,'width').toDouble(),number(frame,'height').toDouble()),
          initial:box,onChange:(v)=>box=v,child:Image(image:image,fit:BoxFit.fill,filterQuality:FilterQuality.medium)));
    return LibraryPage(children:[
      _Top('框选教学',back:true,actions:[if(ticket.isNotEmpty)_jump('取消另存',()=>Store.call('cancelClip',{'token':ticket})) else _jump('记录',history),
        prism.TextButton(onPressed:()=>save(),child:Text(busy?'保存中':'保存'))]),
      Expanded(child:AbsorbPointer(absorbing:busy||loading,child:Flex(direction:side?Axis.horizontal:Axis.vertical,children:[
        Expanded(flex:side?6:5,child:SizedBox.expand(child:canvas)),
        Expanded(flex:side?5:4,child:controls(c)),
      ]))),
    ]);
  }
}
