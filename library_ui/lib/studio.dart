part of 'main.dart';

Widget _strip231(Iterable<Widget> children) => SingleChildScrollView(
  scrollDirection: Axis.horizontal,
  child: Row(
    children: [
      for (final x in children)
        Padding(padding: const EdgeInsets.only(right: 6), child: x),
    ],
  ),
);
Widget _cta231(BuildContext c, String label, VoidCallback tap) => _primary(
  c,
  Center(
    child: Padding(
      padding: const EdgeInsets.symmetric(vertical: 10, horizontal: 8),
      child: Text(label, textAlign: TextAlign.center),
    ),
  ),
  tap,
);

Future<void> _edit231(BuildContext c, Store store, List<int> ids, {String? accept,String? replace}) async {
  final edit=await _sheet<RowData>(c,store,(sheet)=>_Labels231(store,ids,accept:accept,replace:replace));
  if(edit==null || !c.mounted)return;
  await _receipt250(c,store,edit);
}

// A missing preference means the user has never chosen. An explicit "off"
// must survive upgrades and edits without presenting another permission prompt.
Future<bool?> _learn250(BuildContext c,Store store,{RowData? state})async{
  final p=state??_map(await Store.call('local23',{'learnOnly':true}));
  if(!c.mounted)return null;
  if(p['learn']==true)return true;
  if(p['learnChosen']!=false)return false;
  final yes=await modal<bool>(c,store:store,title:'从我的纠正中学习？',
    message:'在本机使用你新增、补充和明确排除的标签，帮助识别相似作品。不上传画面。删除标签不会当成反例。以后可在「我的纠正」停用或撤销。',
    actions:[dialogAction(c,'暂不开启',false),dialogAction(c,'允许学习',true)]);
  if(yes==null||!c.mounted)return null;
  final reply=await _ai('learn',{'value':yes});
  if(!c.mounted)return null;
  if(reply!='已更新'){
    await _report(c,store,reply);
    return null;
  }
  p['learnChosen']=true;p['learn']=yes;
  store.changes.value={'learning'};
  return yes;
}

Future<bool> _receipt250(BuildContext c,Store store,RowData edit)async{
  final batch=number(edit,'batch');
  final undo=await modal<bool>(c,store:store,title:edit['saved']==true?'已记录纠正':'未保存',message:label(edit,'message'),
      actions:[
        if(batch!=0)dialogAction(c,'撤销这次',true),
        dialogAction(c,'好'),
      ]);
  if(undo!=true || !c.mounted)return false;
  final msg=await _ai('undo231',{'key':'$batch'});
  if(c.mounted){
    store.changes.value={'learning','ai_hit'};
    await _report(c,store,msg);
  }
  return msg.startsWith('已恢复');
}

class _Labels231 extends StatefulWidget {
  const _Labels231(
    this.store,
    this.ids, {
    super.key,
    this.practice,
    this.frameReady = true,
    this.next,
    this.onEdit,
    this.accept,
    this.replace,
    this.selection,
    this.skip,
    this.verify = false,
  });
  final Store store;
  final List<int> ids;
  final Widget? practice;
  final bool frameReady;
  final VoidCallback? next, skip, onEdit;
  final bool verify;
  final String? accept, replace;
  final Set<String>? selection;
  @override
  State<_Labels231> createState() => _LabelState231();
}

class _LabelState231 extends State<_Labels231> {
  Store get store => widget.store;
  bool get choosing=>widget.selection!=null;
  bool get browse => widget.ids.isEmpty;
  bool get practice => widget.next != null;
  String filter = '常用', query = '', message = '';
  bool busy = false, negative = false, teach = false, more = false;
  String version = '';
  final operation = '${DateTime.now().microsecondsSinceEpoch}-${UniqueKey().hashCode}';
  final teachExisting = <String>{};
  final votes = <String, int>{},
      base = <String, int>{},
      names = <String, String>{};
  final automatic=<String>{};
  final search = TextEditingController();
  late Future<RowData> catalog = load();
  Future<RowData> load() async {
    final data = _map(
      await Store.call('catalog231', {
        'id': widget.ids.length == 1 ? widget.ids.first : 0, 'ids': widget.ids,
      }),
    );
    version = label(data,'version');
    for (final row in Store.rowList(data['current'])) {
      final vote = number(row, 'manual');
      final tag=label(row,'tag');
      if (vote != 0){votes[tag]=vote;}else{automatic.add(tag);}
    }
    if(choosing){votes.addEntries(widget.selection!.map((e)=>MapEntry(e,1)));filter='全部';}
    base.addAll(votes);
    for (final row in Store.rowList(data['words'])) {
      names[label(row, 'tag')] = label(row, 'name');
    }
    final candidate=widget.accept;
    if (candidate!=null && names.containsKey(candidate)) {
      votes.putIfAbsent(candidate,()=>1);
    }
    final old=widget.replace;
    if(old!=null&&names.containsKey(old)){
      votes[old]=-1;
      filter='全部';
      message='将排除「$old」。请选择正确标签，保存后可整批撤销。';
    }
    teach = data['learn'] == true;
    return data;
  }

  @override
  void dispose() {
    search.dispose();
    super.dispose();
  }

  void pick(String k, int vote) {
    if (browse&&!choosing) {
      _results(context, store, {
        'all': [k],
      });
      return;
    }
    widget.onEdit?.call();
    setState(() {
      if (votes[k] == vote) {
        votes.remove(k);
      } else {
        votes[k] = vote;
      }
    });
  }

  Future<void> save() async {
    if (busy) return;
    final edits = {
      for (final k in {...base.keys, ...votes.keys})
        if (base[k] != votes[k] || teach && teachExisting.contains(k))
          k: votes[k] ?? 0,
    };
    if(widget.replace!=null&&(edits[widget.replace]!=-1||!edits.containsValue(1))){
      setState(()=>message='请保留原词的排除状态，并选择一个新标签');
      return;
    }
    if (edits.isEmpty) {
      setState(() => message = '请先选择标签，未选择不会作为反例');
      return;
    }
    setState(() => busy = true);
    widget.onEdit?.call();
    late final RowData result;
    try{
      final info=await catalog;
      if(!mounted)return;
      if(!widget.verify&&edits.values.any((v)=>v!=0)&&info['learnChosen']==false){
        final choice=await _learn250(context,store,state:info);
        if(!mounted)return;
        if(choice==null){setState(()=>busy=false);return;}
        teach=choice;
      }
      final reply=await Store.call('aiAction', {
        'action':'edit231','changes': edits, 'ids':widget.ids, 'teach':teach,
        'operation':operation, 'version':version,
        'origin':practice?'练习':widget.accept!=null?'确认建议':widget.ids.length==1?'标注':'批量',
        'verify':widget.verify, 'advance':practice, 'receipt':true,
      });
      // 2.3.1 hosts return the previous short acknowledgement without an undo key.
      result=reply is String ? {'saved':reply.startsWith('已保存 '),'message':reply} : _map(reply);
    }on PlatformException catch(e){
      if(mounted)setState((){busy=false;message=e.message??'保存失败，请重试';});
      return;
    }
    if(!mounted)return;
    if(result['saved']!=true){
      setState((){busy=false;message=label(result,'message','未保存，请重试');});
      return;
    }
    store.changes.value={'learning','ai_hit'};
    if(practice){
      widget.next!();
    }else{
      Navigator.of(context).pop(result);
    }
  }

