part of 'main.dart';

Future<void> openStudy250(BuildContext c,Store store)async{
  await pushLibraryPage<void>(c,StudyPage241(store,organize:true));
}

Widget studyLink(BuildContext c,Store store)=>LibraryRow(
  title:const Text('学习全部历史标注'),
  subtitle:const Text('用以前的纠正在本机整理作品'),
  trailing:const GlyphIcon(Glyphs.chevronForward),
  onTap:()=>pushLibraryPage<void>(c,StudyPage241(store)));

class StudyPage241 extends StatefulWidget {
  const StudyPage241(this.store,{this.organize=false,super.key});
  final bool organize;
  final Store store;
  @override State<StudyPage241> createState()=>_StudyState();
}

class _StudyState extends State<StudyPage241> with _VisibleRefresh<StudyPage241>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'learning','availability','policy','ai_hit'};
  RowData scan={}, task={};
  bool hold=false, legacy=false, saving=false, selectionChanged=false;
  late String mode=widget.organize?'unmarked':'learn';
  String problem='';
  int serial=0;
  static const modes={
    'learn':'只学习历史标注','unmarked':'再补全未标注作品',
    'marked':'再补全已有标签作品','all':'全库智能整理',
  };
  bool get active=>const {'等待','运行'}.contains(task['state']);
  @override void initState(){super.initState();read();}
  @override void refresh(){read(phase:active);}
  Future<void> read({bool phase=false})async{
    final ticket=++serial;
    try{
      final v=_map(await Store.call(phase?'phase241':'study241'));
      if(!mounted||ticket!=serial)return;
      setState((){
        problem='';
        if(!phase){
          if((hold||legacy)&&scan['version']!=v['version']){
            hold=false;legacy=false;selectionChanged=!saving;
          }
          scan=v;
        }
        task=phase?v:_map(v['status']);
      });
      if(phase&&!active)await read();
    }on PlatformException catch(e){
      if(mounted&&ticket==serial)setState(()=>problem=e.message??'无法读取学习状态');
    }
  }
  Future<void> act(String key,{Object? value})async{
    if(saving)return;
    setState(()=>saving=true);
    try{
      if(key=='undo'&&!await _confirmCopy(context,store,'撤销本次整理？',
          '撤回本批转入的样本和新增结果。人工纠正继续保留。已作废的独立成绩不会恢复。','撤销'))return;
      if(key=='reclass'&&value==true&&!await _confirmCopy(context,store,
          '自动更新相似的历史作品？','只在本机处理。以后纠正会更新相关建议和已获准自动应用的标签。可暂停或撤销最近一批。','开启'))return;
      if(!mounted)return;
      final result=value==null?await _ai('study241',{
        'key':key,'value':mode,'version':scan['version'],'legacy':legacy,'hold':hold,
      }):await _ai(key,{'value':value});
      if(!mounted)return;
      store.changes.value={'learning','ai_hit'};
      await read();
      if(!mounted)return;
      if(key=='begin'&&result.startsWith('已安排')){
        hold=false;legacy=false;
      }else if(result!='已更新'&&!result.startsWith('已暂停')&&!result.startsWith('已安排')){
        await _report(context,store,result);
      }
    }finally{if(mounted)setState(()=>saving=false);}
  }
  Widget toggle(String title,String help,bool value,ValueChanged<bool> change)=>Semantics(
    container:true,label:title,hint:help,toggled:value,onTap:()=>change(!value),
    child:ExcludeSemantics(child:LibraryRow(
      title:Text(title),subtitle:Text(help),onTap:()=>change(!value),
      trailing:_toggle240(store,title,value,change))));
  Widget card(BuildContext c){
    final state=label(task,'state'), phase=number(task,'phase');
    final left=number(task,'total')-number(task,'done');
    final spent=number(task,'activeMs')/1000;
    final pace=spent>0?number(task,'done')/spent:0;
    final extra=label(task,'reason');
    final hints=Store.rowList(task['skipped']);
    final failed=number(task,'failed'),added=number(task,'added'),used=number(task,'loaded');
    return _banner(c,store,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      _title240(c,'$state · ${modes[task["mode"]]??"历史标注"}'),
      const SizedBox(height:8),
      if(state!='已撤销')...[
        Text('${phase+1} / 8　${label(task,"title")}'),
        if(extra.isNotEmpty)Text(extra),
        if(phase!=0)...[
          const SizedBox(height:8),
          _caption240(c,'处理 ${number(task,"done")} / ${number(task,"total")} 项 · 剩余 $left · 需处理 $failed'),
          if(pace>0&&left>0)_caption240(c,'每分钟 ${(pace*60).toStringAsFixed(1)} 项 · 约 ${(left/pace/60).ceil()} 分钟，不含等待'),
          if(phase>=4)Text('$used 件进入学习 · ${number(task,"valid")} 个标签通过独立验证'),
          if(phase>=5)Text('${number(task,"affected")} 件新增 $added 个标签 · ${number(task,"suggested")} 项建议'),
          for(final line in hints)_caption240(c,'跳过 ${number(line,"n")} 条 · ${label(line,"reason")}'),
        ],
        Wrap(spacing:10,children:[
          if(active)_jump('暂停整理',()=>act('pause')),
          if(state=='暂停'||state=='失败')_jump('继续整理',()=>act('resume')),
          _jump('撤销本次整理',()=>act('undo')),
        ])
      ]
    ]));
  }
  Widget work(RowData r,{bool error=false})=>LibraryRow(
    title:Text(label(r,'text','未命名作品'),maxLines:1,overflow:TextOverflow.ellipsis),
    subtitle:Text(error?label(r,'reason'):[label(r,'labels'),if(number(r,'suggested')>0)'${number(r,"suggested")} 项建议'].where((s)=>s.isNotEmpty).join(' · ')),
    trailing:const GlyphIcon(Glyphs.chevronForward),
    onTap:()=>openLocalWork(context,store,{'id':r['work'],'title':r['text']}));
  @override Widget build(BuildContext c){
    final enabled=scan['enabled']==true;
    final old=number(scan,'legacy'),held=number(scan,'held');
    final choices=!active&&!const {'失败','暂停'}.contains(task['state']);
    final errors=Store.rowList(task['errors']),recent=Store.rowList(task['recent']);
    return LibraryPage(children:[
      _Top(widget.organize?'学习并补标':'历史标注',back:true,actions:[_round(c,'刷新',const GlyphIcon(AppGlyphs.elapsed),read)]),
      Expanded(child:ListView(padding:const EdgeInsets.fromLTRB(14,5,14,36),children:[
        if(problem.isNotEmpty)LibraryRow(title:Text(problem),trailing:_jump('重试',read)),
        if(task.isNotEmpty)card(c),
        if(scan.isNotEmpty)...[
          if(widget.organize)_caption240(c,'先学习已授权的人工标注，再用本机特征补标。仅本条、停用词和私密作品不会进入学习。',lines:4),
          if(const {'暂停','失败'}.contains(task['state'])&&task['mode']!='learn'&&scan['personal']==false)
            LibraryRow(title:const Text('本机预测已关闭，须开启后才能继续补标。'),
              trailing:_jump('开启预测',()=>act('personal',value:true))),
          _heading(c,'我的标注',action:_jump('集中确认',()async{
            await pushLibraryPage<void>(c,_Proposals241(store));
            if(mounted)await read();
          })),
          _panel(c,Column(children:[
            LibraryRow(title:Text('${number(scan,"works")} 件作品 · ${number(scan,"votes")} 条人工决定'),
              subtitle:Text('已学习 ${number(scan,"learned")} 条（${number(scan,"active")} 件） · 未学习 ${number(scan,"pending")} 条\n需提取 ${number(scan,"extract")} 件 · 已知不可读 ${number(scan,"missing")} 件 · 独立验证 $held 件')),
            for(final entry in _map(scan['blocked']).entries)
              LibraryRow(title:Text(entry.key),trailing:Text('${entry.value} 条')),
            toggle('从我的纠正中学习','仅使用本机画面和人工正反例。',enabled,(v)=>act('learn',value:v)),
            if(enabled)toggle('学习后自动更新相似历史作品','自动应用仍需逐词授权并通过独立验证。',scan['auto']==true,(v)=>act('reclass',value:v)),
          ])),
          if(choices&&enabled)...[
            _heading(c,'整理范围'),
            if(selectionChanged)_caption240(c,'标注或验证样本有变化，请重新选择转入范围。'),
            if(old+held>0)_panel(c,Column(children:[
              if(old>0)toggle('转入旧标注 · $old 件','旧版未记录用途的决定。明确关闭学习或仅标注的决定会跳过。',legacy,(v)=>setState((){legacy=v;selectionChanged=false;})),
              if(held>0)toggle('把独立验证转为学习 · $held 件','原成绩随即作废。自动应用前须另选新的独立样本。',hold,(v)=>setState((){hold=v;selectionChanged=false;})),
            ])),
            const SizedBox(height:8),
            Wrap(spacing:7,runSpacing:6,children:[
              for(final item in modes.entries)
                prism.Chip(label:item.value,selected:mode==item.key,onPressed:()=>setState(()=>mode=item.key))
            ]),
            const SizedBox(height:10),
            _caption240(c,'仅在本机运行，不发起云端请求。保留人工标注和排除。开始新批次将结束上一批的撤销期。',lines:4),
            const SizedBox(height:10),
            if(mode!='learn'&&scan['personal']==false)
              LibraryRow(title:const Text('本机预测已关闭'),subtitle:const Text('可只学习，或开启后继续补标。'),
                trailing:_jump('开启预测',()=>act('personal',value:true)))
            else
              _cta231(c,saving?'正在保存…':widget.organize&&mode!='learn'?'开始学习并补标':'学习全部历史标注',()=>act('begin')),
          ],
          if(errors.isNotEmpty)...[_heading(c,'需处理'),for(final row in errors)work(row,error:true)],
          if(recent.isNotEmpty)...[_heading(c,'最近更新'),for(final row in recent)work(row)],
        ]else if(problem.isEmpty)_caption240(c,'正在核对标注和可用特征…'),
      ])),
    ]);
  }
}

