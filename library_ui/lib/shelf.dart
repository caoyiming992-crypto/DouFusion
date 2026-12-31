part of 'main.dart';

/// The dock owns the four tab states. The existing library tools remain normal
/// Prism routes so returning never recreates the feed or selects a different tab.
Future<void> _library(BuildContext c, Store s, int page) async {
  if (page == 0) {
    await pushLibraryPage<void>(c,Builder(builder:(route)=>Dashboard(store:s,show:(n)=>_library(route,s,n))));
    return;
  }
  await pushLibraryPage<void>(c,switch(page){
    1 => WorkPage(store:s,nested:true),
    2 => CreatorPage(store:s),
    3 => CollectionsPage(store:s),
    _ => SettingsPage(store:s)
  });
}

Widget _preferences(BuildContext c,Store s)=>_round(c,'设置',
  const GlyphIcon(AppGlyphs.controls),()async{
    await _library(c,s,4);
    if(!s.closed)s.changes.value={'policy','groups'};
  });

Widget _toggle240(Store s, String title, bool value, ValueChanged<bool> change) =>
  s.effects('switch') ? prism.Switch(semanticLabel:title,value:value,onChanged:change)
  :Semantics(label:title,child:LibraryStaticSwitch(value:value,onChanged:change));

Widget _caption240(BuildContext c, String text,{Color? color,int lines=2})=>Text(
  text,maxLines:lines,overflow:TextOverflow.ellipsis,
  style:prism.AppTextStyle.footnote.of(c).copyWith(color:color??_ink(c).onSurfaceVariant),
);
Widget _title240(BuildContext c,String title)=>Text(title,
    style:prism.AppTextStyle.headline.of(c),maxLines:2,overflow:TextOverflow.ellipsis);

Widget _banner(BuildContext c,Store s,Widget content){
  final colors=_ink(c);
  final body=Padding(padding:const EdgeInsets.fromLTRB(15,11,15,14),child:content);
  if(s.glass==null)return _panel(c,body,tint:colors.primary,shape:prism.AppShape.xl);
  return RepaintBoundary(child:Stack(children:[
    Positioned.fill(child:DecoratedBox(decoration:ShapeDecoration(
      shape:prism.AppShape.xl,
      gradient:RadialGradient(center:const Alignment(.92,-.88),radius:1.32,
        colors:[colors.primary.withValues(alpha:.38),colors.primary.withValues(alpha:.08)],
      ),
    ))),
    prism.LiquidGlass(style:prism.LiquidGlassStyle.banner(colors),borderRadius:BorderRadius.circular(prism.AppCorner.xl),child:body),
  ]));
}

bool _wideShelf(BuildContext c){
  final size=MediaQuery.sizeOf(c);
  return size.width>=680&&size.height<520&&MediaQuery.textScalerOf(c).scale(16)<=23;
}

bool _spaceText(BuildContext c) =>
  MediaQuery.textScalerOf(c).scale(16)*22>MediaQuery.sizeOf(c).width;

Widget _pair240(BuildContext c,String first,VoidCallback primary,String second,VoidCallback other) =>
  Row(children:[
    Expanded(flex:2,child:_cta231(c,first,primary)),
    const SizedBox(width:8),
    Expanded(flex:_spaceText(c)?3:2,child:prism.PressSurface(
      fill:_ink(c).surfaceContainerLowest.withValues(alpha:.62),
      shape:prism.AppShape.full,minimum:const BoxConstraints(minHeight:48),
      onPressed:other,child:Center(child:Text(second,style:prism.AppTextStyle.subheadline.of(c,emphasized:true)
      .copyWith(color:_ink(c).primary),textAlign:TextAlign.center)))),
  ]);

String _modeLabel(String key,String provider)=>switch(key){
 'cloud'=>'仅 $provider',
 'both'=>'本机 + $provider',
 _=>'仅本机'
};

