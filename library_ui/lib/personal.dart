part of 'main.dart';

Widget _overlap(List<int> ids) => SizedBox(
  height: 52,
  width: 52 + (ids.length - 1) * 23.0,
  child: Stack(
    children: [
      for (final e in ids.asMap().entries)
        Positioned(left: e.key * 23.0, child: _portrait(e.value)),
    ],
  ),
);
Widget _portrait(int id) =>
    SizedBox.square(dimension: 50, child: LibraryClip(child: Art(id)));
Widget _sheetPage(String title, List<Widget> children) => LibraryPage(
  children: [
    _Top(title, back: true),
    Expanded(
      child: ListView.separated(
        padding: const EdgeInsets.fromLTRB(14, 6, 14, 56),
        itemCount: children.length,
        itemBuilder: (_, i) => children[i],
        separatorBuilder: (_, _) => const SizedBox(height: 8),
      ),
    ),
  ],
);

class _Personal extends StatefulWidget {
  const _Personal(this.store, {this.options = false});
  final Store store;
  final bool options;
  @override
  State<_Personal> createState() => _PersonalState();
}

class _PersonalState extends State<_Personal> {
  Store get store => widget.store;
  int days = 30, serial = 0, limit = 10;
  RowData? data;
  String query = '', filter = '', category = '', error = '';
  bool same = false, recent = false, score = false, history = false;
  @override
  void initState() {
    super.initState();
    store.changes.addListener(changed);
    load();
  }

  void changed() {
    if (store.changes.value.any(_groupTables.contains)) load();
  }

  @override
  void dispose() {
    store.changes.removeListener(changed);
    super.dispose();
  }

  Future<void> load([String? op, String key = '', int? value]) async {
    final seq = ++serial;
    try {
      final x = _map(
        await Store.call('privateTaste', {
          'days': days,
          'same': same,
          'recent': recent,
          if (op != null) 'op': op,
          'key': key,
          'value': value,
        }),
      );
      if (mounted && seq == serial)
        setState(() {
          data = x;
          error = '';
        });
    } on PlatformException catch (e) {
      if (mounted && seq == serial) setState(() => error = e.message ?? '读取失败');
    }
  }

  Future<void> options() async {
    await pushLibraryPage<void>(context, _Personal(store, options: true));
    if (mounted) load();
  }

  Future<void> inspect(RowData r) async {
    final id = label(r, 'id');
    final parts = _map(r['parts']);
    final action = await pushLibraryPage<String>(
      context,
      _sheetPage(label(r, 'name', '博主'), [
        _panel(
          context,
          LibraryRow(
            title: Text(
              '综合分  ${(r['score'] as num?)?.toStringAsFixed(1) ?? '记录不足'}',
            ),
            subtitle: Text(
              '累计 ${r['n']} 件 · ${r['days']} 天 · 首末跨度 ${r['span']} 天\n近 7 天 ${r['week']} 件 · 最近 ${date(number(r, 'latest'))}\n${_strings(r['groups']).join('  ')}',
            ),
          ),
        ),
        for (final k in _strings(data!['factors']))
          LibraryRow(
            title: Text(k),
            trailing: Text(
              parts[k] == null
                  ? '未知'
                  : '+${(parts[k] as num).toStringAsFixed(1)}',
            ),
          ),
        const Text('按可用权重归一化。下载来源未知按件计，缺失时间不推断。重复观看只计主动续播并达到时长的会话。'),
        for (final key in ['works', 'picked', 'excluded'])
          Builder(
            builder: (c) => _jump(
              key == 'works'
                  ? '查看作品'
                  : key == 'picked'
                  ? r['picked'] == true
                        ? '取消私人精选'
                        : '加入私人精选'
                  : '排除此博主',
              () => Navigator.pop(c, key),
            ),
          ),
      ]),
    );
    if (!mounted || action == null) return;
    if (action == 'works') {
      matches(author: id);
      return;
    }
    load(action, id);
  }

  Future<void> matches({String? author, List<String>? terms}) async {
    await pushLibraryPage<void>(
      context,
      _PersonalMatches(store, {
        'days': days,
        'same': same,
        'author': author,
        if (terms != null) 'terms': terms,
        'offset': 0,
      }),
    );
  }

  Future<void> save(List<String> terms) async {
    final groups = await _groups({});
    if (!mounted) return;
    await pushLibraryPage<RowData>(
      context,
      GroupFilter(
        store,
        groups,
        initial: {
          'all': terms,
          'days': days,
          'same': same,
          'name': terms.join(' · '),
        },
        category: 0,
        scope: {},
        editing: false,
        applyToList: false,
      ),
    );
    if (mounted) load();
  }

