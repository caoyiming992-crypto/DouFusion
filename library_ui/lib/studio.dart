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

Future<void> _edit231(BuildContext c, Store store, List<int> ids) async {
  final msg = await pushLibraryPage<String>(
    c,
    _Labels231(store, ids),
    picker: true,
  );
  if (msg != null && c.mounted) await _report(c, store, msg);
}

class _Labels231 extends StatefulWidget {
  const _Labels231(
    this.store,
    this.ids, {
    super.key,
    this.practice,
    this.next,
    this.skip,
    this.verify = false,
  });
  final Store store;
  final List<int> ids;
  final Widget? practice;
  final VoidCallback? next, skip;
  final bool verify;
  @override
  State<_Labels231> createState() => _LabelState231();
}

class _LabelState231 extends State<_Labels231> {
  Store get store => widget.store;
  bool get browse => widget.ids.isEmpty;
  bool get practice => widget.next != null;
  String filter = '常用', query = '', message = '';
  bool busy = false, negative = false, teach = false;
  final votes = <String, int>{},
      base = <String, int>{},
      names = <String, String>{};
  final search = TextEditingController();
  late Future<RowData> catalog = load();
  Future<RowData> load() async {
    final data = _map(
      await Store.call('catalog231', {
        'id': widget.ids.length == 1 ? widget.ids.first : 0,
      }),
    );
    for (final row in Store.rowList(data['current'])) {
      final vote = number(row, 'manual');
      if (vote != 0) votes[label(row, 'tag')] = vote;
    }
    base.addAll(votes);
    for (final row in Store.rowList(data['words'])) {
      names[label(row, 'tag')] = label(row, 'name');
    }
    teach = practice && data['learn'] == true;
    return data;
  }

  @override
  void dispose() {
    search.dispose();
    super.dispose();
  }