Future<void> _chooseMode(BuildContext context,Store store,RowData info,{bool? enable,bool fromSettings=false})async{
  final provider=label(info,'provider');
  final current=label(info,'mode','local');
  String? choice=current;
  if(enable==null){
    choice=await _sheet<String>(context,store,(c)=>ListView(
      padding:const EdgeInsets.all(16),
      children:[
        _Top('自动分析方式',actions:[_round(c,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(c))]),
        _panel(c,Column(children:[
          for(final mode in const ['local','both','cloud'])
            LibraryRow(title:Text(_modeLabel(mode,provider)),
              subtitle:Text(switch(mode){
                'local'=>'免费离线识别，画面留在手机',
                'both'=>'共享抽帧，两路各自保存结果',
                _=>'只向已授权的服务商发送选帧'
              }),
              trailing:mode==current && info['active']==true?const GlyphIcon(Glyphs.check):null,
              onTap:()=>Navigator.pop(c,mode)),
        ])),
        const SizedBox(height:14),
        const Text('选择后仅用于之后的新下载。历史一键分析始终在本机运行。已授权任务在任务页单独暂停或取消。'),
        if(info['active']==true)
          _jump('关闭自动分析',()=>Navigator.pop(c,'off')),
      ]));
  }
  if(choice==null||!context.mounted)return;
  final on=enable??choice!='off';
  if(on && choice!='local'){
    if(info['allowed']!=true){
      if(fromSettings){
        await _report(context,store,'请先在可选云端服务中设置密钥和预算，并授权当前服务。');
        return;
      }
      if(await _confirmCopy(context,store,'云端还未授权','选帧将发给 $provider 并可能计费。请先设置密钥、单价和预算。','前往设置')&&context.mounted){
        await pushLibraryPage<void>(context,AiPage(store));
        if(!store.closed)store.changes.value={'policy'};
      }
      return;
    }
    final unit=provider=='DeepSeek'?'¥':'USD ';
    if(!await _confirmCopy(context,store,'授权新下载的云端识别？',
      '今后普通作品的压缩画面将发给 $provider · ${info["model"]}。按使用量计费，应用日预算 $unit${info["day"]}，月预算 $unit${info["month"]}。','确认开启'))return;
  }
  final msg=await _ai('mode240',{'key':choice=='off'?current:choice,'value':on,'provider':provider,'cap':info['cap'],'model':info['model']});
  if(!store.closed)store.changes.value={'policy'};
  if(msg!='已更新'&&context.mounted)await _report(context,store,msg);
}

/// Coalesce Room changes while the tab is hidden. A later refresh supersedes
/// the in-flight result. No timer while idle or when the data does not change.
mixin _VisibleRefresh<T extends StatefulWidget> on State<T>{
  Store get store;
  Set<String> get tables;
  void refresh();
  bool _dirty=false;
  Timer? _wake;
  @override void initState(){
    super.initState();store.changes.addListener(_invalidate);
  }
  @override void didChangeDependencies(){
    super.didChangeDependencies();
    if(TickerMode.valuesOf(context).enabled&&_dirty){_dirty=false;refresh();}
  }
  void _invalidate(){
    if(!store.changes.value.any(tables.contains))return;
    _dirty=true;
    if(!TickerMode.valuesOf(context).enabled)return;
    _wake??=Timer(const Duration(milliseconds:240),(){
      _wake=null;
      if(mounted&&_dirty&&TickerMode.valuesOf(context).enabled){
        _dirty=false;refresh();
      }
    });
  }
  @override void dispose(){
    _wake?.cancel();store.changes.removeListener(_invalidate);super.dispose();
  }
}