  Widget body(BuildContext c, RowData data) {
    final words = Store.rowList(data['words']).toList(),
        aliases = _map(data['aliases']);
    String key(RowData row) => label(row, 'tag');
    final kinds = <String>{
      '常用',
      '全部',
      '已使用',
      '我标过',
      '我创建',
      '最近',
      for (final w in words)
        if (label(w, 'kind').isNotEmpty) label(w, 'kind'),
    };
    String norm(String text) =>
        text.trim().toLowerCase().replaceAll(RegExp(r'\s+'), '');
    final q = norm(query);
    final visible = words.where((w) {
      final tag = key(w);
      if (q.isNotEmpty)
        return norm('$tag ${names[tag]}').contains(q) ||
            aliases.entries.any(
              (e) => e.value == tag && norm(e.key).contains(q),
            );
      return switch (filter) {
        '我标过' => number(w, 'mine') > 0,
        '已使用' => number(w, 'n') > 0,
        '我创建' => w['custom'] == true,
        '最近' => number(w, 'recent') > 0,
        '常用' || '全部' => true,
        _ => label(w, 'kind') == filter,
      };
    }).toList();
    if (filter == '最近' || filter == '常用')
      visible.sort(
        (a, b) => number(
          b,
          filter == '最近' ? 'recent' : 'n',
        ).compareTo(number(a, filter == '最近' ? 'recent' : 'n')),
      );
    final match =
        aliases.entries
            .where((e) => norm(e.key) == q)
            .firstOrNull
            ?.value
            ?.toString() ??
        words
            .where((w) => norm(key(w)) == q || norm(label(w, 'name')) == q)
            .map(key)
            .firstOrNull;
    final learning = data['learn'] == true;
    final work=_map(data['work']);
    final suggested=automatic.difference(votes.keys.toSet());
    Widget chip(String k, String text) => GestureDetector(
      onLongPress: browse ? null : () => pick(k, -1),
      child: prism.Chip(
        label: '${votes[k] == -1 ? "排除 · " : ""}$text',
        selected: votes.containsKey(k),
        onPressed: () => pick(k, negative ? -1 : 1),
      ),
    );
    final compact =
        MediaQuery.sizeOf(c).height < 600 ||
        MediaQuery.viewInsetsOf(c).bottom > 30;
    return Column(
      children: [
        Expanded(
          child: ListView(
            padding: const EdgeInsets.fromLTRB(14, 4, 14, 20),
            children: [
              if (widget.practice != null) widget.practice!,
              if(widget.frameReady)...[
              if(choosing)_heading(c,'选标签 · 已选 ${votes.length} 个'),
              if (!browse) ...[
                if(!practice && !compact && work.isNotEmpty)
                  LibraryRow(leading:SizedBox.square(dimension:46,child:LibraryClip(child:Art(widget.ids.single))),
                    title:_one(label(work,'text','本地作品')),
                    subtitle:_caption240(c,'点已有标签确认，点 × 排除误判')),
                if(!practice && suggested.isNotEmpty)
                  _strip231([for(final k in suggested)
                    Row(mainAxisSize:MainAxisSize.min,children:[
                      prism.Chip(label:names[k]??k,onPressed:()=>pick(k,1)),
                      _round(c,'排除 ${names[k]??k}',const GlyphIcon(Glyphs.close),()=>pick(k,-1)),
                    ])]),
                _heading(
                  c,
                  '人工标注 · ${votes.length}',
                  action: prism.TextButton(
                    onPressed: () => setState(() => negative = !negative),
                    child: Text(negative ? '切回符合' : '明确不符合'),
                  ),
                ),
                if (votes.isNotEmpty)
                  Wrap(
                    spacing: 6,
                    runSpacing: 5,
                    children: [
                      for (final e in votes.entries)
                        prism.Chip(
                          label:
                              '${e.value < 0 ? "不符合 · " : ""}${names[e.key] ?? e.key} ×',
                          selected: true,
                          onPressed: () => pick(e.key, e.value),
                        ),
                    ],
                  ),
                if (!practice &&
                    data['topics'] is List &&
                    (data['topics'] as List).isNotEmpty) ...[
                  _heading(c, '标题里的新话题'),
                  const Text('点选并保存才加入我的词库，未选的不会自动建词。'),
                  _strip231([
                    for (final word
                        in (data['topics'] as List).whereType<String>())
                      chip(word, word),
                  ]),
                ],
                if (negative) const Text('当前点选将标记为不符合。未选词保持未知。'),
              ],
              const SizedBox(height: 8),
              _search(
                c,
                store,
                '搜索标签、别名或新建',
                (v) => setState(() => query = v),
                controller: search,
              ),
              const SizedBox(height: 8),
              if (q.isNotEmpty && !browse)
                _jump(
                  match == null ? '创建「${query.trim()}」并选中' : '选择已有 · $match',
                  () {
                    final tag = match ?? query.trim();
                    if (negative ? votes[tag] != -1 : votes[tag] != 1)
                      pick(tag, negative ? -1 : 1);
                    search.clear();
                    setState(() => query = '');
                  },
                ),
              if (q.isEmpty)
                _strip231([
                  for (final k in kinds)
                    prism.Chip(
                      label: k,
                      selected: k == filter,
                      onPressed: () => setState(() => filter = k),
                    ),
                ]),
              const SizedBox(height: 10),
              if (visible.isEmpty) const Text('当前没有匹配标签。切换到全部或修改搜索词。'),
              if (browse&&!choosing)
                _jump(
                  '我的修改历史',
                  () => pushLibraryPage<void>(c, _Tasks231(store, tab: '学习记录')),
                ),
              if (browse&&!choosing)
                for (final w in visible)
                  LibraryRow(
                    title: Text(names[key(w)] ?? key(w)),
                    subtitle: Text(
                      '${label(w, "kind", "自建或历史")} · ${w["disabled"] == true ? "已停用自动识别" : "可标注"}',
                    ),
                    trailing: Text('${number(w, "n")} 件'),
                    onTap: () => pick(key(w), 1),
                  )
              else
                Wrap(
                  spacing: 6,
                  runSpacing: 7,
                  children: [
                    for (final w in visible.take(
                      filter == '常用' && q.isEmpty ? 16 : visible.length,
                    ))
                      chip(key(w), names[key(w)] ?? key(w)),
                  ],
                ),
              if (!browse && filter == '常用' && q.isEmpty)
                _jump(
                  '全部可选 · ${words.length}',
                  () => setState(() => filter = '全部'),
                ),
              if(!browse&&!widget.verify)
                _jump(more?'收起更多':teach?'更多 · 本机学习':learning?'更多 · 仅本条':'更多',
                  ()=>setState(()=>more=!more)),
              if (!browse && !widget.verify && more && teach && base.isNotEmpty)
                _jump('把原有标注也用于学习', () => setState(() {
                  teachExisting.addAll(base.keys.where((k) => votes[k] == base[k]));
                  message = '将一并学习未修改的标注，独立验证和受限词仍隔离';
                })),
              if (!browse && !widget.verify && more)
                LibraryRow(
                  title: Text(teach ? '记住这次纠正' : '仅本条 · 不参与学习'),
                  trailing: learning ? _toggle240(store,'记住这次纠正',teach,(v)=>setState(()=>teach=v)) : null,
                  subtitle: Text(
                    learning ? '示例只在本机使用，取消选择不记为负例' : '学习已关 · 轻点明确开启',
                  ),
                  onTap: () async {
                    if (!learning) {
                      if (!await _confirmCopy(
                            c,
                            store,
                            '开启本机学习？',
                            '以后新增、补充和明确排除的标签会参与本机学习。可单次关闭，不上传媒体。',
                            '开启',
                          ) ||
                          !mounted)
                        return;
                      final r = await _ai('learn', {'value': true});
                      if (!mounted) return;
                      if (r != '已更新') {
                        setState(() => message = r);
                        return;
                      }
                      data['learn'] = true;data['learnChosen']=true;
                    }
                    setState(() => teach = !teach);
                  },
                ),
              ],
            ],
          ),
        ),
        if(choosing)Padding(padding:const EdgeInsets.all(10),child:_cta231(c,'确定选择',()=>Navigator.pop(c,votes.keys.toSet()))),
        if (message.isNotEmpty) Text(message),
        if (!browse)
          Padding(
            padding: const EdgeInsets.all(10),
            child: Row(
              children: [
                if (practice) _jump('跳过', widget.skip!),
                if (!widget.frameReady)
                  const Expanded(child: Text('显示画面后可标注，可切换画面或跳过'))
                else Expanded(
                  child: _cta231(
                    c,
                    busy
                        ? '保存中…'
                        : practice
                        ? '保存并下一件'
                        : '保存 · ${widget.ids.length} 件',
                    save,
                  ),
                ),
              ],
            ),
          ),
      ],
    );
  }

