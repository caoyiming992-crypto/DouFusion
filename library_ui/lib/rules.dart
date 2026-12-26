part of 'main.dart';

const _conditions241={'v':'本机画面','k':'视觉证据','m':'人工标注','b':'指认区域','s':'个人示例','t':'标题文字'};
const _places241={'work':'同一作品','frame':'同一画面','person':'同一主体'};
RowData _object241(RowData row,String key)=>row[key]==null?{}:_map(jsonDecode(row[key] as String));
String _formula241(Object? tree){
  if(tree is String)return '${_conditions241[tree[0]]}「${tree.substring(2)}」';
  final list=tree as List;
  if(list.length==1)return '选择条件';
  final body=list.skip(1).map(_formula241);
  if(list.first=='not')return '排除（${body.first}）';
  return body.join(list.first=='all'?' 且 ':' 或 ');
}
String _describe241(RowData s)=>
    '${_places241[s["scope"]]} · ${_formula241(s["tree"])} → ${_strings(s["tags"]).join("、")}';

Widget _pills241(Map<String,String> choices,String value,ValueChanged<String> change)=>
    _strip231([for(final pair in choices.entries)prism.Chip(label:pair.value,
      selected:pair.key==value,onPressed:()=>change(pair.key))]);

Future<String?> _choose241(BuildContext c, Store store,String title,Map<String,String> options,{Map<String,String> notes=const {}})=>
    _sheet<String>(c,store,(ctx)=>ListView(padding:const EdgeInsets.all(16),children:[
      _heading(ctx,title),
      for(final entry in options.entries)LibraryRow(
        title:Text(entry.value),subtitle:notes.containsKey(entry.key)?Text(notes[entry.key]!):null,
        onTap:()=>Navigator.pop(ctx,entry.key))
    ]));