class _AutoCard extends StatefulWidget{
  const _AutoCard(this.store,this.select);
  final Store store;
  final ValueChanged<int> select;
  @override State<_AutoCard> createState()=>_AutoState();
}
class _AutoState extends State<_AutoCard> with _VisibleRefresh<_AutoCard>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'resources','ai_state','policy','availability'};
  late Future<RowData> info=read();
  bool starting=false;
  RowData? mode;
  Future<RowData> read()async{
    mode??=_map(await Store.call('mode240'));
    return {...?mode,..._map(await Store.call('overview240'))};
  }
  @override void refresh(){setState((){mode=null;info=read();});}
  Future<void> toggle(RowData r,[bool? enabled])async{
    if(starting)return;
    starting=true;
    try{await _chooseMode(context,store,r,enable:enabled);}
    finally{starting=false;if(mounted)refresh();}
  }
  Future<void> history()async{
    if(starting)return;
    setState(()=>starting=true);
    final message=await _ai('startLocal');
    if(!mounted)return;
    setState(()=>starting=false);
    if(message.startsWith('新增')){
      store.lastReceipt=message;
      store.changes.value={'policy'};
      widget.select(2);
    }else{
      await _report(context,store,message);
      if(mounted)refresh();
    }
  }
  @override Widget build(BuildContext c)=>FutureBuilder<RowData>(future:info,builder:(c,snap){
    if(snap.hasError)return LibraryRow(title:const Text('无法读取分析方式，轻点重试'),onTap:refresh);
    final r=snap.data??{};
    final eligible=number(r,'eligible'),running=number(r,'running'),waiting=number(r,'waiting');
    final active=r['active']==true;
    final notice=label(r,'notice');
    final control=Row(children:[
        if(!_spaceText(c))...[
          GlyphIcon(AppGlyphs.sparkle,size:26,color:_ink(c).primary),
          const SizedBox(width:10),
        ],
        Expanded(child:_touch(Align(alignment:Alignment.centerLeft,child:Column(
          crossAxisAlignment:CrossAxisAlignment.start,mainAxisSize:MainAxisSize.min,children:[
            _title240(c,'新下载自动打标签'),
            Row(children:[
              Flexible(child:_caption240(c,r.isEmpty?'读取中…':
                '${active?"":"已关闭 · "}${_modeLabel(label(r,'mode'),label(r,'provider'))}',color:_ink(c).primary)),
              GlyphIcon(Glyphs.chevronForward,size:13,color:_ink(c).primary)
            ]),
          ])),(){if(r.isNotEmpty)toggle(r);})),
        if(r.isNotEmpty)_toggle240(store,'新下载自动打标签',active,(v)=>toggle(r,v)),
      ]);
    final actions=_pair240(c,'解析链接',()=>Dashboard(store:store,show:widget.select).submitLink(c),
        r.isEmpty?'分析历史':starting?'处理中…':'分析历史 $eligible 件',(){if(r.isNotEmpty)history();});
    return _banner(c,store,Column(mainAxisSize:MainAxisSize.min,children:[
      if(_wideShelf(c))
        Row(children:[Expanded(flex:5,child:control),const SizedBox(width:18),Expanded(flex:6,child:actions)])
      else ...[control,const SizedBox(height:10),actions],
      _repairRow250(c,store,home:true),
      if(notice.isNotEmpty)_caption240(c,notice),
      if(label(r,'delivery').isNotEmpty)LibraryRow(
        title:Text(label(r,'delivery')),trailing:const Text('查看设置'),
        onTap:()async{await _library(c,store,4);if(mounted)refresh();}),
      if(running+waiting>0)_touch(Row(children:[
        Expanded(child:_caption240(c,'正在处理 $running 件 · 等待 $waiting 件')),
        _caption240(c,'查看任务',color:_ink(c).primary),const GlyphIcon(Glyphs.chevronForward,size:15)
      ]),()=>widget.select(2))
    ]));
  });
}

class _Shelf extends StatefulWidget{
  const _Shelf(this.store,this.select);
  final Store store;
  final ValueChanged<int> select;
  @override State<_Shelf> createState()=>_ShelfState();
}
class _ShelfState extends State<_Shelf>{
  Store get store=>widget.store;
  late final feed=PageFeed(store,'works',550,
    (tables)=>tables.contains('resources')||tables.contains('ai_hit')||tables.contains('ai_state'),
    filter:()=>const {'kind':'','author':'','sort':'saved'});
  @override void didChangeDependencies(){
    super.didChangeDependencies();
    feed.setVisible(TickerMode.valuesOf(context).enabled);
  }
  @override void dispose(){feed.dispose();super.dispose();}
  @override Widget build(BuildContext c){
    final groups=_QuickGroups(store,widget.select);
    final heading=Padding(padding:const EdgeInsets.fromLTRB(14,10,9,1),child:Row(children:[
            Expanded(child:_touch(Align(alignment:Alignment.centerLeft,child:Row(children:[
              Flexible(child:_title240(c,'我的作品')),const GlyphIcon(Glyphs.chevronForward,size:16)
            ])),()=>_library(c,store,1))),
            prism.TextButton(onPressed:()=>_library(c,store,3),child:const Text('收藏')),
            prism.TextButton(onPressed:()=>_filterShelf(c,store),child:const Text('筛选')),
            _round(c,'自选分组',const GlyphIcon(AppGlyphs.more),()=>_editHome(c,store)),
          ]));
    return LibraryPage(children:[
      _Top('DouFusion',actions:[
        _round(c,'媒体库与统计',const GlyphIcon(AppGlyphs.dashboard),()=>_library(c,store,0)),
        ValueListenableBuilder(valueListenable:store.totals,builder:(c,row,_){
          final tasks=number(row,'failed')+number(row,'active');
          return Stack(children:[
            _round(c,'下载队列',const GlyphIcon(AppGlyphs.cloudDownload),()=>pushLibraryPage<void>(c,
              DownloadQueuePage(store:store,failed:number(row,'failed')>0))),
            if(tasks>0)Positioned(right:3,top:4,child:IgnorePointer(child:DecoratedBox(
              decoration:ShapeDecoration(shape:prism.AppShape.full,color:number(row,'failed')>0?_ink(c).error:_ink(c).primary),
              child:Padding(padding:const EdgeInsets.symmetric(horizontal:4),child:Text(tasks>99?'99+':'$tasks',
                style:TextStyle(color:_ink(c).onPrimary,fontSize:11)))))),
          ]);
        }),
        _preferences(c,store),
      ]),
      _LibraryFeed(feed:feed,docked:true,grid:true,wall:true,empty:'保存作品后，就能在这里查看和纠正标签。',
        controls:[
          Padding(padding:const EdgeInsets.symmetric(horizontal:13),child:_AutoCard(store,widget.select)),
          if(_wideShelf(c))
            Row(children:[Expanded(flex:4,child:heading),Expanded(flex:5,child:groups)])
          else ...[heading,groups],
        ],
        tile:(c,index){
          final row=feed.rows[index];
          return _Poster(row,()=>openLocalWork(c,store,row),wall:true,hold:()=>_edit231(c,store,[number(row,'id')]));
        },
      ),
    ]);
  }
}