  @override
  Widget build(BuildContext c) {
    final view = FutureBuilder<RowData>(
      future: catalog,
      builder: (c, s) => s.hasError
          ? Center(
              child: _jump('词库读取失败，重试', () => setState(() { catalog = load(); })),
            )
          : s.hasData
          ? body(c, s.data!)
          : const Center(child: prism.ActivityIndicator()),
    );
    if(practice)return IgnorePointer(ignoring:busy,child:view);
    if(!browse||choosing)return Column(children:[
      _Top(choosing?'选择标签':widget.ids.length>1?'批量打标签':'纠正标签',actions:[
        _round(c,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(c))
      ]),
      Expanded(child:view),
    ]);
    return LibraryPage(
            children: [
              _Top('全部标签',back:true),
              Expanded(child: view),
            ],
          );
  }
}

class _WorkTags231 extends StatefulWidget {
  const _WorkTags231(this.store, this.id);
  final Store store;
  final int id;
  @override
  State<_WorkTags231> createState() => _WorkTagsState();
}

class _WorkTagsState extends State<_WorkTags231> {
  late Future<RowData> view = load();
  Future<RowData> load() async =>
      _map(await Store.call('aiDetail', {'id': widget.id}));
  bool more = false;
  @override
  Widget build(BuildContext c) => FutureBuilder<RowData>(
    future: view,
    builder: (c, s) {
      final row = s.data ?? {},
          tags = _strings(row['visible']),
          hits = Store.rowList(row['hits']),
          review = _map(row['review']),
          advice=Store.rowList(review['candidates'])
            .where((s)=>!tags.contains(s['tag']));
      return _panel(
        c,
        Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _heading(
              c,
              '作品标签 · ${tags.length}',
              action: Row(mainAxisSize:MainAxisSize.min,children:[
                _jump('框选教学',()async{
                  await pushLibraryPage<void>(c,RegionPage241(widget.store,widget.id));
                  if(mounted)setState(()=>view=load());
                }),
                prism.TextButton(
                onPressed: () async {
                  await _edit231(c, widget.store, [widget.id]);
                  if (mounted) setState(() { view = load(); });
                },
                child: Text(tags.isEmpty ? '＋ 添加' : '编辑'),
              )]),
            ),
            _strip231([_jump('规则与依据',()=>pushLibraryPage<void>(
              c,RulePage241(widget.store,ids:[widget.id])))]),
            if (s.hasError)
              _jump('读取失败，重试', () => setState(() { view = load(); })),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              children: [
                for (final k in tags.take(more ? tags.length : 6))
                  prism.Chip(
                    label:
                        '${hits.any((r) => r["tag"] == k && r["manual"] == 1) ? "✓ " : ""}$k',
                    onPressed: () => _results(c, widget.store, {
                      'all': [k],
                    }),
                  ),
                if (tags.length > 6)
                  _jump(more ? '收起' : '全部', () => setState(() => more = !more)),
              ],
            ),
            if(advice.isNotEmpty)
              _strip231([for(final s in advice)
                prism.Chip(label:'建议 · ${label(s,"name",label(s,"tag"))}',onPressed:()async {
                  await _edit231(c,widget.store,[widget.id],accept:label(s,'tag'));
                  if(mounted)setState(() { view=load(); });
                })]),
            _strip231([
              if(Store.rowList(row['lanes']).isEmpty)
                Text(label(_map(row['state']), 'status', '未分析'))
              else for(final lane in Store.rowList(row['lanes']))
                Padding(padding:const EdgeInsets.only(right:6),child:_caption240(c,'${lane['provider']} · ${lane['status']}')),

              _jump('依据与纠正', () async {
                await pushLibraryPage<void>(
                  c,
                  _AiDetail(widget.store, [widget.id]),
                );
                if (mounted) setState(() { view = load(); });
              }),
              _jump(
                '本机分析',
                () => pushLibraryPage<void>(
                  c,
                  _Plan231(widget.store, ids: [widget.id]),
                ),
              ),
            ]),
          ],
        ),
        padding: const EdgeInsets.fromLTRB(12, 0, 12, 4),
      );
    },
  );
}