class RulePage241 extends StatefulWidget{
  const RulePage241(this.store,{super.key,this.ids=const [],this.filter,this.tag=''});
  final Store store;
  final List<int> ids;
  final RowData? filter;
  final String tag;
  @override State<RulePage241> createState()=>_RuleState241();
}
class _RuleState241 extends State<RulePage241> with _VisibleRefresh<RulePage241>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'learning','policy','availability','ai_hit'};
  RowData data={};
  int serial=0;
  String error='';
  int get id=>widget.ids.length==1?widget.ids.single:0;
  @override void initState(){super.initState();read();}
  @override void refresh(){read();}
  Future<void> read()async{
    final ticket=++serial;
    try{
      final result=_map(await Store.call('rules241',{'work':id}));
      if(mounted&&ticket==serial)setState((){data=result;error='';});
    }on PlatformException catch(e){
      if(mounted&&ticket==serial)setState(()=>error=e.message??'规则读取失败');
    }
  }
  Future<void> edit([RowData? row])async{
    await pushLibraryPage<void>(context,_EditRule241(widget,row:row));
    if(mounted)read();
  }
  Future<void> change(RowData rule,String key)async{
    if(key=='delete'&&!await _confirmCopy(context,store,'删除这条规则？',
        '清除这条规则的试运行及派生结果，手动决定和原件不受影响。','删除'))return;
    final resume=label(rule,'resume');
    if(key=='on'&&resume.isNotEmpty&&!await _confirmCopy(context,store,'继续使用已绑定的版本？',
        '恢复后依照以下版本复核。保存草稿不会替换它们。\n$resume','按原版本启用'))return;
    if(!mounted)return;
    final text=await _ai('rule241',{'spec':{'id':rule['id'],'base':rule['rev'],'resume':resume},'key':key});
    if(text.startsWith('已'))store.changes.value={'rules'};
    if(!mounted)return;
    await read();
    if(mounted&&!text.startsWith('已'))await _report(context,store,text);
  }
  Widget rule(BuildContext c,RowData row){
    final s=_object241(row,'spec');
    final enabled=number(row,'enabled')==1;
    final draft=number(row,'live')!=number(row,'rev');
    final proof=Store.rowList(data['proofs']).where((p)=>p['id']==row['id']).firstOrNull;
    final saved=label(row,'resume');
    void results(bool hints)=>_results(c,store,{'boundRule':row['id'],'reviewOnly':hints,
      'name':'${s["name"]} · ${hints?"待确认":"已应用"}'});
    return Padding(padding:const EdgeInsets.only(bottom:9),child:_panel(c,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      LibraryRow(title:_one(label(s,'name')),onTap:()=>edit(row),
        subtitle:Text('${enabled?number(row,"live")>0?"新作 v${row["live"]}":"已选作品":number(row,"live")==0&&number(row,"bound")==0?"草稿":"已停用"} · ${draft&&saved.isNotEmpty?"草稿 ":""}v${row["rev"]} · ${s["auto"]==true?"自动添加":"仅建议"}'),
        trailing:number(row,'live')>0||number(row,'bound')>0?_toggle240(store,'启用 ${s["name"]}',enabled,(v)=>change(row,v?'on':'off')):null),
      _caption240(c,_describe241(s),lines:4),
      if(saved.isNotEmpty)Text('${enabled?"生效版本":"恢复时使用"}\n$saved',style:prism.AppTextStyle.body.of(c)),
      if(proof!=null)...[
        if(proof['rev']!=row['rev'])Text('本作依据 · v${proof["rev"]} · ${label(_object241(proof,"spec"),"name")}'),
        _proof241(c,store,id,_object241(proof,'result')),
      ],
      if(enabled)Wrap(spacing:6,children:[
        _jump('已应用 ${number(row,"matches")}',()=>results(false)),
        if(number(row,'ideas')>0)_jump('待确认 ${number(row,"ideas")}',()=>results(true)),
      ]),
      Wrap(spacing:6,children:[
        _jump('编辑与试跑',()=>edit(row)),
        _jump('删除',()=>change(row,'delete')),
      ]),
    ])));
  }
  @override Widget build(BuildContext c){
    final rules=Store.rowList(data['rules']);
    final pending=number(data,'pending');
    return LibraryPage(children:[
      _Top('识别规则',back:true,actions:[_jump('新建',edit)]),
      Expanded(child:ListView(padding:const EdgeInsets.fromLTRB(14,4,14,30),children:[
        _banner(c,store,LibraryRow(title:const Text('试运行记录'),subtitle:Text(pending>0?'$pending 件等待复核':'先看影响，再决定是否应用'),
            trailing:const GlyphIcon(Glyphs.chevronForward),
            onTap:()=>pushLibraryPage<void>(c,TrialPage241(store)))),
        if(error.isNotEmpty)LibraryRow(title:Text(error),trailing:_jump('重试',read)),
        _heading(c,'我的规则',action:_jump('逐词调节',()async{
          final tags=await _pick241(c,store,[]);
          if(c.mounted&&tags!=null&&tags.isNotEmpty)await _tune241(c,store,tags.toList());
        })),
        if(data.isNotEmpty&&rules.isEmpty)_panel(c,LibraryRow(title:const Text('从想找到的画面开始'),
          subtitle:const Text('给它一个标签，再选要看到的条件。默认只给建议，随时可以回看或撤销。'),
          onTap:edit)),
        for(final r in rules)rule(c,r),
        if(id>0)_jump('为本作品框选教学',()=>pushLibraryPage<void>(c,RegionPage241(store,id))),
      ])),
    ]);
  }
}