class _QuickGroups extends StatefulWidget{
  const _QuickGroups(this.store,this.select);
  final Store store;
  final ValueChanged<int> select;
  @override State<_QuickGroups> createState()=>_QuickState();
}
class _QuickState extends State<_QuickGroups> with _VisibleRefresh<_QuickGroups>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'groups','groupUse','ai_hit','resources','library_memberships','availability'};
  late Future<RowData> data=_groups({},home:true);
  @override void refresh(){setState(() { data=_groups({},home:true); });}
  @override Widget build(BuildContext c)=>FutureBuilder<RowData>(future:data,builder:(c,snap){
    if(snap.hasError)return _jump('自选分组加载失败，重试',refresh);
    final d=snap.data??{},prefs=_map(d['shortcuts']),names=_map(d['display']);
    final fixed=prefs['manual']==true;
    final n=prefs.containsKey('limit')?number(prefs,'limit'):8;
    if(n==0)return const SizedBox(height:3);
    final rows=fixed?Store.rowList(d['tiles']):_frequent(d).map((rule){
      final id=label(rule,'name');
      return <String,Object?>{'name':rule['id']==null?label(names,id,id):id,'rule':rule};
    }).toList();
    final children=<Widget>[
      if(prefs['all']!=false)
        prism.Chip(label:'全部',selected:true,onPressed:()=>widget.select(1)),
      for(final r in rows.take(n))entry(c,r),
    ];
    if(children.isEmpty)return const SizedBox.shrink();
    return GestureDetector(onLongPress:()=>_editHome(c,store),
      child:Padding(padding:const EdgeInsets.fromLTRB(13,0,12,7),
      child:prefs['grid']==true?Wrap(spacing:6,runSpacing:6,children:children):_strip231(children)));
  });
  Widget entry(BuildContext c,RowData r){
    final name=label(r,'alias',label(r,'name','未命名')),ref=r['ref'];
    return prism.Chip(
      label:r['broken']==true?'修复 · $name':r['show']!=false&&r['count']!=null?'$name ${r["count"]}':name,
      onPressed:(){
        if(r['broken']==true){_editHome(c,store);return;}
        if(ref=='taste'){pushLibraryPage<void>(c,GroupCenter(store,personal:true));return;}
        if(ref=='center'){_center(c,store);return;}
        _results(c,store,{..._map(r['rule']),'name':name},options:r);
      });
  }
}

String _name240(RowData r)=>label(r,'name',label(r,'tag'));