class _Plan231 extends StatefulWidget {
  const _Plan231(this.store, {this.ids = const []});
  final Store store;
  final List<int> ids;
  @override
  State<_Plan231> createState() => _PlanState();
}

class _PlanState extends State<_Plan231> {
  bool local = true, busy = false, sending = false;
  int limit = 20, serial = 0;
  String range = '未处理', type = '全部', error = '';
  RowData quote = {};
  RowData get params => {
    'range': range,
    'local': local,
    'type': type,
    'limit': limit,
    'only': widget.ids,
  };
  @override
  void initState() {
    super.initState();
    load(initial: true);
  }

  Future<void> load({bool initial = false}) async {
    int version = ++serial;
    setState(() {
      busy = true;
      error = '';
      quote = {};
    });
    try {
      final row = _map(await Store.call('plan231', params));
      if (!mounted || version != serial) return;
      final buckets = _map(row['buckets']);
      if (initial && number(buckets, '未处理') == 0) {
        final next = [
          '上次取消',
          '旧队列',
          '待补齐',
          if (local) '本机补救',
          '已标注',
          if (local) '补本机特征',
        ].where((e) => number(buckets, e) > 0).firstOrNull;
        if (next != null) {
          range = next;
          await load();
          return;
        }
      }
      quote = row;
    } on PlatformException catch (e) {
      if (version == serial) error = e.message ?? '报价失败，请重试';
    } finally {
      if (mounted && serial == version) setState(() => busy = false);
    }
  }

  Future<void> submit() async {
    if (sending || busy) return;
    final ids = quote['ids'] as List;
    final data = {...params, 'ids': ids, 'stamp': quote['stamp']};
    setState(() => sending = true);
    try {
      if (!await _confirmCopy(
            context,
            widget.store,
            '确认开始 ${ids.length} 件？',
            '$range · $type\n${local ? "仅在手机读取可访问的画面，不产生云端费用。" : "确认你有权将压缩画面和规则直接发往所选云端。预留用于控制预算，以服务商账单为准。\n${_sum23(quote)}"}',
            '确认开始',
          ) ||
          !mounted)
        return;
      final msg = await _ai('submit231', data);
      if (!mounted) return;
      if (msg.startsWith('已加入')) {
        await pushLibraryPage<void>(
          context,
          _Tasks231(widget.store, receipt: msg),
        );
      } else {
        await _report(context, widget.store, msg);
      }
      if (mounted) await load();
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }

  @override
  Widget build(BuildContext c) {
    final buckets = _map(quote['buckets']), s = widget.store;
    final n = (quote['ids'] as List? ?? []).length, can = number(quote, 'can');
    return LibraryPage(
      children: [
        _Top(
          '分析历史作品',
          back: true,
          actions: [_jump('队列', () => pushLibraryPage<void>(c, _Tasks231(s)))],
        ),
        Expanded(
          child: IgnorePointer(
            ignoring: sending,
            child: ListView(
              padding: const EdgeInsets.all(14),
              children: [
                if (number(buckets, '上次取消') > 0)
                  _panel(
                    c,
                    LibraryRow(
                      title: Text('上次取消的作品 · ${number(buckets, "上次取消")} 件'),
                      subtitle: const Text('只继续这次确认的作品，其他任务保持原状。'),
                      onTap: () {
                        range = '上次取消';
                        load();
                      },
                    ),
                  ),
                _heading(c, '处理方式'),
                _segment(c, s, {true: '本机免费整理', false: '云端分析'}, local, (x) {
                  local = x;
                  if (!local && const {'本机补救','原件不可用','补本机特征'}.contains(range) ||
                      local && range == '本机已识别') {
                    range = '未处理';
                  }
                  load();
                }),
                _heading(
                  c,
                  '范围 · ${widget.ids.isEmpty ? "媒体库" : "选中 ${widget.ids.length} 件"}',
                ),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: [
                    for (final k in [
                      '未处理',
                      '上次取消',
                      '旧队列',
                      '待补齐',
                      '已标注',
                      if (local) '本机补救',
                      if (local && number(buckets, '原件不可用')>0) '原件不可用',
                      if (local) '补本机特征',
                      if (!local) '本机已识别',
                    ])
                      prism.Chip(
                        label: '$k ${busy ? "…" : number(buckets, k)}',
                        selected: k == range,
                        onPressed: () {
                          range = k;
                          load();
                        },
                      ),
                  ],
                ),
                if (local)
                  const Text('先在手机上识别照片、视频和实况，不调用云端。')
                else if (range == '本机已识别')
                  const Text(
                    '只选择已有本机画面标签、没有云端消费记录的作品。标题和手动标签不算画面证据。云端可能计费，不能保证返回有效标签。',
                  )
                else
                  const Text('想先检查画面？用本机免费整理后，再选「本机已识别」补充分析。'),
                if (range == '已标注') const Text('仅补充其他维度，保留人工决定，不含验证保留和私密分级。'),
                if (range == '原件不可用') const Text('重新关联原件后可在本机补做。只读设备与应用内副本，不重新提交云请求。'),
                _heading(c, '媒体类型'),
                _strip231([
                  for (final k in ['全部', '视频', '图片', '实况'])
                    prism.Chip(
                      label: k,
                      selected: type == k,
                      onPressed: () {
                        type = k;
                        load();
                      },
                    ),
                ]),
                _heading(c, '最近下载优先'),
                Wrap(
                  spacing: 6,
                  runSpacing: 5,
                  children: [
                    for (final k in {10, 20, 50, 100, 0, limit})
                      prism.Chip(
                        label: k == 0 ? '全部' : '$k 件',
                        selected: k == limit,
                        onPressed: () {
                          limit = k;
                          load();
                        },
                      ),
                    _jump('自定', () async {
                      final k = int.tryParse(
                        await askText(c, s, '分析数量', '正整数') ?? '',
                      );
                      if (mounted && k != null && k > 0) {
                        limit = k;
                        load();
                      }
                    }),
                  ],
                ),
                const SizedBox(height: 12),
                if (busy)
                  const Text('正在核对作品范围…')
                else if (error.isNotEmpty)
                  _jump(error, load)
                else
                  _panel(
                    c,
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '本次 $n 件 · 可开始 $can 件',
                          style: prism.AppTextStyle.body.of(
                            c,
                            emphasized: true,
                          ),
                        ),
                        if (n == 0)
                          const Text('当前范围没有可开始的任务。请切换范围或查看需处理的作品。')
                        else if (local)
                          const Text('本机模型 · 通用画面与穿搭 · 不上传 · 费用 0')
                        else
                          Text(_sum23(quote)),
                        if (quote['ready'] != true)
                          Text(local ? '模型未就绪，请检查安装包' : '请先设置密钥并开启云端服务'),
                        if (quote['paused'] == true)
                          const Text('当前已暂停，加入后可在任务中心继续'),
                        if (can > 0 && can < n)
                          _jump('改为 $can 件并重新报价', () {
                            limit = can;
                            load();
                          }),
                      ],
                    ),
                    padding: const EdgeInsets.all(14),
                  ),
                if (buckets.isNotEmpty)
                  _heading(c, '范围明细 · ${buckets.values.fold<int>(0, (n, k) => n + (k as int))} 件', action: _jump('刷新', load)),
                for (final e in buckets.entries)
                  LibraryRow(
                    title: Text(e.key),
                    trailing: Text('${e.value} 件'),
                    onTap: () async {
                      final ids = (_map(quote['members'])[e.key] as List).cast<int>();
                      await pushLibraryPage<void>(c, WorkPage(
                        store: s, title: e.key, nested: true, orderIds: ids,
                      ));
                      if (mounted) await load();
                    },
                  ),
              ],
            ),
          ),
        ),
        if (!busy && n > 0 && can >= n && quote['ready'] == true)
          Padding(
            padding: const EdgeInsets.all(12),
            child: _cta231(c, sending ? '正在确认…' : '确认并开始分析 $n 件', submit),
          ),
      ],
    );
  }
}