class _EditRule241 extends StatefulWidget{
  const _EditRule241(this.origin,{this.row});
  final RulePage241 origin;
  final RowData? row;
  @override State<_EditRule241> createState()=>_RuleEditor241();
}
class _RuleEditor241 extends State<_EditRule241>{
  Store get store=>widget.origin.store;
  late final RowData s;
  bool busy=false;
  String error='';
  final hints=<String,String>{};
  @override void initState(){
    super.initState();
    final initial=widget.row;
    s=initial==null?{
      'name':'','base':0,'id':'g${DateTime.now().microsecondsSinceEpoch}','tags':<String>[],
      'scope':'work','media':'全部','tree':<dynamic>['all'],'min':1,'gap':0,
      'softNot':false,'auto':false,
    }:{..._object241(initial,'spec'),'base':initial['rev']};
    if(initial==null&&widget.origin.tag.isNotEmpty)output([widget.origin.tag]);
    unawaited(abilities(s['tree']));
  }
  void output(List<String> tags){
    final before=_strings(s['tags']).join('、');
    if(label(s,'name')==before||label(s,'name').isEmpty)s['name']=tags.join('、');
    s['tags']=tags;
  }
  Future<void> abilities(Object? tree)async{
    if(tree is List){
      for(final node in tree.skip(1)){if(mounted)await abilities(node);}
      return;
    }
    final key=tree as String;
    if(hints.containsKey(key))return;
    final word=key.substring(2);
    try{
      final info=_map(await Store.call('ruleHint241',{'tag':word,'type':key[0]}));
      if(mounted)setState(()=>hints[key]=label(info,'note'));
    }on PlatformException catch(e){
      if(mounted)setState(()=>hints[key]=e.message??'未能检查可用性');
    }
  }
  Future<void> rename()async{
    final name=await askText(context,store,'规则名称','仅在本机显示',label(s,'name'));
    if(name!=null&&mounted)setState(()=>s['name']=name);
  }
  Future<void> create()async{
    final word=await askText(context,store,'新建输出标签','输入新名称');
    if(word==null||!mounted)return;
    final note=await _ai('privateWord',{'key':word,'value':true});
    if(!mounted)return;
    if(note.startsWith('已创建')){setState(()=>output([..._strings(s['tags']),word]));}
    else{await _report(context,store,note);}
  }
  Future<void> chooseOutput()async{
    final chosen=await _pick241(context,store,_strings(s['tags']));
    if(chosen!=null&&mounted)setState(()=>output(chosen.toList()));
  }
  Future<void> add(List node,{bool exclude=false,int? at})async{
    final source=await _choose241(context,store,'依据来源',_conditions241,notes:const {
      'v':'只用本机模型支持的概念','k':'只接受有效画面证据','m':'你主动添加或明确排除的标签',
      'b':'用框选教学指认的真实位置','s':'未达标的示例只能辅助建议','t':'仅在已开启标题识别时可用',
    });
    if(source==null||!mounted)return;
    final selected=await _pick241(context,store,const []);
    if(selected==null||selected.isEmpty||!mounted)return;
    final parts=[for(final key in selected)'$source|$key'];
    setState((){
      if(at!=null)node.removeAt(at);
      node.insertAll(at??node.length,parts.map<dynamic>((leaf)=>exclude?<dynamic>['not',leaf]:leaf));
    });
    await abilities(<dynamic>['all',...parts]);
  }
  Widget group(BuildContext c,List node,[int depth=0]){
    final negative=node.first=='not';
    final target=negative?node[1] as List:node;
    final op=target.first as String;
    return _panel(c,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      if(negative)_caption240(c,'排除此条件组'),
      _pills241(const {'all':'全部符合','any':'符合任一'},op,(v)=>setState(()=>target[0]=v)),
      for(int i=1;i<target.length;i++)line(c,target,i,depth),
      Wrap(spacing:6,children:[
        _jump('加条件',()=>add(target)),
        _jump('加排除',()=>add(target,exclude:true)),
        if(depth<3)_jump('条件组',()=>setState(()=>target.add(<dynamic>['all']))),
      ]),
    ]),padding:EdgeInsets.symmetric(horizontal:depth>0?6:12,vertical:7));
  }
  Widget line(BuildContext c,List node,int i,int depth){
    final entry=node[i];
    final neg=entry is List&&entry.first=='not';
    final leaf=neg?entry[1]:entry;
    void toggle()=>setState(()=>node[i]=neg?leaf:<dynamic>['not',leaf]);
    void remove()=>setState(()=>node.removeAt(i));
    if(leaf is List){
      return Column(children:[group(c,entry,depth+1),
        Wrap(children:[_jump(neg?'不排除该组':'排除该组',toggle),_jump('移除组',remove)])]);
    }
    return Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
      LibraryRow(title:Text(_formula241(entry)),subtitle:Text(hints[leaf]??'检查可用性…'),
        onTap:()=>add(node,exclude:neg,at:i),trailing:_round(c,'删除条件',const GlyphIcon(Glyphs.close),remove)),
      _jump(neg?'改为符合':'改为排除',toggle),
    ]);
  }

  Future<void> write(String key)async{
    if(busy)return;
    setState((){error='';busy=true;});
    try{
      if(key=='dry'){
        final origin=widget.origin, total=origin.ids.length;
        final params=<String,Object?>{if(origin.filter!=null)'filter':origin.filter};
        final count=_map(await Store.call('dryScope',params));
        if(!mounted)return;
        final all=number(count,'all');
        final range=await _choose241(context,store,'选择试运行作品',{
          if(total==1)'本条':'本条作品',
          if(total>0)'选中':'已选 $total 件',
          if(origin.filter!=null)'筛选':'当前筛选 · ${count["subset"]} 件',
          '最近':'最近 ${all<20?all:20} 件',
          '全部':'全库 $all 件',
        },notes:{'全部':'仅离线比较，不会改标签或学习记录。未提交的结果保留一天。'});
        if(range==null||!mounted)return;
        final token='d${DateTime.now().microsecondsSinceEpoch}';
        final note=await _ai('dry241',{'key':'start','spec':s,'range':range,'ids':origin.ids,'token':token,...params});
        if(!mounted)return;
        if(!note.startsWith('试运行 ')){error=note;return;}
        final data=_map(await Store.call('dry241',{'token':token}));
        if(!mounted)return;
        final task=Store.rowList(data['tasks']).where((r)=>r['token']==token).firstOrNull;
        if(task==null){error='未找到本批记录，请查看试运行记录';return;}
        final committed=await pushLibraryPage<bool>(context,TrialPage241(store,batch:number(task,'batch')));
        if(committed==true&&mounted)Navigator.pop(context);
      }else{
        final note=await _ai('rule241',{'key':key,'spec':s});
        if(!mounted)return;
        if(note.startsWith('已保存')||note.startsWith('仅对')){
          store.changes.value={'learning'};
          Navigator.pop(context);
        }else{error=note;}
      }
    }on PlatformException catch(e){
      error=e.message??'未能读取试运行范围';
    }finally{if(mounted)setState(()=>busy=false);}
  }
  @override Widget build(BuildContext c){
    final words=_strings(s['tags']);
    final scope=label(s,'scope');
    final count=number(s,'min');
    final consent=s['auto']==true;
    return LibraryPage(children:[
      _Top(widget.row==null?'新建规则':'编辑规则',back:true,actions:[
        _jump('保存草稿',()=>write('draft'))]),
      Expanded(child:AbsorbPointer(absorbing:busy,child:ListView(padding:const EdgeInsets.fromLTRB(14,3,14,20),children:[
        _heading(c,'要加什么标签',action:_jump('创建新词',create)),
        _panel(c,Column(children:[
          LibraryRow(title:Text(words.isEmpty?'选择输出标签':words.join('、')),
            trailing:const GlyphIcon(Glyphs.chevronForward),onTap:chooseOutput),
          if(words.isNotEmpty)LibraryRow(title:_one('名称 · ${s["name"]}'),onTap:rename,
            trailing:_jump('改名',rename)),
        ])),
        _heading(c,'看到什么'),
        group(c,s['tree'] as List),
        _heading(c,'出现在哪里'),
        _pills241(_places241,scope,(v)=>setState((){
          s['scope']=v;
          if(v=='work'){s['min']=1;s['gap']=0;}
        })),
        const SizedBox(height:7),
        _pills241(const {'全部':'全部作品','视频':'视频','图片':'图片','实况':'实况'},label(s,'media'),(v)=>setState(()=>s['media']=v)),
        if(scope!='work')...[
          _caption240(c,scope=='frame'?'同一子项、轨道与帧。手标和标题不能证明同框。':
            '在同一个选框内选中多个标签，开启「框内标签同属一个主体」。不同框不合并，归属不清时不自动添加。'),
          _heading(c,'至少出现'),
          _pills241({for(final n in [1,2,3,4,6,8])'$n':'$n 帧'},'$count',(v)=>setState((){
            s['min']=int.parse(v);if(v=='1')s['gap']=0;
          })),
          if(count>1)...[
            _caption240(c,'连续画面的最大间隔，切镜或重复帧不拼接'),
            _pills241(const {'0':'不要求连续','300':'0.3 秒','500':'0.5 秒','1000':'1 秒','2000':'2 秒'},'${s["gap"]}',(v)=>setState(()=>s['gap']=int.parse(v))),
          ]
        ],
        _heading(c,'排除依据'),
        _pills241(const {'strict':'确认不含','soft':'不确定时先建议'},s['softNot']==true?'soft':'strict',
          (v)=>setState(()=>s['softNot']=v=='soft')),
        LibraryRow(title:const Text('自动添加'),
          subtitle:Text(consent?'只添加已被有效依据证实的结果，不会覆盖你的决定。':'仅给建议，确认后再添加。'),
          onTap:()=>setState(()=>s['auto']=!consent),
          trailing:_toggle240(store,'自动添加',consent,(v)=>setState(()=>s['auto']=v))),
        _caption240(c,_describe241(s),lines:6),
      ]))),
      if(error.isNotEmpty)Padding(padding:const EdgeInsets.symmetric(horizontal:12),child:Text(error)),
      Padding(padding:const EdgeInsets.fromLTRB(14,5,14,8),child:_pair240(c,busy?'处理中':'试一下',()=>write('dry'),'只用在新作品',()=>write('new'))),
    ]);
  }
}