bool _matchTag(RowData row,String value,RowData aliases){
  final q=value.trim().toLowerCase();
  final tag=label(row,'tag');
  return q.isEmpty||tag.toLowerCase().contains(q)||_name240(row).toLowerCase().contains(q)||
    aliases.entries.any((e)=>e.value==tag&&e.key.toLowerCase().contains(q));
}
Future<void> _filterShelf(BuildContext c,Store store) async{
  final d=_map(await Store.call('tagShelf'));
  if(!c.mounted)return;
  final rule=await _sheet<RowData>(c,store,(sheet)=>GroupFilter(store,d,quick:true,applyToList:true));
  if(rule==null||!c.mounted||rule['_saved']==true)return;
  if(rule['_more']==true){
    rule.remove('_more');
    final data=await _groups({});
    if(c.mounted)await pushLibraryPage<void>(c,GroupFilter(store,data,initial:rule));
  }else{
    await _results(c,store,rule);
  }
}

class _TagShelf extends StatefulWidget{
  const _TagShelf(this.store,this.select);
  final Store store;
  final ValueChanged<int> select;
  @override State<_TagShelf> createState()=>_TagShelfState();
}
class _TagShelfState extends State<_TagShelf> with _VisibleRefresh<_TagShelf>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'groups','ai_hit','resources','availability','usedTag'};
  late Future<Object?> rows=Store.call('tagShelf');
  final search=TextEditingController();
  Timer? debounce;
  String filter='';
  @override void refresh(){setState((){rows=Store.call('tagShelf');});}
  void find(String s){
    debounce?.cancel();
    debounce=Timer(const Duration(milliseconds:155),(){if(mounted)setState(()=>filter=s.trim());});
  }
  @override void dispose(){search.dispose();debounce?.cancel();super.dispose();}
  Future<void> openTag(RowData row)async{
    final k=label(row,'tag');
    unawaited(Store.call('usedTag',{'tag':k}));
    await _results(context,store,{'all':[k],'name':_name240(row)});
    if(mounted)refresh();
  }
  @override Widget build(BuildContext c)=>LibraryPage(children:[
    _Top('按标签找作品',actions:[
      _round(c,'管理分组',const GlyphIcon(AppGlyphs.layers),()=>_center(c,store)),
      _preferences(c,store)
    ]),
    Expanded(child:FutureBuilder<Object?>(future:rows,builder:(c,snap){
      final data=_map(snap.data);
      final aliases=_map(data['aliases']);
      final source=Store.rowList(data['tags']);
      final shown=source.where((row)=>_matchTag(row,filter,aliases)).toList();
      final recent=shown.where((r)=>number(r,'last')>0).toList()..sort((l,r)=>number(r,'last').compareTo(number(l,'last')));
      final names=source.map(_name240);
      final collisions=<String>{},seen=<String>{};
      for(final name in names){if(!seen.add(name))collisions.add(name);}
      return CustomScrollView(key:const PageStorageKey('tag-shelf'),slivers:[
        SliverPadding(padding:const EdgeInsets.symmetric(horizontal:14),sliver:SliverToBoxAdapter(child:Column(
          crossAxisAlignment:CrossAxisAlignment.stretch,children:[
          _search(c,store,'搜索标签或作品',find,controller:search),
          const SizedBox(height:9),
          ValueListenableBuilder<TextEditingValue>(valueListenable:search,
            builder:(c,value,_)=>_pair240(c,'组合筛选',()=>_filterShelf(c,store),
            value.text.trim().isEmpty?'浏览全部作品':'搜索作品',
            (){
              final query=search.text.trim();
              if(query.isEmpty){_library(c,store,1);return;}
              _results(c,store,{'q':query,'name':'搜索 · $query'});
            })),
          if(recent.isNotEmpty&&filter.isEmpty)...[
            _heading(c,'最近选择'),
            _strip231([for(final r in recent.take(8))prism.Chip(label:_name240(r),onPressed:()=>openTag(r))]),
          ],
          _strip231([
            _jump('识别规则',()=>pushLibraryPage<void>(c,RulePage241(store))),
            if(shown.isNotEmpty)_caption240(c,'长按标签调节识别'),
          ]),
          _heading(c,filter.isEmpty?'已用标签':'匹配标签',action:_jump('全部词库',()=>pushLibraryPage<void>(c,_ReviewPage(store)))),
          if(snap.hasError)_jump('无法读取标签，重试',refresh)
          else if(snap.hasData&&shown.isEmpty)
            LibraryRow(title:Text(filter.isEmpty?'还没有作品标签':'没有匹配的标签'),
              subtitle:Text(filter.isEmpty?'保存后自动生成，也可以直接纠正作品标签。':'试试搜索作品标题或博主。'),
              onTap:()=>widget.select(0)),
        ]))),
        SliverPadding(padding:const EdgeInsets.symmetric(horizontal:13),sliver:SliverPrismList(
          itemCount:shown.length,gap:1,
          itemBuilder:(c,i){
            final r=shown[i],tag=label(r,'tag'),name=_name240(r);
            return GestureDetector(onLongPress:()=>_tune241(c,store,[tag]),
              child:_panel(c,LibraryRow(
              leading:SizedBox.square(dimension:50,child:LibraryClip(child:Art.tag(r))),title:_one(name),
              subtitle:collisions.contains(name)?_caption240(c,'作品标签 · $tag'):null,
              trailing:Row(mainAxisSize:MainAxisSize.min,children:[_caption240(c,'${number(r,"count")} 件'),const GlyphIcon(Glyphs.chevronForward,size:15)]),
              onTap:()=>openTag(r)),
                shape:prism.AppShape.vertical(top:i==0?prism.AppCorner.xl:0,bottom:i==shown.length-1?prism.AppCorner.xl:0),
                padding:const EdgeInsets.symmetric(vertical:6)));
          }
        )),
        SliverToBoxAdapter(child: SizedBox(height:prism.NavigationDock.insetOf(c)+24)),
      ]);
    })),
  ]);
}