  void pick(String k, int vote) {
    if (browse) {
      _results(context, store, {
        'all': [k],
      });
      return;
    }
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
        if (base[k] != votes[k] || practice && teach && votes.containsKey(k))
          k: votes[k] ?? 0,
    };
    if (edits.isEmpty) {
      setState(() => message = '请先选择标签，未选择不会作为反例');
      return;
    }
    setState(() => busy = true);
    final result = await _ai('edit231', {
      'changes': edits,
      'ids': widget.ids,
      'teach': teach,
      'verify': widget.verify,
      'advance': practice,
    });
    if (!mounted) return;
    setState(() {
      busy = false;
      message = result;
    });
    if (result.startsWith('已保存')) {
      if (practice) {
        widget.next!();
      } else {
        Navigator.of(context).pop(result);
      }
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
              if (!compact && widget.practice != null) widget.practice!,
              if (!browse) ...[
                _heading(
                  c,
                  '已选标签 · ${votes.length}',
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
              if (browse)
                _jump(
                  '我的修改历史',
                  () => pushLibraryPage<void>(c, _Tasks231(store, tab: '学习记录')),
                ),
              if (browse)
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
              if (!browse && !widget.verify)
                LibraryRow(
                  title: Text(teach ? '作为学习示例' : '只修改本次作品'),
                  subtitle: Text(
                    learning ? '示例只在本机使用，取消选择不记为负例' : '学习已关 · 轻点明确开启',
                  ),
                  onTap: () async {
                    if (!learning) {
                      if (!await _confirmCopy(
                            c,
                            store,
                            '开启本机学习？',
                            '仅记录你主动选择用于学习的标注，不上传媒体。',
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
                      data['learn'] = true;
                    }
                    setState(() => teach = !teach);
                  },
                ),
            ],
          ),
        ),
        if (message.isNotEmpty) Text(message),
        if (!browse)
          Padding(
            padding: const EdgeInsets.all(10),
            child: Row(
              children: [
                if (practice) _jump('跳过', widget.skip!),
                Expanded(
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
              child: _jump('词库读取失败，重试', () => setState(() => catalog = load())),
            )
          : s.hasData
          ? body(c, s.data!)
          : const Center(child: prism.ActivityIndicator()),
    );
    return practice
        ? view
        : LibraryPage(
            children: [
              _Top(
                browse
                    ? '全部标签'
                    : widget.ids.length > 1
                    ? '批量打标签'
                    : '编辑标签',
                back: true,
              ),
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
          hits = Store.rowList(row['hits']);
      return _panel(
        c,
        Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _heading(
              c,
              '作品标签 · ${tags.length}',
              action: prism.TextButton(
                onPressed: () async {
                  await _edit231(c, widget.store, [widget.id]);
                  if (mounted) setState(() => view = load());
                },
                child: Text(tags.isEmpty ? '＋ 添加' : '编辑'),
              ),
            ),
            if (s.hasError)
              _jump('读取失败，重试', () => setState(() => view = load())),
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
            _strip231([
              Text(label(_map(row['state']), 'status', '未分析')),
              _jump('依据与纠正', () async {
                await pushLibraryPage<void>(
                  c,
                  _AiDetail(widget.store, [widget.id]),
                );
                if (mounted) setState(() => view = load());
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
                  if (!local && (range == '本机补救' || range == '补本机特征') ||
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
                          const Text('SigLIP 2 · 不上传 · 无需密钥 · 费用 0')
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
                  _heading(c, '范围明细', action: _jump('刷新', load)),
                for (final e in buckets.entries)
                  LibraryRow(
                    title: Text(e.key),
                    trailing: Text('${e.value} 件'),
                    onTap: () => pushLibraryPage<void>(
                      c,
                      _Tasks231(
                        s,
                        tab: e.key == '完成'
                            ? '已结束'
                            : e.key == '进行中'
                            ? '进行中'
                            : '需处理',
                      ),
                    ),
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
  const _Tasks231(this.store, {this.receipt = '', this.tab = '进行中'});
  final Store store;
  final String receipt, tab;
  @override
  State<_Tasks231> createState() => _TasksState();
}

class _TasksState extends State<_Tasks231> {
  Store get store => widget.store;
  late String tab = widget.tab;
  int serial = 0;
  bool busy = false;
  String problem = '';
  Timer? debounce;
  RowData data = {};
  List<RowData> rows = [];
  bool get history => tab == '学习记录';
  @override
  void initState() {
    super.initState();
    store.changes.addListener(changed);
    load();
  }

  void changed() {
    if (debounce != null ||
        !store.changes.value.any(
          (e) => ['ai_state', 'ai_usage', 'ai_hit'].contains(e),
        ))
      return;
    debounce = Timer(const Duration(milliseconds: 450), () {
      debounce = null;
      if (mounted && ModalRoute.of(context)?.isCurrent == true) load();
    });
  }

  @override
  void dispose() {
    debounce?.cancel();
    store.changes.removeListener(changed);
    super.dispose();
  }

  Future<void> load({bool more = false}) async {
    final token = ++serial;
    setState(() {
      busy = true;
      problem = '';
    });
    try {
      final v = await Store.call(history ? 'events231' : 'tasks231', {
        'tab': tab,
        'offset': more ? rows.length : 0,
      });
      if (!mounted || token != serial) return;
      if (!history) data = _map(v);
      rows = [if (more) ...rows, ...Store.rowList(history ? v : data['items'])];
    } on PlatformException catch (e) {
      if (token == serial) problem = e.message ?? '读取失败';
    } finally {
      if (mounted && token == serial) setState(() => busy = false);
    }
  }

  Future<void> change(String action, [RowData payload = const {}]) async {
    if (busy) return;
    final result = await _ai(action, payload);
    if (mounted) {
      await load();
      if (mounted && result != '已更新') await _report(context, store, result);
    }
  }

  @override
  Widget build(BuildContext c) {
    final counts = {
      for (final r in Store.rowList(data['counts']))
        label(r, 'tab'): number(r, 'n'),
    };
    return _sheetPage('AI 任务中心', [
      _strip231([
        for (final name in ['进行中', '已结束', '需处理', '学习记录'])
          prism.Chip(
            label: '$name${counts[name] == null ? "" : " ${counts[name]}"}',
            selected: name == tab,
            onPressed: () {
              tab = name;
              rows = [];
              load();
            },
          ),
      ]),
      if (widget.receipt != '') Text(widget.receipt),
      _strip231([
        _jump('刷新', load),
        _jump('导出诊断', () async {
          final sent = await Store.call('export231');
          if (c.mounted && sent == true)
            await _report(c, store, '已导出最近批次的耗时、用量及过滤统计，不含画面、词名、原回答和作品标识。');
        }),
        _jump('历史分析', () => pushLibraryPage<void>(c, _Plan231(store))),
        _jump('我的审美', () => pushLibraryPage<void>(c, _Learning(store))),
      ]),
      if (tab == '进行中') ...[
        if (rows.isNotEmpty) Text(label(data, 'wait')),
        _strip231([
          _jump(
            data['pause'] == true ? '继续本机' : '暂停本机',
            () => change('devicePause', {'value': data['pause'] != true}),
          ),
          _jump(
            data['cloudPause'] == true ? '继续本服务' : '暂停本服务',
            () => change('config', {
              'key': 'paused',
              'value': data['cloudPause'] != true,
            }),
          ),
          _jump('取消本机', () async {
            if (await _confirmCopy(
                  c,
                  store,
                  '取消本机队列？',
                  '保留已完成标签和所有原件。',
                  '取消任务',
                ) &&
                mounted)
              await change('deviceCancel');
          }),
        ]),
      ],
      if (!history)
        for (final r in Store.rowList(data['batches']).take(3))
          _panel(
            c,
            LibraryRow(
              title: Text('${r["provider"]} · 历史作品 ${r["done"]} / ${r["n"]}'),
              subtitle: Text(
                '已取消 ${r["cancelled"]} 件 · ${r["provider"] == "本机" ? "免费" : "已结算 ${r["provider"] == "DeepSeek" ? "¥" : r"$"}${_price(r["spent"])}"}',
              ),
            ),
          ),
      if (problem.isNotEmpty)
        Text(problem)
      else if (!busy && rows.isEmpty)
        Text(history ? '还没有标注。打开作品，点击编辑即可开始。' : '当前没有$tab的任务'),
      for (final r in rows)
        _panel(
          c,
          LibraryRow(
            leading: SizedBox.square(
              dimension: 54,
              child: LibraryClip(child: Art(number(r, 'work'))),
            ),
            title: Text(
              history
                  ? '${r["tag"]} · ${r["prev"]} → ${r["vote"]}'
                  : label(r, 'text', '作品'),
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
            ),
            subtitle: Text(
              history
                  ? '${label(r, "authorNickname")} · ${r['verify'] == 1
                        ? "验证保留"
                        : r["learn"] != 1
                        ? "仅标注"
                        : r["partial"] == null
                        ? "等待提取"
                        : r["partial"] == 1
                        ? "仅部分证据"
                        : "学习示例"}'
                  : '${r["provider"]} · ${r["status"]}\n${label(r, "hint", label(r, "summary"))}',
              maxLines: 4,
              overflow: TextOverflow.ellipsis,
            ),
            trailing: history && r['batch'] != null
                ? _jump('撤销', () async {
                    if (await _confirmCopy(
                          c,
                          store,
                          '撤销这批标注？',
                          '恢复同一次保存的作品和标签，不覆盖后续修改。',
                          '撤销',
                        ) &&
                        mounted)
                      await change('undo231', {'key': '${r["batch"]}'});
                  })
                : null,
            onTap: () => openLocalWork(c, store, {'id': r['work']}),
          ),
        ),
      if (busy)
        const Text('正在读取…')
      else if (rows.isNotEmpty && rows.length % (history ? 60 : 40) == 0)
        _jump('加载更多', () => load(more: true)),
    ]);
  }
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
      if (mounted) setState(() => future = Store.call('brief231'));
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
    setState(() => future = preview());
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
                        await _ai('cover231', {
                          'key': tag,
                          'ids': id == 0 ? <int>[] : [id],
                        });
                        if (mounted) {
                          final parent = context
                              .findAncestorStateOfType<_GroupCenterState>();
                          parent?.refresh();
                        }
                      },
                      child: _touch(
                        Column(
                          children: [
                            AspectRatio(
                              aspectRatio: 1.35,
                              child: LibraryClip(
                                child: Art(
                                  number(r, 'cover'),
                                  key: ValueKey(r['cover']),
                                ),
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
  late final history = Store.call('replies231', {'id': widget.id});
  int? open;
  @override
  Widget build(BuildContext c) => FutureBuilder(
    future: history,
    builder: (c, s) {
      final rows = Store.rowList(s.data);
      return _sheetPage('原回答和判定', [
        if (s.hasError)
          const Text('无法读取本机记录，请检查媒体库锁。')
        else if (s.connectionState != ConnectionState.done)
          const Text('读取本机记录…')
        else if (rows.isEmpty)
          const Text('这里保留新版云端分析的文字回答。离线任务和旧版本没有存下的内容无法回看。')
        else ...[
          const Text('最近 12 个批次 · 原回答仅保存在本机，不随诊断导出。手动决定优先，模型可能有误。'),
          for (final r in rows) ...[
            _heading(
              c,
              '${label(r, "provider")} · ${date(number(r, "stamp"))}',
            ),
            _panel(
              c,
              Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  LibraryRow(
                    title: Text(label(r, 'outcome')),
                    subtitle: Text(
                      '${label(r, "model")} · ${number(r, "input") + number(r, "output")} Token · ${r["pending"] == 1 ? "待核账" : "估算 ${r["provider"] == "DeepSeek" ? "¥" : r"$"}${_price(r["amount"])}"}',
                    ),
                  ),
                  if (number(r, 'localFrames') > 0)
                    LibraryRow(
                      title: Text(
                        '本机 ${number(r, "localFrames")} 帧 · 同时运行 ${number(r, "overlap")} ms',
                      ),
                      subtitle: Text(label(r, 'local', '无可靠本机建议')),
                    ),
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    child: Text(label(r, 'why', '无可校验标签')),
                  ),
                  _jump(
                    open == number(r, 'stamp') ? '收起原回答' : '查看原回答',
                    () => setState(
                      () => open = open == number(r, 'stamp')
                          ? null
                          : number(r, 'stamp'),
                    ),
                  ),
                  if (open == number(r, 'stamp'))
                    Padding(
                      padding: const EdgeInsets.all(16),
                      child: Text(label(r, 'content', '服务没有提供文本正文')),
                    ),
                ],
              ),
            ),
          ],
        ],
      ]);
    },
  );
}