Widget _proof241(BuildContext c,Store store,int work,RowData result,{bool trial=false}){
  final more=_strings(result['plus']),less=_strings(result['minus']),ideas=_strings(result['hints']);
  final proof=Store.rowList(result['proof']);
  return Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
    if(trial&&more.isNotEmpty)Text('预计新增 · ${more.join("、")}'),
    if(trial&&less.isNotEmpty)Text('预计撤回 · ${less.join("、")}'),
    if(!trial)Wrap(spacing:4,children:[
      for(final tag in Store.rowList(result['hits']).map((h)=>label(h,'tag')).toSet())
        _jump(tag,()=>_results(c,store,{'all':[tag],'name':tag})),
    ]),
    if(result['retained']==true)const Text('仍有其他来源，原标签会保留'),
    if(ideas.isNotEmpty)Wrap(spacing:4,children:[for(final v in ideas)
      _jump('确认 $v',()=>_edit231(c,store,[work],accept:v))]),
    _caption240(c,label(result,'reason'),lines:4),
    if(proof.isNotEmpty)_strip231([for(final x in proof)
      _jump('第 ${number(x,"slot")+1} 项 · ${number(x,"ms")<0?"静图":"${(number(x,"ms")/1000).toStringAsFixed(2)} 秒"}',()async{
        final ok=await Store.call('preview',{'id':x['item'],'seekMs':x['ms']});
        if(ok!=true&&c.mounted)await _report(c,store,'对应原件当前不可用，请在详情重新关联。');
      })]),
  ]);
}