class _Tasks231 extends StatefulWidget {
  const _Tasks231(this.store,{this.receipt='',this.tab='进行中',this.docked=false});
  final Store store;
  final String receipt,tab;
  final bool docked;
  @override State<_Tasks231> createState()=>_TasksState();
}
class _TasksState extends State<_Tasks231> with _VisibleRefresh<_Tasks231>{
  @override Store get store=>widget.store;
  @override Set<String> get tables=>const {'ai_state','ai_hit','policy','availability','learning','download_tasks'};
  late String tab=widget.tab;
  int serial=0;
  bool busy=false,changing=false;
  String problem='';
  RowData data={};
  List<RowData> rows=[];
  bool get history=>tab=='学习记录';
  @override void initState(){super.initState();load();}
  @override void refresh(){load();}
  Future<void> load({bool more=false})async{
    final token=++serial;
    setState((){busy=true;problem='';});
    try{
      final v=_map(await Store.call(history?'summary240':'tasks231',{'tab':tab,'offset':more?rows.length:0}));
      if(!mounted||token!=serial)return;
      data=v;
      rows=[if(more)...rows,...Store.rowList(v['items'])];
    }on PlatformException catch(e){
      if(token==serial)problem=e.message??'读取失败';
    }finally{
      if(mounted&&token==serial)setState(()=>busy=false);
    }
  }
  Future<void> change(String action,[RowData payload=const {}])async{
    if(changing)return;
    changing=true;
    final message=await _ai(action,payload);
    changing=false;
    if(!mounted)return;
    await load();
    if(mounted&&message!='已更新')await _report(context,store,message);
  }
  Future<void> cancel({int? id,bool local=true})async{
    if(await _confirmCopy(context,store,'取消${id==null?"队列":"此项"}的${local?"本机":data["provider"]}任务？',
       '已完成的标签、原件和其他分析方式不变。正在传输的请求可能已计费。','取消剩余')&&mounted){
      await change(local?'deviceCancel':'cancel',{if(!local)'provider':data['provider'],if(id!=null)'ids':[id]});
    }
  }
  void switchTab(String next){
    if(next==tab)return;
    tab=next;
    rows=[];
    load();
  }
  void detail(RowData row){
    final work=number(row,'work');
    final states=Store.rowList(row['lanes']);
    _sheet<void>(context,store,(c)=>ListView(
      padding:const EdgeInsets.fromLTRB(15,0,15,24),
      children:[
        _Top('处理详情',actions:[_round(c,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(c))]),
        LibraryRow(leading:_cover240(work),title:_one(label(row,'text','作品')),
          subtitle:Text(number(row,'tagged')==1?'已保留有效标签':'打开作品查看可用内容'),
          trailing:const GlyphIcon(Glyphs.chevronForward),onTap:(){Navigator.pop(c);openLocalWork(context,store,{'id':work,'title':row['text']});}),
        for(final lane in states)...[
          _heading(c,'${lane['provider']} · ${lane['status']}'),
          _panel(c,Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
            LibraryRow(title:Text([label(lane,'origin'),label(lane,'stage'),'${number(lane,"frames")} 帧'].where((s)=>s.isNotEmpty).join(" · ")),
              subtitle:Text([label(lane,'reason'),label(lane,'hint'),label(lane,'summary')].where((s)=>s.isNotEmpty).toSet().join('\n'))),
            Padding(padding:const EdgeInsets.symmetric(horizontal:14),child:_caption240(c,[label(lane,'target'),
              if(number(lane,'changed')>0)'更新于 ${_dateTime240(number(lane,'changed'))}'].join(' · '))),
            Wrap(children:[
              if(number(lane,'priority')<2&&(lane['provider']=='本机'||lane['provider']==data['provider']))
                _jump('取消这一路',(){Navigator.pop(c);cancel(id:work,local:lane['provider']=='本机');}),
              if(number(lane,'retryLocal')==1)
                _jump('本机重试此项',(){Navigator.pop(c);change('retryLocal',{'ids':[work]});}),
              if(number(lane,'priority')>=2)
                _jump('复核与补齐',(){Navigator.pop(c);_inspect(context,store,[work]);}),
              _jump('回答与判定',(){Navigator.pop(c);pushLibraryPage<void>(context,_Replies231(store,work));}),
            ]),
          ])),
        ],
        _jump('导出本条诊断',()=>_exportReport(c,store,{'mode':'work','id':work})),
      ]));
  }
  Widget entry(BuildContext c,RowData row){
    final status=number(row,'priority')==0?label(row,'stage',label(row,'status')):label(row,'status');
    final lanes=Store.rowList(row['lanes']);
    final reason=label(row,'reason',label(row,'hint'));
    return _panel(c,LibraryRow(
      leading:_cover240(number(row,'work')),title:_one(label(row,'text','作品')),
      subtitle:Text([if(lanes.length<2)label(row,'provider')else '双路',status,if(reason.isNotEmpty)reason,
        if(number(row,'tagged')>0)'标签已保留'].join(' · '),maxLines:2,overflow:TextOverflow.ellipsis),
      trailing:const GlyphIcon(Glyphs.chevronForward,size:17),onTap:()=>detail(row)));
  }
  Widget progress(BuildContext c,RowData info,List<RowData> batches){
    final running=number(info,'running'),waiting=number(info,'waiting');
    final first=batches.firstOrNull;
    final paused=data['pause']==true,cloud=data['cloudPause']==true;
    final admitting=number(info,'admitting');
    final empty=running+waiting+admitting==0;
    return _banner(c,store,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      _title240(c,empty?'当前没有排队任务':'正在处理 $running 件 · 等待 $waiting 件'),
      if(admitting>0)_caption240(c,'已保存 $admitting 件，等待分配分析任务'),
      if(first!=null)_batchSummary(c,first),
      if(!empty&&rows.isNotEmpty&&tab=='进行中')entry(c,rows.first),
      if(empty)...[
        if(first==null)const SizedBox(height:12),
        _cta231(c,'选择历史作品',()=>pushLibraryPage<void>(c,_Plan231(store))),
      ]else ...[
        const SizedBox(height:9),
        _pair240(c,paused?'继续本机':'暂停本机',()=>change('devicePause',{'value':!paused}),'取消本机剩余',()=>cancel()),
        if(data['hasCloud']==true)_strip231([
          _jump('${cloud?"继续":"暂停"} ${data["provider"]}',()=>change('config',{'provider':data['provider'],'key':'paused','value':!cloud})),
          _jump('取消本服务剩余',()=>cancel(local:false)),
        ]),
      ],
    ]));
  }
  Widget _batchSummary(BuildContext c,RowData r){
    final n=number(r,'n'),done=number(r,'done'),lost=number(r,'unknown'),cancelled=number(r,'cancelled'),partial=number(r,'partial');
    return _touch(Padding(padding:const EdgeInsets.symmetric(vertical:9),child:Column(
      crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      if(n>0)ClipRRect(borderRadius:BorderRadius.circular(5),child:ColoredBox(
        color:_ink(c).primary.withValues(alpha:.11),child:Align(alignment:Alignment.centerLeft,
        child:FractionallySizedBox(widthFactor:(done/n).clamp(0,1).toDouble(),child:SizedBox(height:5,child:ColoredBox(color:_ink(c).primary)))))),
      const SizedBox(height:5),
      _caption240(c,[
        '${r["provider"]} · 历史完成 $done / $n',if(partial>0)'部分 $partial',if(cancelled>0)'取消 $cancelled',if(lost>0)'无法还原 $lost',
        if(number(r,'requote')>0)'待重新报价 ${number(r,"requote")} 件',
        if(r['provider']!='本机')'已结算 ${r["provider"]=="DeepSeek"?"¥":"USD "}${_price(r["spent"])}'
      ].join(' · '),lines:3)
    ])),()=>_exportReport(c,store,{'mode':'batch','batch':r['scope']},verify:true));
  }
  @override Widget build(BuildContext c){
    final info=_map(data['overview']);
    final batches=Store.rowList(data['batches']);
    final counts={for(final r in Store.rowList(data['counts']))label(r,'tab'):number(r,'n')};
    final receipt=widget.docked?store.lastReceipt:widget.receipt;
    final skip=!history&&tab=='进行中'&&rows.isNotEmpty&&number(info,'running')+number(info,'waiting')>0?1:0;
    return LibraryPage(children:[
      _Top(history?'学习记录':'分析任务',back:!widget.docked,actions:[
        _round(c,'刷新',const GlyphIcon(AppGlyphs.elapsed),load),
        if(widget.docked)_preferences(c,store)
      ]),
      Expanded(child:ListView(padding:EdgeInsets.fromLTRB(13,2,13,widget.docked?prism.NavigationDock.insetOf(c)+22:20),children:[
        if(problem.isNotEmpty)LibraryRow(title:Text(problem),trailing:_jump('重试',load)),
        if(!history&&info.isNotEmpty)progress(c,info,batches),
        if(receipt.isNotEmpty&&!history)LibraryRow(title:Text(receipt,style:prism.AppTextStyle.footnote.of(c))),
        if(!history)...[
          _repairRow250(c,store),
          const SizedBox(height:9),
          _strip231([
            for(final name in ['进行中','正在处理','等待','需处理','已结束'])
              if(name==tab||name=='进行中'||name=='已结束'||(counts[name]??0)>0)
              prism.Chip(label:'${name=="进行中"?"接下来":name}${counts[name]==null?"":" ${counts[name]}"}',selected:tab==name,onPressed:()=>switchTab(name)),
          ]),
          _strip231([
            _jump('历史分析',()=>pushLibraryPage<void>(c,_Plan231(store))),
            if(tab=='需处理')_jump('重试本机失败项',()=>change('retryLocal')),
            if(tab=='等待')_jump('恢复调度',()=>change('reconcile240')),
            _jump('学习并补标',()=>openStudy250(c,store)),
            _jump('试运行记录',()=>pushLibraryPage<void>(c,TrialPage241(store))),
            _jump('离线性能',()=>perf250(c,store)),
            _jump('导出诊断',()=>_exports240(c,store)),
            _jump('学习记录',()=>pushLibraryPage<void>(c,_Tasks231(store,tab:'学习记录'))),
          ]),
        ],
        if(history)studyLink(c,store),
        if(rows.length<=skip&&!busy&&problem.isEmpty&&(history||tab!='进行中'||skip>0))
          _caption240(c,history?'还没有纠正。打开作品，点击编辑即可开始。':tab=='进行中'?'没有更多等待的任务。':'没有${tab}的任务'),
        for(final row in rows.skip(skip))
          if(history)_editRow240(c,store,row,change) else entry(c,row),
        if(rows.isEmpty&&busy)const Text('正在读取…')
        else if(rows.isNotEmpty&&rows.length%40==0)
          _jump('加载更多',()=>load(more:true)),
        if(!history&&batches.length>1)...[
          _heading(c,'其他批次'),
          for(final r in batches.skip(1))_batchSummary(c,r),
        ]
      ])),
    ]);
  }
}