Widget _cover240(int id)=>SizedBox.square(dimension:50,child:LibraryClip(child:Art(id)));

String _change240(RowData change){
  final tag=_name240(change);
  return switch(number(change,'vote')){
    1 => '添加 $tag',
    -1=> '不符合 $tag',
    _=>number(change,'prev')<0?'取消排除 $tag':'移除 $tag'
  };
}
class _TasteShelf extends StatefulWidget{
 const _TasteShelf(this.store);
 final Store store;
 @override State<_TasteShelf> createState()=>_TasteState();
}
class _TasteState extends State<_TasteShelf> with _VisibleRefresh<_TasteShelf>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'ai_hit','groups','learning','ai_state','availability','policy'};
  late Future<Object?> data=Store.call('summary240');
  @override void refresh(){setState((){data=Store.call('summary240');});}
  Future<void> change(String name,RowData args)async{
    final msg=await _ai(name,args);
    if(!mounted)return;
    refresh();
    if(msg!='已更新')await _report(context,store,msg);
  }
  Future<void> rules()async{
    await pushLibraryPage<void>(context,_Learning(store));if(mounted)refresh();
  }
  Future<void> practice(int count)async{
    if(count>0){
      await pushLibraryPage<void>(context,_Training23(store));
    }else{
      await pushLibraryPage<void>(context,WorkPage(store:store,nested:true,select:true,title:'练习 · 选择作品'));
    }
    if(mounted)refresh();
  }
  Widget stat(BuildContext c,int count,String title,String help)=>Expanded(child:_touch(Column(
    mainAxisSize:MainAxisSize.min,children:[_one('$count',style:prism.AppTextStyle.title3.of(c)),
      _caption240(c,title)]),()=>_report(c,store,help)));
  @override Widget build(BuildContext c)=>LibraryPage(children:[
    _Top('我的审美',actions:[_preferences(c,store)]),
    Expanded(child:FutureBuilder<Object?>(future:data,builder:(c,snap){
      final row=_map(snap.data),items=Store.rowList(row['items']);
      final enabled=row['learning']==true;
      final pending=number(row,'pending'),held=number(row,'held'),remaining=number(row,'practice');
      final stacked=_spaceText(c);
      final train=_cta231(c,remaining>0?'继续练习':'选择练习作品',()=>practice(remaining));
      return ListView(padding:EdgeInsets.fromLTRB(14,2,14,prism.NavigationDock.insetOf(c)+24),children:[
        if(snap.hasError)_jump('读取失败，重试',refresh)
        else _banner(c,store,Column(children:[
          Row(children:[
            Expanded(child:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
              _title240(c,'从我的纠正中学习'),
              _caption240(c,enabled?'添加与明确排除会成为本机示例':'保留已有示例，新纠正仅标记作品'),
            ])),
            _toggle240(store,'从我的纠正中学习',enabled,(v)=>change('learn',{'value':v}))
          ]),
          const SizedBox(height:11),const prism.Divider(height:1),const SizedBox(height:9),
          Row(children:[
            stat(c,number(row,'n'),'有效示例','已提取特征且正在参与学习的作品。添加是正例，明确不符合是反例。取消选择不记反例。'),
            stat(c,number(row,'tags'),'学习标签','只统计有可用示例的标签。相似新作先给建议，达到验证条件并单独开启才会自动应用。'),
            if(!stacked)Expanded(flex:2,child:train),
          ]),
          if(stacked)...[const SizedBox(height:10),train],
        ])),
        if(number(row,'blocked')>0)LibraryRow(
          title:Text("需补回画面 · ${number(row,'blocked')} 件"),
          subtitle:const Text('保留标注。请在作品里关联原件，或恢复文件后点此在本机重试。'),
          trailing:const GlyphIcon(Glyphs.chevronForward),
          onTap:()=>change('retryLearning',{})),
        if(pending+held>0)LibraryRow(title:Text('等待特征 $pending 件 · 用来测试 $held 件'),
          subtitle:const Text('测试作品不参与学习。可在学习设置中更改用途。'),onTap:rules),
        studyLink(c,store),
        _heading(c,'我的纠正',action:_jump('学习记录',()=>pushLibraryPage<void>(c,_Tasks231(store,tab:'学习记录')))),
        if(items.isEmpty)_panel(c,LibraryRow(
          title:const Text('从几件有代表性的作品开始'),
          subtitle:const Text('标记符合与不符合。示例只在本机使用，不产生云端费用。'),
          trailing:const GlyphIcon(Glyphs.chevronForward),
          onTap:()=>practice(remaining))),
        for(final item in items.take(5))
          _editRow240(c,store,item,change),
        _heading(c,'更多'),
        _panel(c,Column(children:[
          LibraryRow(title:const Text('学习设置与个人规则'),subtitle:const Text('独立验证、自动生效与免费重分类'),trailing:const GlyphIcon(Glyphs.chevronForward),onTap:rules),
          LibraryRow(title:const Text('私人偏好'),subtitle:const Text('查看常见组合和博主，访问记录不会变成作品标签'),trailing:const GlyphIcon(Glyphs.chevronForward),
            onTap:()=>pushLibraryPage<void>(c,GroupCenter(store,personal:true))),
        ])),
      ]);
    })),
  ]);
}