class TrialPage241 extends StatefulWidget{
  const TrialPage241(this.store,{super.key,this.batch=0});
  final Store store;
  final int batch;
  @override State<TrialPage241> createState()=>_TrialState241();
}
class _TrialState241 extends State<TrialPage241> with _VisibleRefresh<TrialPage241>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'learning','availability','policy','ai_hit'};
  RowData data={};
  String group='',error='';
  int page=0,seq=0;
  bool writing=false,touched=false;
  @override void initState(){super.initState();refresh();}
  @override void refresh()=>unawaited(load());
  Future<void> load()async{
    final ticket=++seq;
    try{
      final r=_map(await Store.call('dry241',{'batch':widget.batch,'group':group,'offset':40*page}));
      if(ticket==seq&&mounted)setState((){data=r;error='';});
    }on PlatformException catch(e){
      if(ticket==seq&&mounted)setState(()=>error=e.message??'读取试运行失败');
    }
  }
  Future<void> act(String k)async{
    if(writing)return;
    if(k=='apply'&&!await _confirmCopy(context,store,'应用到这批作品？','仅提交当前比较范围，人工决定优先。可从试运行记录撤销。','应用到这批'))return;
    if(!mounted)return;
    setState(()=>writing=true);
    final msg=await _ai('dry241',{'batch':widget.batch,'key':k});
    if(!mounted)return;
    writing=false;
    if(k=='cancel'&&msg.startsWith('已取消')){Navigator.pop(context);return;}
    if(msg.startsWith('开始应用'))touched=true;
    store.changes.value={'learning','ai_hit'};
    await load();
    if(mounted&&!msg.startsWith('已')&&!msg.startsWith('开始')&&!msg.startsWith('重新'))await _report(context,store,msg);
  }
  String progress(RowData t){
    final step=label(t,'stage'),state=label(t,'state');
    final n=step=='试运行'?t['tested']:step=='应用'?t['applied']:number(t,'total')-number(t,'applied');
    final note=label(t,'note');
    return '$step · $state · $n / ${t["total"]}${note.isEmpty?"":" · $note"}';
  }
  Widget banner(BuildContext c,RowData task){
    final stage=label(task,'stage'),state=label(task,'state');
    final counts=Store.rowList(data['counts']);
    final stale=number(task,'stale');
    final summary=counts.fold((0,0),(a,x)=>(a.$1+number(x,'added'),a.$2+number(x,'removed')));
    final spec=_object241(task,'spec');
    return _banner(c,store,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      _title240(c,label(spec,'name')),
      _caption240(c,_describe241(spec),lines:4),
      Text(progress(task)),
      if(stage=='试运行')Text(stale>0?'$stale 件依据已变，需重新比较':'标签变化 · 新增 ${summary.$1} · 撤回 ${summary.$2}'),
      Wrap(spacing:5,children:[
        if(state=='等待')_jump('暂停',()=>act('pause')),
        if(state=='暂停'||state=='失败')_jump('继续',()=>act('resume')),
        if(stage=='试运行')...[
          if(state=='已变化'||stale>0)_jump('更新比较',()=>act('update'))
          else if(state=='可应用')_jump('应用到这批',()=>act('apply')),
          _jump('取消试跑',()=>act('cancel')),
        ]else if(stage=='应用')_jump('撤销本批',()=>act('undo')),
      ]),
    ]));
  }
  @override Widget build(BuildContext c){
    final all=widget.batch==0,tasks=Store.rowList(data['tasks']);
    final counts=Store.rowList(data['counts']),items=Store.rowList(data['items']);
    final task=tasks.firstOrNull;
    return LibraryPage(children:[
      _Top(all?'试运行记录':'本机试运行',back:true,onBack:()=>Navigator.pop(c,touched),
        actions:[_round(c,'刷新',const GlyphIcon(AppGlyphs.elapsed),refresh)]),
      Expanded(child:ListView(padding:const EdgeInsets.fromLTRB(14,6,14,24),children:[
        if(error.isNotEmpty)Text(error),
        if(data.isNotEmpty&&task==null)Text(all?'还没有试运行。新建规则，先用几件作品试一下。':'试运行已取消或过期。'),
        if(all)...[
          _caption240(c,'最近 30 次。试运行保持隔离，未应用的草稿结果保留一天。'),
          for(final r in tasks)
            LibraryRow(title:_one(label(_object241(r,'spec'),'name')),subtitle:Text(progress(r)),
              trailing:const GlyphIcon(Glyphs.chevronForward),
              onTap:()async{await pushLibraryPage<bool>(c,TrialPage241(store,batch:number(r,'batch')));if(mounted)refresh();}),
        ]else if(task!=null)...[
          banner(c,task),
          _strip231([for(final tag in ['',for(final row in counts)label(row,'category')])
            prism.Chip(label:tag.isEmpty?'全部':'$tag ${counts.firstWhere((r)=>r["category"]==tag)["n"]}',
              selected:tag==group,onPressed:(){group=tag;page=0;refresh();})]),
          for(final row in items)_panel(c,Builder(builder:(c){
            final result=_object241(row,'result'),work=number(row,'id');
            return Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
              LibraryRow(leading:_cover240(work),title:_one(label(row,'text','未命名作品')),
                subtitle:Text(number(row,'dirty')>0?'依据已变':label(result,'state',label(row,'state'))),
                onTap:()=>openLocalWork(c,store,{'id':work,'title':row['text']})),
              if(result.isNotEmpty)_proof241(c,store,work,result,trial:task['stage']=='试运行'),
              _jump('纠正并学习',()async{await _edit231(c,store,[work]);if(mounted)refresh();}),
            ]);
          })),
          Wrap(children:[
            if(page>0)_jump('上一页',(){page--;refresh();}),
            if(items.length==40)_jump('下一页',(){page++;refresh();})
          ])
        ],
      ])),
    ]);
  }
}