String _dateTime240(int ms){
  final stamp=DateTime.fromMillisecondsSinceEpoch(ms);
  return '${date(ms)} ${stamp.toString().substring(11,19)}';
}
Future<void> _exportReport(BuildContext c,Store s,RowData options,{bool verify=false})async{
  if(verify&&(!await _confirmCopy(c,s,'导出本批诊断？','导出任务进度、脱敏原因和账目，不含原件。','导出')||!c.mounted))return;
  try{
    final ok=await Store.call('export231',options);
    if(c.mounted&&ok==true)await _report(c,s,'诊断已保存。未附带图片和密钥。');
  }on PlatformException catch(e){if(c.mounted)await _report(c,s,e.message??'未能保存');}
}
Future<void> _exports240(BuildContext c,Store s)async{
  final choice=await _sheet<String>(c,s,(sheet)=>ListView(padding:const EdgeInsets.all(18),children:[
    _Top('离线诊断',actions:[_round(sheet,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(sheet))]),
    const Text('选择导出范围。默认仅包含脱敏阶段、耗时、用量和过滤原因，保存在你指定的位置。'),
    for(final e in {'waiting':'本机等待与调度','pair':'双路识别','recent':'最近的处理记录'}.entries)
      LibraryRow(title:Text(e.value),trailing:const GlyphIcon(Glyphs.chevronForward),onTap:()=>Navigator.pop(sheet,e.key))
  ]));
  if(c.mounted&&choice!=null)await _exportReport(c,s,{'mode':choice});
}