Widget _editRow240(BuildContext c,Store store,RowData row,Future<void> Function(String,RowData) change){
  final edits=Store.rowList(row['edits']);
  final latest=edits.where((r)=>r['batch']==row['batch']).toList();
  final meaning=row['verify']==1?'仅测试':!latest.any((r)=>r['learn']==1)?'仅本条':
    label(row,'waiting').isNotEmpty?'需补回画面':row['waiting']!=null||row['partial']==null?'待提取':row['partial']==1?'证据不全':'学习示例';
  return _panel(c,LibraryRow(leading:_cover240(number(row,'work')),
    title:_one(label(row,'text','作品')),
    subtitle:Text('$meaning · ${latest.map(_change240).join("，")}',maxLines:3,overflow:TextOverflow.ellipsis),
    trailing:row['batch']==null?null:prism.TextButton(onPressed:()async{
      if(await _confirmCopy(c,store,'撤销这次纠正？','同一次保存的标注会一起恢复，后续决定受保护。','撤销')&&c.mounted)
        await change('undo231',{'key':'${row["batch"]}'});
    },child:const Text('撤销')),
    onTap:()=>_sheet<void>(c,store,(sheet)=>ListView(padding:const EdgeInsets.all(15),children:[
      _Top('这件作品的纠正',actions:[_round(sheet,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(sheet))]),
      if(label(row,'waiting').isNotEmpty)Text(label(row,'waiting')),
      _jump('打开作品',(){ Navigator.pop(sheet);openLocalWork(c,store,{'id':row['work'],'title':row['text']});}),
      for(final r in edits)LibraryRow(title:Text(_change240(r)),subtitle:Text([
        if(number(r,'stamp')>0)date(number(r,'stamp')),
        r['currentVote']==1?'当前决定':'已被后续决定替代',
        if(label(r,'origin').isNotEmpty)label(r,'origin'),
        if(number(r,'uses')>0)'已参与 ${number(r,"uses")} 件预测'
        else if(r['learn']==1)'仅本机学习'
        else if(r['purpose']=='only')'仅标注'
        else if(r['purpose']=='hold')'独立验证',
      ].join(' · '))),
    ])),
  ));
}