Future<void> _tune241(BuildContext c,Store store,List<String> tags)=>
    pushLibraryPage<void>(c,_TagSettings241(store,tags));
class _TagSettings241 extends StatefulWidget{
  const _TagSettings241(this.store,this.tags);
  final Store store;
  final List<String> tags;
  @override State<_TagSettings241> createState()=>_TagSettingState241();
}
class _TagSettingState241 extends State<_TagSettings241> with _VisibleRefresh<_TagSettings241>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'learning','ai_hit','availability'};
  static const modes={
    '继承默认':'使用内置标准。',
    '非常宽松':'相近但不够确认的画面只进候选，不自动加标签。',
    '宽松':'保留更多有相似依据的建议。',
    '均衡':'使用固定的均衡判断，不随示例改变。',
    '严格':'只保留区分度更高的证据。',
    '自适应':'只用学习样本分场景校准。正反例不足时保持默认。',
  };
  late String tag=widget.tags.first;
  String mode='',error='';
  RowData data={};
  int ticket=0;
  bool saving=false;
  @override void initState(){super.initState();read();}
  @override void refresh(){if(!saving)read();}
  Future<void> read({String? option})async{
    final request=++ticket;
    if(option!=null)setState(()=>mode=option);
    try{
      final result=_map(await Store.call('tune241',{'tag':tag,if(mode.isNotEmpty)'mode':mode}));
      if(!mounted||request!=ticket)return;
      setState((){data=result;error='';if(mode.isEmpty)mode=label(result,'mode');});
    }on PlatformException catch(e){if(mounted&&request==ticket)setState(()=>error=e.message??'读取失败');}
  }
  Future<void> save()async{
    if(saving)return;
    setState(()=>saving=true);
    final msg=await _ai('tune241',{'key':tag,'value':mode});
    if(!mounted)return;
    saving=false;
    if(msg.startsWith('已更新')||msg=='档位未变'){
      store.changes.value={'learning','ai_hit'};
      await read();
    }else{await _report(context,store,msg);}
  }
  @override Widget build(BuildContext c){
    final blocked=label(data,'blocked');
    final learn=Store.rowList(data['learning']),test=_map(data['grade']),history=Store.rowList(data['history']);
    final trial=_map(data['comparison']);
    int n(int vote)=>learn.where((v)=>v['vote']==vote).firstOrNull?['n'] as int? ?? 0;
    return LibraryPage(children:[
      _Top('识别设置',back:true,actions:[
        if(blocked.isEmpty&&mode!=label(data,'mode'))_jump('保存',save)]),
      Expanded(child:ListView(padding:const EdgeInsets.fromLTRB(14,3,14,30),children:[
        if(widget.tags.length>1)_pills241({for(final k in widget.tags)k:k},tag,(v){
          tag=v;mode='';setState(()=>data={});read();}),
        if(error.isNotEmpty)LibraryRow(title:Text(error),onTap:refresh),
        if(blocked.isNotEmpty)Text(blocked)
        else if(data.isNotEmpty)...[
          _banner(c,store,Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            _title240(c,tag),
            Text('${data["available"]==true?"本机可识别":"可用示例教学"} · ${data["mode"]}'),
            _caption240(c,'已标 ${n(1)} 正 ${n(-1)} 反 · 独立预测 ${number(test,"predicted")} 次 · ${test["auto"]==true?"已开启自动应用":test["pass"]==true?"可按词授权":"仅建议"}'),
            _jump('自定义规则',()=>pushLibraryPage<void>(c,RulePage241(store,tag:tag))),
          ])),
          _heading(c,'宽松程度',action:_jump('恢复默认',()=>read(option:'继承默认'))),
          _panel(c,Column(children:[for(final opt in modes.entries)LibraryRow(
            title:Text(opt.key),subtitle:Text(opt.value),onTap:()=>read(option:opt.key),
            trailing:mode==opt.key?GlyphIcon(Glyphs.check,color:_ink(c).primary):null)
          ])),
          if(trial.isNotEmpty)Text('已有视觉依据 · ${trial["before"]} → ${trial["after"]} 件 · ${trial["ideas"]} 件待确认'),
          if(mode!=data['mode'])...[
            _caption240(c,'只调整此词。原始依据与手标保留，独立成绩重新核对后再授权自动添加。'),
            _cta231(c,'保存档位',save),
          ],
          if(history.isNotEmpty)...[
            _heading(c,'最近校准'),
            for(final entry in history)LibraryRow(title:Text(label(entry,'note')),
              subtitle:Text('${label(entry,"space").split(" · ").skip(1).join(" · ")} · 第 ${entry["rev"]} 版 · ${entry["positive"]} 正 ${entry["negative"]} 反 · 样本误报 ${entry["beforeN"]} → ${entry["afterN"]}')),
          ],
        ]
      ]))
    ]);
  }
}