class _TaskSummary231 extends StatefulWidget {
  const _TaskSummary231(this.store);
  final Store store;
  @override
  State<_TaskSummary231> createState() => _SummaryState();
}

class _SummaryState extends State<_TaskSummary231> {
  late Future<Object?> future = Store.call('brief231');
  Timer? timer;
  void update() {
    if (timer != null || !widget.store.changes.value.contains('ai_state'))
      return;
    timer = Timer(const Duration(milliseconds: 650), () {
      timer = null;
      if (mounted) setState(() { future = Store.call('brief231'); });
    });
  }

  @override
  void initState() {
    super.initState();
    widget.store.changes.addListener(update);
  }

  @override
  void dispose() {
    timer?.cancel();
    widget.store.changes.removeListener(update);
    super.dispose();
  }

  @override
  Widget build(BuildContext c) => FutureBuilder(
    future: future,
    builder: (c, s) {
      final n = s.data is int ? s.data as int : 0;
      return _strip231([
        _jump(
          n > 0 ? 'AI 整理 · $n 件在队' : 'AI 任务',
          () => pushLibraryPage<void>(c, _Tasks231(widget.store)),
        ),
        _jump('教 AI', () => pushLibraryPage<void>(c, _Learning(widget.store))),
      ]);
    },
  );
}

class _Live231 extends StatefulWidget {
  const _Live231(
    this.store,
    this.tags,
    this.scope,
    this.open,
    this.edit, {
    super.key,
  });
  final Store store;
  final List<RowData> tags;
  final RowData scope;
  final ValueChanged<RowData> open, edit;
  @override
  State<_Live231> createState() => _LiveState();
}

class _LiveState extends State<_Live231> {
  final selected = <String>{};
  bool any = false, album = false;
  RowData get rule => {
    if (selected.isNotEmpty) (any ? 'any' : 'all'): selected.toList(),
  };
  late Future<Object?> future = preview();
  Future<Object?> preview() =>
      Store.call('groupPreview', {...widget.scope, 'rule': rule});
  void update() {
    setState(() { future = preview(); });
  }

  @override
  void didUpdateWidget(_Live231 old) {
    super.didUpdateWidget(old);
    if (old.scope != widget.scope || !listEquals(old.tags, widget.tags))
      future = preview();
  }