  Future<void> tune(String k, int i, String title, int current) async {
    final v = int.tryParse(
      await askText(
            context,
            store,
            title,
            k == 't' ? '正整数' : '非负整数',
            '$current',
          ) ??
          '',
    );
    if (!mounted || v == null) return;
    if (v < (k == 't' ? 1 : 0) ||
        v > 9999 ||
        k == 'w' &&
            v == 0 &&
            (data!['weights'] as List).where((n) => n != 0).length == 1 &&
            current > 0) {
      await _report(context, store, '请检查数值范围，权重不可全部为零');
      return;
    }
    load(k, '$i', v);
  }

  Widget tile(String text, VoidCallback tap, [String? sub]) => _panel(
    context,
    LibraryRow(
      title: Text(text),
      subtitle: sub == null ? null : Text(sub),
      onTap: tap,
    ),
  );
  Widget clear() => tile('清空偏好历史', () async {
    if (await _confirmCopy(
          context,
          store,
          '清空并停用',
          '清除本地观看、排除、精选和偏好设置。保留下载、原件、标签、人工纠正、收藏和分组。再次启用只从新记录开始。',
          '清空',
        ) &&
        mounted)
      load('clear');
  });
  List<Widget> settings(RowData x) => [
    tile('停止采集并隐藏', () => load('disable'), '暂停时的新下载不会在恢复后自动补入'),
    tile(
      '隐藏敏感内容 · ${x['sensitive'] == true ? '开' : '关'}',
      () => load('sensitive'),
      '私人标签始终不用于推荐',
    ),
    tile('导入历史下载记录', () async {
      if (await _confirmCopy(
            context,
            store,
            '重新纳入全部下载',
            '仅在本机读取已有作品和标签，会纳入停用期间的下载。',
            '导入',
          ) &&
          mounted)
        load('import');
    }),
    for (final e in {
      'excluded': '已排除博主',
      'hidden': '不再推荐',
      'ignored': '忽略组合',
      'less': '少看标签',
      'off': '隐藏分组',
      'picked': '私人精选',
    }.entries)
      if (_strings(x[e.key]).isNotEmpty) ...[
        _heading(context, e.value),
        for (final key in _strings(x[e.key]))
          LibraryRow(
            title: _one(
              _map(x['names'])[key]?.toString() ??
                  (e.key == 'excluded' || e.key == 'picked' ? '博主记录' : key),
            ),
            trailing: _jump('撤销', () => load(e.key, key)),
          ),
      ],
    _heading(context, '个性化管理'),
    for (final v in _strings(x['groups']))
      _jump(
        '${_strings(x['off']).contains(v) ? '显示' : '隐藏'} $v',
        () => load('off', v),
      ),
    if (x['imported'] == true) tile('撤销历史导入', () => load('undoImport')),
    const Text('累计按不同作品计。同一作品重下、图集或实况双轨只计 1 件。件数与天数同时满足才入组。隐藏不改标签。'),
    LibraryRow(
      title: const Text('建议门槛 · 累计 3 / 5 / 10 件'),
      subtitle: Text(
        '近 7 天 3 件，长期 30 天且 5 件。按现有记录预计命中\n${_map(x["suggested"]).entries.map((e) => "${e.key} ${e.value} 位").join(" · ")}',
      ),
      trailing: _jump('应用', () => load('suggested')),
    ),
    tile('恢复默认权重与门槛', () => load('reset')),
    for (final key in ['w', 't']) ...[
      _heading(context, key == 'w' ? '评分权重' : '分组门槛'),
      for (final entry in _strings(
        x[key == 'w' ? 'factors' : 'criteria'],
      ).asMap().entries)
        LibraryRow(
          title: Text(entry.value),
          trailing: _jump(
            '${(x[key == 'w' ? 'weights' : 'limits'] as List)[entry.key]}',
            () => tune(
              key,
              entry.key,
              entry.value,
              (x[key == 'w' ? 'weights' : 'limits'] as List)[entry.key],
            ),
          ),
        ),
    ],
    clear(),
  ];
  @override
  Widget build(BuildContext c) {
    final x = data ?? {};
    final rank = Store.rowList(x['rank']);
    final all = rank
        .where(
          (r) =>
              label(r, 'name').contains(query) &&
              (filter.isEmpty
                  ? number(r, 'period') > 0 || r['picked'] == true
                  : _strings(r['groups']).contains(filter)),
        )
        .toList();
    if (score || filter.isNotEmpty)
      all.sort((a, b) {
        if (a['picked'] != b['picked']) return a['picked'] == true ? -1 : 1;
        final v = ((b['score'] ?? -1) as num).compareTo(
          (a['score'] ?? -1) as num,
        );
        if (v != 0) return v;
        final t = number(b, 'latest').compareTo(number(a, 'latest'));
        return t == 0 ? label(a, 'id').compareTo(label(b, 'id')) : t;
      });
    final profile = Store.rowList(x['profile']);
    final updated = DateTime.fromMillisecondsSinceEpoch(number(x, 'updated'))
        .toString();
    final activeGroups = _strings(x['groups'])
        .where(
          (k) =>
              !_strings(x['off']).contains(k) &&
              rank.any((r) => _strings(r['groups']).contains(k)),
        )
        .toList();
    final entries = <Widget>[
      if (!widget.options)
        LibraryRow(
          title: const Text('审美训练与记录'),
          subtitle: const Text('从资源多选积累正反例，查看验证数量、个人规则和重算记录'),
          onTap: () => pushLibraryPage<void>(c, _Learning(store)),
        ),
      if (error.isNotEmpty) tile('$error · 重试', () => load()),
      if (data == null)
        const Text('读取本地索引…')
      else if (x.isEmpty)
        tile('请解锁后刷新', () => load())
      else if (x['enabled'] != true) ...[
        _heading(c, '只在本机了解保存偏好', icon: AppGlyphs.sparkle),
        const Text('按下载日期、收藏、已确认标签和主动续播整理本地作品。不会上传、调用模型或改变收藏与作品标签。随时可停用和清空。'),
        tile(
          '${history ? '✓  ' : ''}纳入已有下载记录',
          () => setState(() => history = !history),
          history ? '包括停用期间的下载' : '默认只统计开启后的首次下载',
        ),
        _primary(
          c,
          const Text('开启本地偏好'),
          () => load(history ? 'import' : 'enable'),
        ),
        clear(),
      ] else if (widget.options)
        ...settings(x)
      else ...[
        _segment(c, store, {7: '7天', 30: '30天', 90: '90天', 0: '全部'}, days, (v) {
          days = v;
          limit = 10;
          load();
        }),
        _panel(
          c,
          LibraryRow(
            title: Text('${x['total']} 件下载   ·   ${x['authors']} 位博主'),
            subtitle: Text(
              '已标注 ${x['n']} / ${x['total']}   ·   ${updated.substring(11, 16)} 更新',
            ),
            trailing: _jump('设置', options),
          ),
        ),
        _heading(c, '动态分组', action: _jump('门槛与隐藏', options)),
        if (activeGroups.isEmpty)
          const Text('尚无匹配的博主。保存不同日期的作品后可查看变化。')
        else
          SizedBox(
            height: 104,
            child: ListView(
              scrollDirection: Axis.horizontal,
              children: [
                for (final name in activeGroups)
                  Builder(
                    builder: (c) {
                      final rows = rank.where(
                        (r) => _strings(r['groups']).contains(name),
                      );
                      return Padding(
                        padding: const EdgeInsets.only(right: 8),
                        child: SizedBox(
                          width: 145,
                          child: _panel(
                            c,
                            prism.PressSurface(
                              fill: _clear,
                              shape: prism.AppShape.lg,
                              onPressed: () => setState(() {
                                filter = filter == name ? '' : name;
                                limit = 10;
                              }),
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  if (rows.isNotEmpty)
                                    _overlap(
                                      rows
                                          .map(
                                            (r) =>
                                                (r['covers'] as List).first
                                                    as int,
                                          )
                                          .take(3)
                                          .toList(),
                                    ),
                                  FittedBox(
                                    child: Text(
                                      '${filter == name ? '✓ ' : ''}$name · ${rows.length}',
                                    ),
                                  ),
                                ],
                              ),
                            ),
                            tint: filter == name ? _ink(c).primary : null,
                          ),
                        ),
                      );
                    },
                  ),
              ],
            ),
          ),
        _heading(
          c,
          filter.isEmpty ? '博主榜' : filter,
          action: _jump(
            filter.isNotEmpty
                ? '清除分组'
                : score
                ? '综合分 ↓'
                : '区间件数 ↓',
            () => setState(() {
              if (filter.isNotEmpty) {
                filter = '';
              } else {
                score = !score;
              }
            }),
          ),
        ),
        _search(c, store, '搜索博主', (v) => setState(() => query = v.trim())),
        if (all.isEmpty) const Text('本范围暂无符合条件的博主'),
        for (final r in all.take(limit))
          _panel(
            c,
            LibraryRow(
              leading: _overlap(
                (r['covers'] as List).cast<int>().take(2).toList(),
              ),
              title: _one('${r['picked'] == true ? '★ ' : ''}${r['name']}'),
              subtitle: Text('区间 ${r['period']} 件 · ${r['active']} 天'),
              trailing:const GlyphIcon(Glyphs.chevronForward),
              onTap: () => inspect(r),
            ),
          ),
        if (all.length > limit)
          _jump('更多博主', () => setState(() => limit += 20)),
        _heading(c, '偏好画像'),
        if (profile.isEmpty)
          const Text('尚无可统计标签，等待标注')
        else ...[
          const Text('按已标注作品去重，多标签占比可超过 100%。'),
          SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            child: Row(
              children: [
                for (final v in {
                  '',
                  ...profile.map((r) => label(r, 'category')),
                })
                  _jump(
                    '${v == category ? '✓ ' : ''}${v.isEmpty ? '全部' : v}',
                    () => setState(() => category = v),
                  ),
              ],
            ),
          ),
          for (final r
              in profile
                  .where((r) => category.isEmpty || r['category'] == category)
                  .take(8))
            LibraryRow(
              title: Text('${r['tag']}  ${r['n']}/${x['n']}'),
              subtitle: r['delta'] == null
                  ? null
                  : Text('上期变化 ${(r['delta'] as num).toStringAsFixed(1)} 个百分点'),
              onTap: () => matches(terms: [label(r, 'tag')]),
            ),
        ],
        _heading(c, '常见组合'),
        _segment(c, store, {false: '同作品 · 可跨帧', true: '同画面'}, same, (v) {
          same = v;
          load();
        }),
        if (Store.rowList(x['combos']).isEmpty)
          const Text('需要至少 3 件作品，来自 2 位博主'),
        for (final r in Store.rowList(x['combos']))
          _panel(
            c,
            Column(
              children: [
                LibraryRow(
                  title: Text(_strings(r['tags']).join(' + ')),
                  subtitle: Text('${r['n']} 件 · ${r['authors']} 位博主'),
                  onTap: () => matches(terms: _strings(r['tags'])),
                ),
                Wrap(
                  children: [
                    _jump('编辑并保存', () => save(_strings(r['tags']))),
                    _jump(
                      '忽略',
                      () => load('ignored', _strings(r['tags']).join(' · ')),
                    ),
                  ],
                ),
              ],
            ),
          ),
        _heading(
          c,
          '为你重温',
          action: _jump(x['recent'] == true ? '最近下载' : '按偏好', () {
            recent = !recent;
            load();
          }),
        ),
        const Text('从可读取的本地作品中选择。数据不足时按时间展示。'),
        for (final r in Store.rowList(x['revisit']))
          _panel(
            c,
            Column(
              children: [
                LibraryRow(
                  leading: _portrait(number(r, 'id')),
                  title: _one(label(r, 'title', '作品')),
                  subtitle: Text(
                    '${number(r, 'views') >= 3 ? '反复观看 · ' : ''}${label(r, 'why')}',
                  ),
                  onTap: () => openLocalWork(c, store, r),
                ),
                Wrap(
                  children: [
                    for (final t in _strings(r['tags']).take(3))
                      _jump(
                        '${_strings(x['less']).contains(t) ? '撤销' : '少看'} $t',
                        () => load('less', t),
                      ),
                    if (label(r, 'who').isNotEmpty)
                      _jump('排除博主', () => load('excluded', label(r, 'who'))),
                    _jump('不再推荐', () => load('hidden', '${r['id']}')),
                  ],
                ),
              ],
            ),
          ),
        _jump('管理排除和撤销', options),
      ],
    ];
    if (widget.options) return _sheetPage('私人偏好设置', entries);
    return ListView.separated(
      padding: const EdgeInsets.fromLTRB(14, 10, 14, 64),
      itemCount: entries.length,
      itemBuilder: (_, i) => entries[i],
      separatorBuilder: (_, _) => const SizedBox(height: 8),
    );
  }
}

class _PersonalMatches extends StatefulWidget {
  const _PersonalMatches(this.store, this.args);
  final Store store;
  final RowData args;
  @override
  State<_PersonalMatches> createState() => _MatchesState();
}

class _MatchesState extends State<_PersonalMatches> {
  final items = <RowData>[];
  bool more = true, busy = false;
  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load() async {
    if (busy) return;
    busy = true;
    try {
      final page = Store.rowList(
        _map(
          await Store.call('privateTaste', {
            ...widget.args,
            'offset': items.length,
          }),
        )['items'],
      );
      if (mounted)
        setState(() {
          more = page.length == 40;
          items.addAll(page);
        });
    } finally {
      busy = false;
    }
  }

  @override
  Widget build(BuildContext c) => _sheetPage('匹配作品', [
    for (final r in items)
      LibraryRow(
        leading: _portrait(number(r, 'id')),
        title: _one(label(r, 'title', '作品')),
        subtitle: Text(date(number(r, 'at'))),
        onTap: () => openLocalWork(c, widget.store, r),
      ),
    if (more) _jump('继续加载', load),
  ]);
}