class _Proposals241 extends StatefulWidget{
  const _Proposals241(this.store);
  final Store store;
  @override State<_Proposals241> createState()=>_ProposalState();
}
class _ProposalState extends State<_Proposals241>{
  List<RowData> rows=[];
  bool more=true;
  String error='';
  @override void initState(){super.initState();load();}
  Future<void> load({bool next=false})async{
    try{
      final page=Store.rowList(await Store.call('proposals241',{'offset':next?rows.length:0}));
      if(mounted)setState((){error='';rows=[if(next)...rows,...page];more=page.length==40;});
    }on PlatformException catch(e){
      if(mounted)setState(()=>error=e.message??'无法读取建议');
    }
  }
  @override Widget build(BuildContext c)=>LibraryPage(children:[
    const _Top('待确认建议',back:true),
    Expanded(child:ListView.builder(itemCount:rows.length+1,itemBuilder:(c,i){
      if(i==rows.length){
        if(error.isNotEmpty)return LibraryRow(title:Text(error),trailing:_jump('重试',load));
        if(rows.isEmpty)return LibraryRow(title:Text(more?'正在读取…':'暂时没有需要确认的建议'));
        return more?_jump('更多建议',()=>load(next:true)):const SizedBox(height:18);
      }
      final row=rows[i];final work=number(row,'work');
      return _panel(c,LibraryRow(
        title:Text(label(row,'name')),subtitle:Text('${label(row,"text")} · ${number(row,"basis")} 个参考示例'),
        trailing:_jump('核对',()async{
          await _edit231(c,widget.store,[work],accept:label(row,'tag'));
          if(mounted)await load();
        }),
        onTap:()=>openLocalWork(c,widget.store,{'id':work,'title':row['text']})));
    })),
  ]);
}