  @override
  Widget build(BuildContext c) {
    final terms = {
      ...selected,
      for (final t in widget.tags.take(8)) label(t, 'tag'),
    };
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _heading(
          c,
          '按标签找作品',
          action: _jump(
            '全部标签',
            () => pushLibraryPage<void>(c, _Labels231(widget.store, const [])),
          ),
        ),
        Wrap(
          spacing: 6,
          runSpacing: 5,
          children: [
            for (final k in terms)
              prism.Chip(
                label: k,
                selected: selected.contains(k),
                onPressed: () {
                  if (!selected.remove(k)) selected.add(k);
                  update();
                },
              ),
          ],
        ),
        _strip231([
          prism.Chip(
            label: any ? '任一包含' : '同时包含',
            selected: true,
            onPressed: () {
              any = !any;
              update();
            },
          ),
          _jump(album ? '紧凑' : '封面相册', () => setState(() => album = !album)),
          if (selected.isNotEmpty) ...[
            _jump('保存组合', () => widget.edit(rule)),
            _jump('清空', () {
              selected.clear();
              update();
            }),
          ],
          _jump('任务', () => pushLibraryPage<void>(c, _Tasks231(widget.store))),
        ]),
        if (album)
          LayoutBuilder(
            builder: (c, b) => Wrap(
              spacing: 8,
              runSpacing: 10,
              children: [
                for (final r in widget.tags.take(16))
                  SizedBox(
                    width: (b.maxWidth - 8) / 2,
                    child: GestureDetector(
                      onLongPress: () async {
                        final tag = label(r, 'tag');
                        final result = _map(
                          await Store.call('groupPreview', {
                            'rule': {
                              'all': [tag],
                            },
                          }),
                        );
                        if (!c.mounted) return;
                        final id = await modal<int>(
                          c,
                          store: widget.store,
                          title: '为「$tag」选择封面',
                          content: Wrap(
                            children: [
                              for (final w in Store.rowList(result['samples']))
                                GestureDetector(
                                  onTap: () =>
                                      Navigator.pop(c, number(w, 'id')),
                                  child: _portrait(number(w, 'id')),
                                ),
                            ],
                          ),
                          actions: [
                            dialogAction(c, '取消'),
                            dialogAction(c, '恢复自动', 0),
                          ],
                        );
                        if (id == null) return;
                        final message = await _ai('cover231', {
                          'key': tag,
                          'ids': id == 0 ? <int>[] : [id],
                        });
                        if (mounted) {
                          if(message!='已更新封面'){
                            await _report(context,widget.store,message);
                            return;
                          }
                          widget.store.changes.value={'groups'};
                        }
                      },
                      child: _touch(
                        Column(
                          children: [
                            AspectRatio(
                              aspectRatio: 1.35,
                              child: LibraryClip(
                                child: Art.tag(r),
                              ),
                            ),
                            _one('${r["tag"]} · ${r["count"]}'),
                          ],
                        ),
                        () => widget.open({
                          'all': [r['tag']],
                        }),
                      ),
                    ),
                  ),
              ],
            ),
          ),
        FutureBuilder(
          future: future,
          builder: (c, s) {
            if (s.connectionState != ConnectionState.done)
              return const SizedBox(
                height: 44,
                child: Center(child: Text('正在匹配…')),
              );
            if (s.hasError) return _jump('匹配失败，重试', update);
            final result = _map(s.data),
                samples = Store.rowList(result['samples']);
            return Column(
              children: [
                if (samples.isNotEmpty)
                  Row(
                    children: [
                      for (final w in samples)
                        Expanded(
                          child: Padding(
                            padding: const EdgeInsets.all(2),
                            child: AspectRatio(
                              aspectRatio: .95,
                              child: LibraryClip(
                                child: _touch(
                                  Art(number(w, 'id'), key: ValueKey(w['id'])),
                                  () => openLocalWork(c, widget.store, w),
                                ),
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                if (samples.isEmpty && selected.isNotEmpty)
                  const Text('没有共同命中。可改为任一包含，或移除最后一个词。'),
                _jump(
                  '查看 ${number(result, "count")} 件匹配作品',
                  () => widget.open(rule),
                ),
              ],
            );
          },
        ),
      ],
    );
  }
}

Widget _tool231(String label, VoidCallback press) => Expanded(
  child: _touch(
    ConstrainedBox(
      constraints: const BoxConstraints(minHeight: 48),
      child: Center(child: Text(label, textAlign: TextAlign.center)),
    ),
    press,
  ),
);
Widget _tools231(List<Widget> children) => Row(children: children);

class _Replies231 extends StatefulWidget {
  const _Replies231(this.store, this.id);
  final Store store;
  final int id;
  @override
  State<_Replies231> createState() => _Replies231State();
}

class _Replies231State extends State<_Replies231> {
  Store get store=>widget.store;
  final history=<RowData>[];
  bool busy=false, more=true;
  String error='';
  @override void initState(){super.initState();load();}
  Future<void> load({bool reset=false}) async {
    if(busy)return;
    setState((){busy=true;error='';if(reset)history.clear();});
    try{
      final list=Store.rowList(await Store.call('replies231',{'id':widget.id,'offset':history.length}));
      if(!mounted)return;
      history.addAll(list);
      more=list.length==12;
    } on PlatformException catch(e){error=e.message??'读取失败';}
    finally{if(mounted)setState(()=>busy=false);}
  }
  Future<void> action(String key,[RowData row=const {}])async {
    final args={'id':widget.id,'request':label(row,'request')};
    if(key=='why240'){
      final word=await askText(context,store,'查一个词的判定','标签或别名');
      if(word==null||word.trim().isEmpty||!mounted)return;
      args['tag']=word.trim();
    }
    if(key=='parseReply'&&
        (!await _confirmCopy(context,store,'用原回答重新校验？','只在本机重读这次回答，符合当前规则的标签可补入同一版作品，保留人工纠正。','本机校验')||!mounted))return;
    try{
      final result=await Store.call(key,args);
      if(!mounted)return;
      if(key=='finalText240'){
        final info=_map(result);
        if(label(info,'content').isEmpty){await _report(context,store,label(info,'storage','原文不可用，请刷新记录'));return;}
        await pushLibraryPage<void>(context,_ReadAnswer240(info));
        return;
      }
      if(key=='safeReply'){
        if(result is! String||result.isEmpty){await _report(context,store,'无法生成可导出的普通摘要');return;}
        final confirmed=await modal<bool>(context,store:store,title:'附上这段脱敏内容？',
          content:SingleChildScrollView(child:Text(result)),actions:[
            dialogAction(context,'取消'),dialogAction(context,'确认并导出',true)]);
        if(confirmed==true&&mounted)await _exportReport(context,store,{'mode':'work',...args,'confirmed':result});
        return;
      }
      await _report(context,store,result.toString());
      if(mounted&&key=='parseReply')await load(reset:true);
    }on PlatformException catch(e){if(mounted)await _report(context,store,e.message??'无法读取这次记录');}
  }
  Future<void> clear()async{
    if(!await _confirmCopy(context,store,'清除此作品的回答原文？','不可恢复。保留计费记录、标签和原始作品。','清除')||!mounted)return;
    final msg=await _ai('rawMode',{'value':'delete','ids':[widget.id]});
    if(!mounted)return;
    await load(reset:true);
    if(mounted)await _report(context,store,msg);
  }
  Widget entry(BuildContext c,RowData r){
    final locked=r['locked']==true,hasText=!locked&&number(r,'bytes')>0;
    final current=hasText&&r['old']!=true&&r['protected']!=true&&r['truncated']!=true;
    final unit=r['provider']=='DeepSeek'?'¥':'USD ';
    return _panel(c,Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
      _title240(c,'${label(r,'provider')} · ${label(r,'outcome')}'),
      _caption240(c,'${_dateTime240(number(r,'stamp'))} · ${label(r,'model')}'),
      const SizedBox(height:6),
      Text('${number(r,'frames')} 帧 · ${number(r,'scope')} 个词 · ${label(r,'rules')}'),
      Text('${number(r,'input')+number(r,'output')} Token · ${r['pending']==1?'待核账':'估算 $unit${_price(r['amount'])}'}'),
      if(number(r,'localFrames')>0)
        Text('本机 ${number(r,'localFrames')} 帧 · 与云端重叠 ${number(r,'overlap')} ms'),
      if(r['old']==true)const Text('旧媒体版本 · 仅供回看'),
      if(locked)const Text('复核范围已关闭')
      else ...[
        _caption240(c,'${label(r,'storage')}${r['truncated']==true?' · 原文已截断':''}'),
        if(label(r,'why').isNotEmpty)_jump('展开逐词证据与过滤原因',()=>_report(c,store,label(r,'why'))),
        Wrap(children:[
          _jump('查词',()=>action('why240',r)),
          if(hasText)_jump('查看原文',()=>action('finalText240',r)),
          if(current&&r['pending']!=1)_jump('本机重读',()=>action('parseReply',r)),
          if(current)_jump('预览脱敏导出',()=>action('safeReply',r)),
        ])
      ]
    ]));
  }
  @override Widget build(BuildContext c)=>_sheetPage('原回答和判定', [
    _jump('查询本机判定依据',()=>action('why240')),
    const Text('默认不保留云端原文。仅已授权留存的最终回答可回看。手动纠正优先。'),
    if(history.isEmpty&&!busy&&error.isEmpty)const Text('没有云端批次。离线识别可按词查看依据。'),
    for(final r in history)...[const SizedBox(height:10),entry(c,r)],
    if(error.isNotEmpty)Text(error),
    if(busy)const Text('正在读取批次…') else if(more||error.isNotEmpty)_jump(error.isEmpty?'更早记录':'重试',load),
    if(history.any((e)=>number(e,'bytes')>0))_jump('清除此作品的回答原文',clear),
  ]);
}

class _ReadAnswer240 extends StatefulWidget {
  const _ReadAnswer240(this.row);
  final RowData row;
  @override State<_ReadAnswer240> createState()=>_ReadAnswerState();
}
class _ReadAnswerState extends State<_ReadAnswer240>{
  bool pretty=false;
  late final AppLifecycleListener life;
  @override void initState(){
    super.initState();
    life=AppLifecycleListener(onPause:(){
      if(mounted&&ModalRoute.of(context)?.isCurrent==true)Navigator.pop(context);
    });
  }
  @override void dispose(){life.dispose();super.dispose();}
  @override Widget build(BuildContext c){
    final r=widget.row;
    return LibraryPage(children:[
      _Top(pretty?'格式化视图':'最终回答原文',back:true,actions:[
        if(label(r,'pretty').isNotEmpty)_jump(pretty?'原文':'格式化',()=>setState(()=>pretty=!pretty))
      ]),
      if(r['truncated']==true)const Text('原文超出保留上限，以下为已保留部分'),
      if(r['formatError']!=null)Text(label(r,'formatError')),
      Expanded(child:SingleChildScrollView(padding:const EdgeInsets.all(16),
        child:Text(r[pretty?'pretty':'content'] as String,style:prism.AppTextStyle.footnote.of(c))))
    ]);
  }
}
