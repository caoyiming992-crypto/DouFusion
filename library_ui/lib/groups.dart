part of 'main.dart';

const _groupTables = {
  'rules',
  'resources',
  'ai_hit',
  'ai_state',
  'library_memberships',
  'groups',
  'localDay',
  'availability',
};
const _states = {
  'pending': '未分析作品',
  'failed': '分析失败',
  'empty': '没有标签',
  'done': '分析完成',
  'partial': '覆盖不全',
  'ideas': '待确认建议',
};
const _categories = ['风格氛围', '穿搭造型', '拍摄方式', '内容主题'];
const _icons = [
  AppGlyphs.sparkle,
  AppGlyphs.hanger,
  AppGlyphs.camera,
  AppGlyphs.light,
];
const _tints = [
  Color(0xff9160ec),
  Color(0xff358dfb),
  Color(0xff14b699),
  Color(0xffe88b12),
];
List<String> _strings(Object? list) => (list as List? ?? []).cast<String>();
String _summary(RowData r) {
  final parts = <String>{
    if (label(r, 'name').isNotEmpty) label(r, 'name'),
    for (final k in ['all', 'any', 'no'])
      if (_strings(r[k]).isNotEmpty)
        '${k == "no"
            ? "排除 "
            : k == "any"
            ? "任一 "
            : ""}${_strings(r[k]).join(" · ")}',
    if (r['same'] == true) '同画面',
    if (label(r, 'q').isNotEmpty) label(r, 'q'),
    if (label(r, 'kind').isNotEmpty)
      fineKinds[r['kind']] ?? primaryKinds[r['kind']] ?? '类型',
    if (label(r, 'author').isNotEmpty) '指定博主',
    if (number(r, 'collection') > 0) '当前收藏夹',
    if (r['favorite'] == true) '已收藏',
    if (number(r, 'days') > 0) '近 ${r["days"]} 天',
    if (number(r, 'since') > 0 || number(r, 'until') > 0) '日期范围',
    if (r['available'] != null) r['available'] == true ? '原件可用' : '缺少原件',
    if (_states.containsKey(r['state'])) _states[r['state']]!,
  };
  return parts.join(' · ');
}

Future<void> _results(
  BuildContext c,
  Store s,
  RowData rule, {
  RowData options = const {},
}) async {
  if (rule.containsKey('id')) unawaited(_writeRule(c, s, 'use', rule));
  await pushLibraryPage<void>(
    c,
    WorkPage(
      store: s,
      initialRule: rule,
      shortcut: options,
      initialKind: label(options, "kind"),
      title: label(
        rule,
        'name',
        _summary(rule).isEmpty ? '全部作品' : _summary(rule),
      ),
      nested: true,
    ),
  );
}

Future<RowData?> _center(
  BuildContext c,
  Store s, {
  RowData scope = const {},
  RowData initial = const {},
  bool manage = false,
  bool pick = false,
}) => pushLibraryPage<RowData>(
  c,
  GroupCenter(s, scope: scope, initial: initial, pick: pick, manage: manage),
);
Future<bool> _writeRule(
  BuildContext c,
  Store s,
  String op,
  RowData data, [
  int? to,
]) async {
  String error;
  try {
    error = await Store.call('groupEdit', {
      'op': op,
      'data': data,
      'to': to,
    }) as String;
  } on PlatformException catch (e) {
    error = e.message ?? '分组保存失败';
  }
  if (error.isEmpty) {
    if (!s.closed) s.changes.value = op == 'use' ? {'groupUse'} : {'groups'};
    return true;
  }
  if (c.mounted) await _report(c, s, error);
  return false;
}

Future<RowData> _groups(RowData scope, {bool home = false}) async =>
    _map(await Store.call('groupCenter', {'scope': scope, 'home': home}));
List<RowData> _frequent(RowData data) {
  final rules = Store.rowList(data['rules']);
  final recent = rules.where((r) => r['pinned'] != true).toList();
  final positions = recent.toList();
  recent.sort((a, b) {
    final used = number(b, 'used').compareTo(number(a, 'used'));
    return used != 0 ? used : positions.indexOf(a) - positions.indexOf(b);
  });
  return [
    ...rules.where((r) => r['pinned'] == true),
    ...recent,
    ...Store.rowList(data['tags'])
        .map(
          (t) => <String, Object?>{
            'name': t['tag'],
            'all': [t['tag']],
          },
        ),
  ];
}

class _HomeGroups extends StatefulWidget {
  const _HomeGroups(this.store);
  final Store store;
  @override
  State<_HomeGroups> createState() => _HomeGroupsState();
}

class _HomeGroupsState extends State<_HomeGroups> {
  late Future<RowData> future = _groups({}, home: true);
  bool dirty = false;
  @override
  void initState() {
    super.initState();
    widget.store.changes.addListener(refresh);
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (dirty && TickerMode.valuesOf(context).enabled) {
      dirty = false;
      future = _groups({}, home: true);
    }
  }

  void refresh() {
    if (!widget.store.changes.value.any(
      const {
        'groups',
        'groupUse',
        'resources',
        'ai_hit',
        'ai_state',
        'library_memberships',
      }.contains,
    ))
      return;
    if (!TickerMode.valuesOf(context).enabled) {
      dirty = true;
      return;
    }
    setState(() {
      future = _groups({}, home: true);
    });
  }

  @override
  void dispose() {
    widget.store.changes.removeListener(refresh);
    super.dispose();
  }

  @override
  Widget build(BuildContext c) => FutureBuilder(
    future: future,
    builder: (c, snap) {
      final payload = snap.data ?? {}, prefs = _map(payload['shortcuts']);
      final fixed = prefs['manual'] == true;
      final grid = prefs['grid'] == true;
      final list = [
        if (prefs['all'] != false)
          <String, Object?>{'ref': 'center', 'name': '全部标签'},
        if (fixed)
          ...Store.rowList(payload['tiles'])
        else
          for (final r in _frequent(payload))
            <String, Object?>{'rule': r, 'name': r['name']},
      ].take(prefs.containsKey('limit') ? number(prefs,'limit').clamp(0,64) : 64).toList();
      if (snap.hasError)
        return _jump(
          '分组读取失败，重试',
          () => setState(() { future = _groups({}, home: true); }),
        );
      if (list.isEmpty)
        return _jump('添加快捷分组', () => _editHome(c, widget.store));
      return LayoutBuilder(
        builder: (c, b) {
          final h =
              78.0 + max(0.0, MediaQuery.textScalerOf(c).scale(13) - 13) * 3;
          Widget item(int i) {
            final row = list[i],
                name = label(row, 'alias', label(row, 'name')),
                ref = row['ref'];
            final k = row['icon'] == null
                ? max(0, i - 1) % 4
                : number(row, 'icon');
            final broken = row['broken'] == true;
            void edit() => _editHome(c, widget.store);
            void open() {
              if (broken) {
                edit();
                return;
              }
              if (ref == 'center') {
                _center(c, widget.store);
                return;
              }
              if (ref == 'taste') {
                pushLibraryPage<void>(
                  c,
                  GroupCenter(widget.store, personal: true),
                );
                return;
              }
              _results(c, widget.store, {
                ..._map(row['rule']),
                'name': name,
              }, options: row);
            }

            final color = ref == 'center'
                ? _ink(c).primary
                : _tints[[0, 2, 3, 1][k]];
            return SizedBox(
              height: h,
              width: (b.maxWidth - 15) / 4,
              child: GestureDetector(
                onLongPress: edit,
                child: _panel(
                  c,
                  prism.PressSurface(
                    onPressed: open,
                    shape: prism.AppShape.lg,
                    fill: _clear,
                    child: Center(
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          GlyphIcon(
                            ref == 'center' ? AppGlyphs.layers : _icons[k],
                            size: 25,
                            color: color,
                          ),
                          _one(
                            name,
                            style: prism.AppTextStyle.footnote
                                .of(c)
                                .copyWith(
                                  fontSize: 13,
                                  fontWeight: FontWeight.w500,
                                ),
                          ),
                          if (broken || row.containsKey('count'))
                            _one(
                              broken ? '修复来源' : '${row["count"]} 件',
                              style: prism.AppTextStyle.caption2.of(c),
                            ),
                        ],
                      ),
                    ),
                  ),
                  tint: color,
                ),
              ),
            );
          }

          if (grid)
            return Wrap(
              spacing: 5,
              runSpacing: 5,
              children: [for (int i = 0; i < list.length; i++) item(i)],
            );
          return SizedBox(
            height: h,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: list.length,
              separatorBuilder: (_, _) => const SizedBox(width: 5),
              itemBuilder: (_, i) => item(i),
            ),
          );
        },
      );
    },
  );
}

class GroupCenter extends StatefulWidget {
  const GroupCenter(
    this.store, {
    super.key,
    this.scope = const {},
    this.initial = const {},
    this.pick = false,
    this.manage = false,
    this.personal = false,
  });
  final Store store;
  final RowData scope, initial;
  final bool pick, manage, personal;
  @override
  State<GroupCenter> createState() => _GroupCenterState();
}

class _GroupCenterState extends State<GroupCenter> {
  Store get store => widget.store;
  late bool managing = widget.manage;
  bool people = false;
  late bool taste = widget.personal;
  String search = '';
  late RowData scope = widget.scope;
  late RowData initial = widget.initial;
  late Future<RowData> future = load();
  Future<RowData> load() async =>
      people ? _map(await Store.call('creatorGroups')) : _groups(scope);
  @override
  void initState() {
    super.initState();
    store.changes.addListener(changed);
  }

  void changed() {
    if (taste) return;
    if (store.changes.value.any(
      people ? {'resources', 'creatorGroups'}.contains : _groupTables.contains,
    ))
      refresh();
  }

  void refresh() => setState(() {
    future = load();
  });
  @override
  void dispose() {
    store.changes.removeListener(changed);
    super.dispose();
  }

  void open(RowData rule) {
    if (widget.pick) {
      if (rule.containsKey('id'))
        unawaited(_writeRule(context, store, 'use', rule));
      Navigator.pop(context, rule);
    } else {
      _results(context, store, rule);
    }
  }

  bool matches(String name) =>
      name.toLowerCase().contains(search.toLowerCase());
  Future<void> editor(
    RowData data, {
    RowData? rule,
    int category = 0,
    bool create = false,
  }) async {
    final next = await pushLibraryPage<RowData>(
      context,
      GroupFilter(
        store,
        data,
        initial: rule ?? (create ? {} : initial),
        category: category,
        scope: rule == null ? scope : {},
        editing: rule != null,
        applyToList: widget.pick,
      ),
    );
    if (!mounted || next == null) return;
    if (next.remove('_saved') == true) {
      setState(() => managing = true);
      return;
    }
    initial = next;
    open(next);
  }

  List<prism.PopupMenuItem> menu(RowData r, RowData data) => [
    prism.PopupMenuItem(
      label: r['pinned'] == true ? '取消置顶' : '置顶',
      onPressed: () => _writeRule(context, store, 'pin', r),
    ),
    prism.PopupMenuItem(
      label: '编辑名称与条件',
      onPressed: () => editor(data, rule: r),
    ),
    prism.PopupMenuItem(
      label: '删除分组',
      danger: true,
      onPressed: () async {
        if (await _confirmCopy(
              context,
              store,
              '删除「${r['name']}」？',
              '只移除这条规则，作品、标签及收藏都会保留。',
              '删除',
            ) &&
            mounted)
          await _writeRule(context, store, 'delete', r);
      },
    ),
  ];
  Widget ruleTile(RowData r, RowData data) => LibraryRow(
    key: ValueKey(r['id']),
    leading: SizedBox.square(
      dimension: 48,
      child: LibraryClip(child: Art(number(r, 'cover'))),
    ),
    title: _one(label(r, 'name')),
    subtitle: Text(
      '${r["pinned"] == true ? "已置顶 · " : ""}${number(r, "count")} 件',
    ),
    trailing: MenuButton(store: store, items: menu(r, data)),
    onTap: () => open(r),
  );
  Widget tile(RowData r, RowData data) {
    final id = number(r, 'cover');
    return prism.ContextMenuRegion(
      menuBuilder: (_) => menu(r, data),
      child: GestureDetector(
        onTap: () => open(r),
        child: ClipPath(
          clipper: const ShapeBorderClipper(shape: prism.AppShape.md),
          child: Stack(
            fit: StackFit.expand,
            children: [
              if (id > 0)
                Art(id)
              else
                ColoredBox(
                  color: _ink(context).surfaceContainerHighest,
                  child: const GlyphIcon(AppGlyphs.layers),
                ),
              const DecoratedBox(
                decoration: BoxDecoration(
                  gradient: LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [_clear, Color(0xcc000000)],
                    stops: [.30, 1],
                  ),
                ),
              ),
              Positioned(
                left: 12,
                right: 8,
                bottom: 10,
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    _one(
                      label(r, 'name'),
                      style: prism.AppTextStyle.body
                          .of(context, emphasized: true)
                          .copyWith(color: const Color(0xffffffff)),
                    ),
                    Text(
                      '${number(r, "count")} 件',
                      style: const TextStyle(
                        fontSize: 13,
                        color: Color(0xffffffff),
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  void openPeople([String group = '']) => pushLibraryPage<void>(
    context,
    CreatorPage(store: store, manage: group.isEmpty, group: group),
  );
  @override
  Widget build(BuildContext c) => FutureBuilder(
    key: ValueKey((people, taste)),
    future: taste ? null : future,
    builder: (c, s) {
      final data = s.data ?? {};
      final works = people || taste ? <String, Object?>{} : data;
      final rules = Store.rowList(data['rules']);
      final aliases = _map(data['aliases']);
      final filtered = rules
          .where((r) => matches(label(r, 'name')) || matches(_summary(r)))
          .toList();
      final pins = filtered.where((r) => r['pinned'] == true).toList();
      final tags = Store.rowList(works['tags'])
          .where(
            (r) =>
                matches(label(r, 'tag')) ||
                matches(label(_map(data['display']), label(r, 'tag'))) ||
                aliases.entries.any(
                  (e) => matches(e.key) && e.value == r['tag'],
                ),
          )
          .toList();

      final counts = _map(data['counts']);
      final conditions = _summary(scope);
      final cats = _cats(works);
      final tabs = Padding(
        padding: const EdgeInsets.fromLTRB(12, 3, 12, 4),
        child: MediaQuery.withClampedTextScaling(
          maxScaleFactor: 1.22,
          child: _segment(
            c,
            store,
            {0: '作品分组', 1: '博主分类', 2: '私人偏好'},
            taste
                ? 2
                : people
                ? 1
                : 0,
            (i) {
              if (i == 2) {
                setState(() => taste = true);
                return;
              }
              taste = false;
              people = i == 1;
              search = '';
              refresh();
            },
          ),
        ),
      );
      if (taste)
        return LibraryPage(
          children: [
            _Top('智能分组', back: true),
            tabs,
            Expanded(child: _Personal(store)),
          ],
        );
      return LibraryPage(
        children: [
          _Top(
            '智能分组',
            back: true,
            actions: [
              _round(
                c,
                people ? '管理博主分类' : '新建分组',
                const Text('＋', style: TextStyle(fontSize: 25)),
                () => people ? openPeople() : editor(data, create: true),
              ),
            ],
          ),
          tabs,
          Expanded(
            child: ListView(
              padding: const EdgeInsets.fromLTRB(12, 3, 12, 44),
              children: [
                const SizedBox(height: 6),
                KeyedSubtree(
                  key: ValueKey(people),
                  child: _search(
                    c,
                    store,
                    people ? '搜索博主分类' : '搜索分组或标签',
                    (v) => setState(() => search = v.trim()),
                  ),
                ),
                const SizedBox(height: 10),
                if (s.connectionState == ConnectionState.waiting && !s.hasData)
                  const Text('正在读取本机分组…')
                else if (s.hasError)
                  prism.TextButton(
                    onPressed: refresh,
                    child: const Text('读取失败，重试'),
                  )
                else if (people) ...[
                  _primary(
                    c,
                    const Center(child: Text('管理博主分类与多标签')),
                    openPeople,
                  ),
                  _heading(c,'已分类博主'),
                  if(counts.values.whereType<num>().every((n)=>n<=0))LibraryRow(title:const Text('还没有分组成员'),subtitle:const Text('选择博主并设置分类或多个标签'),onTap:openPeople),
                  for(final name in counts.keys.where((name)=>number(counts,name)>0&&matches(name)))
                    LibraryRow(
                      title: Text(name),
                      trailing: Text('${number(counts, name)} 位'),
                      onTap: () => openPeople(name),
                    ),
                ] else ...[
                  if (conditions.isNotEmpty || initial.isNotEmpty)
                    LibraryRow(
                      title: Text(
                        [
                          conditions,
                          _summary(initial),
                        ].where((v) => v.isNotEmpty).join(' · '),
                      ),
                      trailing: prism.TextButton(
                        onPressed: () => open({}),
                        child: const Text('清空条件'),
                      ),
                    ),
                  _primary(
                    c,
                    Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 16),
                      child: Row(
                        children: [
                          GlyphIcon(
                            AppGlyphs.controls,
                            color: _ink(c).onPrimary,
                            size: 20,
                          ),
                          const SizedBox(width: 9),
                          const Expanded(child: Text('组合筛选')),
                          const Text('多标签匹配'),
                          GlyphIcon(
                            Glyphs.chevronForward,
                            color: _ink(c).onPrimary,
                            size: 16,
                          ),
                        ],
                      ),
                    ),
                    () => editor(data),
                  ),
                  _Live231(store,tags,scope,open,(r)=>editor(data,rule:r),key:ValueKey(search)),
                  if (managing) _jump('队列与历史作品',()=>pushLibraryPage<void>(c,AiPage(store,panel:'历史作品分析'))),
                  _heading(
                    c,
                    managing ? '我的分组' : '置顶分组',
                    action: prism.Chip(
                      label: managing ? '完成' : '管理',
                      onPressed: () => setState(() => managing = !managing),
                    ),
                  ),
                  if (managing) ...[
                    if (rules.isEmpty)
                      prism.TextButton(
                        onPressed: () => editor(data, create: true),
                        child: const Text('新建分组'),
                      ),
                    if (search.isEmpty)
                      ReorderableList(
                        shrinkWrap: true,
                        physics: const NeverScrollableScrollPhysics(),
                        itemCount: rules.length,
                        onReorderItem: (from, to) =>
                            _writeRule(c, store, 'move', rules[from], to),
                        itemBuilder: (c, i) => Row(
                          key: ValueKey(rules[i]['id']),
                          children: [
                            ReorderableDragStartListener(
                              index: i,
                              child: const SizedBox.square(
                                dimension: 48,
                                child: Center(
                                  child: GlyphIcon(Glyphs.dragHandle),
                                ),
                              ),
                            ),
                            Expanded(child: ruleTile(rules[i], data)),
                          ],
                        ),
                      )
                    else
                      for (final r in filtered) ruleTile(r, data),
                    LibraryRow(
                      title: const Text('编辑标签、判据与别名'),
                      onTap: () async {
                        await pushLibraryPage<void>(
                          c,
                          _Words(store, _map(data['words']),_map(data['words']).containsKey('受限风格')),
                        );
                        if (mounted) refresh();
                      },
                      trailing: const GlyphIcon(Glyphs.chevronForward),
                    ),
                  ] else if (pins.isNotEmpty)
                    LayoutBuilder(
                      builder: (c, b) => SizedBox(
                        height: b.maxWidth * .38,
                        child: ListView.separated(
                          scrollDirection: Axis.horizontal,
                          itemCount: pins.length,
                          separatorBuilder: (_, _) => const SizedBox(width: 6),
                          itemBuilder: (c, i) => SizedBox(
                            width: (b.maxWidth - 6) / 2,
                            child: tile(pins[i], data),
                          ),
                        ),
                      ),
                    )
                  else if (search.isEmpty)
                    _panel(
                      c,
                      LibraryRow(
                        title: const Text('创建分组，再置顶到这里'),
                        leading: const GlyphIcon(Glyphs.pin),
                        onTap: () => editor(data, create: true),
                      ),
                    ),
                  if (search.isEmpty && managing) ...[
                    _heading(c, '标签分类'),
                    _panel(
                      c,
                      Column(
                        children: [
                          for (int i = 0; i < 4; i++) ...[
                            if (i > 0) const prism.Divider(height: 1),
                            _touch(
                              Padding(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 15,
                                  vertical: 6,
                                ),
                                child: Row(
                                  children: [
                                    _panel(
                                      c,
                                      SizedBox.square(
                                        dimension: 36,
                                        child: Center(
                                          child: GlyphIcon(
                                            _icons[i],
                                            color: _tints[i],
                                          ),
                                        ),
                                      ),
                                      shape: prism.AppShape.md,
                                      tint: _tints[i],
                                    ),
                                    const SizedBox(width: 12),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.start,
                                        children: [
                                          Text(
                                            _categories[i],
                                            style: prism.AppTextStyle.body.of(
                                              c,
                                              emphasized: true,
                                            ),
                                          ),
                                          _one(
                                            cats[i + 1].take(3).join(' · '),
                                            style: prism.AppTextStyle.footnote
                                                .of(c)
                                                .copyWith(
                                                  color: _ink(c)
                                                      .onSurfaceVariant,
                                                ),
                                          ),
                                        ],
                                      ),
                                    ),
                                    const GlyphIcon(
                                      Glyphs.chevronForward,
                                      size: 16,
                                    ),
                                  ],
                                ),
                              ),
                              () => editor(data, category: i + 1),
                            ),
                          ],
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),
                    for (final state in Store.rowList(data['states']))
                      _panel(
                        c,
                        LibraryRow(
                          leading: const GlyphIcon(AppGlyphs.elapsed),
                          title: Text(_states[state['state']]!),
                          trailing: Text('${state['count']} 件  ›'),
                          onTap: () => open({'state': state['state']}),
                        ),
                      ),
                  ] else if (tags.isEmpty && filtered.isEmpty)
                    const Text('没有匹配的分组或标签'),
                  if (!managing && filtered.isNotEmpty) ...[
                    _heading(c, '我的分组'),
                    for (final r in filtered) ruleTile(r, data),
                  ],
                  if(search.isNotEmpty)_heading(c,'标签结果'),
                  if (tags.isEmpty && search.isEmpty)
                    Text(
                      conditions.isNotEmpty
                          ? '当前筛选条件下没有标签'
                          : '尚无标签，可在作品中手动添加或前往分析',
                    ),
                  if(search.isNotEmpty)for (final t in tags) LibraryRow(
                    leading:SizedBox.square(dimension:42,child:LibraryClip(child:Art.tag(t))),
                    title:Text(label(_map(data['display']),label(t,'tag'),label(t,'tag'))),
                    trailing:Text('${t["count"]} 件'),
                    onTap:()=>open({'all':[t['tag']]})),
                  Wrap(
                    children: [
                      prism.TextButton(
                        onPressed: () => editor(data, create: true),
                        child: const Text('创建分组'),
                      ),
                      prism.TextButton(
                        onPressed: () => pushLibraryPage<void>(
                          c,
                          WorkPage(store: store, nested: true, select: true),
                        ),
                        child: const Text('手动添加标签'),
                      ),
                      prism.TextButton(
                        onPressed: () =>
                            pushLibraryPage<void>(c, AiPage(store)),
                        child: const Text('前往分析'),
                      ),
                    ],
                  ),
                ],
              ],
            ),
          ),
        ],
      );
    },
  );
}

const _accountOnly = {
  '个人账号',
  '官方账号',
  '情侣账号',
  '很久没更新',
  '人像账号',
  '自拍账号',
  '模特',
  '反复观看',
};
List<List<String>> _cats(RowData data) {
  final w = _map(data['words']);
  final common = <String>{
    for (final t in Store.rowList(data['tags'])) label(t, 'tag'),
    '眼镜娘',
    '对镜拍',
    '日常vlog',
    '长发',
    '反差',
    '御姐风',
    '健身',
    '旅行',
    '旗袍',
    '汉服',
  };
  final style = {
    '反差',
    '御姐风',
    '甜妹',
    ..._map(w['风格']).keys,
    ..._map(w['受限风格']).keys,
  };
  final dress = {
    '眼镜娘',
    '旗袍',
    '汉服',
    ..._strings(w['外观']),
    ..._strings(w['穿搭']),
    '纹身',
    '模特',
  };
  for (final e in _map(data['outfits']).entries) {
    final values = _strings(e.value).where((v) => !_accountOnly.contains(v));
    if (['丝袜', '袜型', '上装', '下装', '整体造型', '鞋类', '配饰'].contains(e.key)) {
      dress.addAll(values);
    } else {
      style.addAll(values);
    }
  }
  final photo = {'对镜拍', '自拍', '摄影', '直播', '直播带货'};
  final topics = {
    '日常vlog',
    '健身',
    '旅行',
    ..._strings(w['画面']),
    ..._strings(data['raw']),
    ..._map(w['自定义']).keys,
    ..._map(data['aliases']).keys,
  }..removeAll({...style, ...dress, ...photo, ..._accountOnly});
  return [
    common.take(10).toList(),
    style.toList(),
    dress.toList(),
    photo.toList(),
    topics.toList(),
  ];
}

class GroupFilter extends StatefulWidget {
  const GroupFilter(
    this.store,
    this.data, {
    super.key,
    this.initial = const {},
    this.scope = const {},
    this.editing = false,
    this.applyToList = false,
    this.quick = false,
    this.category = 0,
  });
  final Store store;
  final RowData data, initial, scope;
  final bool editing, applyToList;
  final int category;
  final bool quick;
  @override
  State<GroupFilter> createState() => _GroupFilterState();
}

class _GroupFilterState extends State<GroupFilter> {
  Store get store => widget.store;
  late final RowData r = {...widget.initial};
  late final aliases = _map(widget.data['aliases']);
  String norm(String name) => label(aliases, name, name);
  late final include = {
    ..._strings(r['all']),
    ..._strings(r['any']),
  }.map(norm).toSet();
  late final exclude = _strings(r['no']).map(norm).toSet();
  late bool any = _strings(r['any']).isNotEmpty;
  late int category = widget.category;
  bool negative = false, busy = false, moreWords = false;
  late bool advanced = exclude.isNotEmpty || r['same'] == true;
  final search = TextEditingController();
  String error = '';
  Timer? debounce;
  int generation = 0;
  RowData? preview;
  late final cats = _cats(widget.data);
  @override
  void initState() {
    super.initState();
    store.changes.addListener(changed);
    refresh();
  }

  void changed() {
    if (store.changes.value.any(_groupTables.contains)) refresh();
  }

  @override
  void dispose() {
    store.changes.removeListener(changed);
    debounce?.cancel();
    search.dispose();
    super.dispose();
  }

  RowData get rule => {
    ...r,
    'all': any ? [] : include.toList(),
    'any': any ? include.toList() : [],
    'no': exclude.toList(),
  };
  void refresh() {
    final token = ++generation;
    debounce?.cancel();
    setState(() {
      preview = null;
      error = '';
    });
    debounce = Timer(const Duration(milliseconds: 160), () async {
      try {
        final result = _map(
          await Store.call('groupPreview', {
            ...widget.scope,
            'rule': rule,
            'sequence': token,
            if(widget.quick) 'facets':true,
          }),
        );
        if (mounted && token == generation) setState(() => preview = result);
      } on PlatformException catch (e) {
        if (mounted && token == generation)
          setState(() => error = e.message ?? '查询失败');
      }
    });
  }


  Widget quickSheet(BuildContext c){
    final q=search.text.trim().toLowerCase();
    final seen=<String>{};
    final display=_map(widget.data['display']);
    final present=Store.rowList(preview?['tags']??widget.data['tags']).where((t)=>number(t,'count')>0&&seen.add(label(t,'tag'))).toList();
    for(final item in present)item['name']=display[item['tag']]??item['tag'];
    final selected={...include,...exclude};
    final shown=present.where((t)=>!selected.contains(label(t,'tag'))&&_matchTag(t,q,aliases));
    void update(VoidCallback edit){edit();refresh();}
    return SafeArea(top:false,child:Padding(padding:EdgeInsets.fromLTRB(16,4,16,12+MediaQuery.viewInsetsOf(c).bottom),
      child:Column(mainAxisSize:MainAxisSize.min,crossAxisAlignment:CrossAxisAlignment.stretch,children:[
        Row(children:[
          Expanded(child:_title240(c,'筛选作品')),
          _round(c,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(c)),
        ]),
        Flexible(child:ListView(shrinkWrap:true,children:[
          _search(c,store,'搜索可用标签',(v)=>setState((){}),controller:search),
          const SizedBox(height:10),
          if(selected.isNotEmpty)Wrap(spacing:6,runSpacing:6,children:[
            for(final k in selected)prism.Chip(
              label:'${exclude.contains(k)?"排除 ":""}${label(display,k,k)} ×',selected:true,
              onPressed:()=>toggle(k,removeFrom:exclude.contains(k))),
          ]),
          _strip231([
            for(final action in ['同时包含','任一符合','排除'])
              prism.Chip(label:action,selected:negative?action=='排除':action==(any?'任一符合':'同时包含'),
                onPressed:()=>update((){negative=action=='排除';if(!negative)any=action=='任一符合';})),
            prism.Chip(label:'同一画面',selected:r['same']==true,onPressed:()=>update(()=>r['same']=r['same']!=true)),
          ]),
          if(error.isNotEmpty)Text(error)
          else if(shown.isEmpty&&preview!=null)_caption240(c,'没有其他可用标签，试试移除上面的条件。')
          else Wrap(spacing:6,runSpacing:6,children:[
            for(final item in shown.take(q.isEmpty&&!moreWords?15:80))
              prism.Chip(label:'${_name240(item)} · ${number(item,"count")}',onPressed:()=>toggle(label(item,'tag'))),
            if(shown.length>15&&q.isEmpty&&!moreWords)_jump('更多标签',()=>setState(()=>moreWords=true)),
          ]),
          const SizedBox(height:12),
          _segment(c,store,primaryKinds,label(r,'kind'),(k)=>update(()=>r['kind']=k)),
          if(counted && number(preview!,'count')==0)
            _caption240(c,r['same']==true?'没有同一画面的共同证据。试试取消同一画面。':
              exclude.isNotEmpty?'排除条件只接受已完成且覆盖完整的作品。':'当前组合没有作品，可单独移除条件。'),
          const SizedBox(height:6),
        ])),
        _pair240(c,counted?'看 ${number(preview!,"count")} 件作品':'查询中…',
          (){if(counted)Navigator.pop(c,rule);},'清空',reset),
        _strip231([
          _jump('保存标签组合',save),
          _jump('更多筛选',()=>Navigator.pop(c,{...rule,'_more':true})),
        ]),
      ])));
  }
  bool get counted=>preview!=null&&error.isEmpty;

  void toggle(String name, {bool? removeFrom}) {
    final key = norm(name), neg = removeFrom ?? negative;
    final target = neg ? exclude : include;
    if (!target.remove(key)) {
      if ((neg ? include : exclude).contains(key)) {
        setState(() => error = '「$name」与另一栏冲突，请先移除');
        return;
      }
      if (target.length >= 48) {
        setState(() => error = '每栏最多 48 个标签');
        return;
      }
      target.add(key);
    }
    if (neg&&!widget.quick) negative = false;
    refresh();
  }

  void reset() {
    include.clear();
    exclude.clear();
    any = false;
    negative = false;
    r.removeWhere((key, _) => !['id', 'name', 'pinned', 'used'].contains(key));
    search.clear();
    category = 0;
    refresh();
  }

  Future<void> save() async {
    if (busy) return;
    final persisted = rule;
    final scope = widget.scope;
    if (_summary(scope).isNotEmpty) {
      final merge = await _confirmCopy(
        context,
        store,
        '同时保存当前筛选？',
        '${_summary(scope)}。取消后只保存本页条件。',
        '同时保存',
      );
      if (!mounted) return;
      if (merge) {
        for (final key in ['author', 'q', 'kind', 'collection', 'days']) {
          if (scope[key] == null || scope[key] == '' || scope[key] == 0)
            continue;
          if (persisted[key] != null &&
              persisted[key] != scope[key] &&
              persisted[key] != '' &&
              persisted[key] != 0) {
            setState(() => error = '两个筛选条件重叠，请先统一类型、博主或日期');
            return;
          }
          persisted[key] = scope[key];
        }
      }
    }
    if (_summary({...persisted, 'name': '', 'same': false}).isEmpty) {
      setState(() => error = '至少选择一个标签或筛选条件');
      return;
    }
    final name = await askText(
      context,
      store,
      widget.editing ? '编辑分组' : '保存为分组',
      '分组名称',
      label(r, 'name'),
    );
    if (name == null || !mounted) return;
    busy = true;
    persisted['name'] = name;
    if (await _writeRule(context, store, 'save', persisted) && mounted)
      Navigator.pop(context, <String, Object?>{'_saved': true});
    busy = false;
  }

  Widget choice(
    String title,
    Map<bool, String> labels,
    bool value,
    ValueChanged<bool> update,
  ) => Row(
    children: [
      Expanded(
        flex: 44,
        child: Text(
          title,
          style: prism.AppTextStyle.body.of(context, emphasized: true),
        ),
      ),
      Expanded(
        flex: 56,
        child: FittedBox(
          fit: BoxFit.scaleDown,
          child: SizedBox(
            width: 218,
            child: prism.SegmentedControl<bool>(
              stretches: true,
              size: prism.TonalButtonSize.bar,
              segments: [for (final e in labels.entries) (e.key, e.value)],
              value: value,
              onChanged: (v) {
                update(v);
                refresh();
              },
            ),
          ),
        ),
      ),
    ],
  );
  Widget tokens(bool neg) {
    final tags = neg ? exclude : include;
    final color = neg ? _ink(context).error : _ink(context).primary;
    return Wrap(
      spacing: 6,
      runSpacing: 4,
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        for (final tag in tags)
          _touch(
            _panel(
              context,
              Padding(
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 6,
                ),
                child: _one(
                  '${display(tag)}  ×',
                  style: prism.AppTextStyle.subheadline
                      .of(context, emphasized: true)
                      .copyWith(color: color),
                ),
              ),
              shape: prism.AppShape.full,
              tint: color,
            ),
            () => toggle(tag, removeFrom: neg),
            shape: prism.AppShape.full,
          ),
        if (neg || negative || tags.isEmpty)
          _round(
            context,
            neg ? '选择排除标签' : '选择包含标签',
            negative == neg
                ? GlyphIcon(Glyphs.check, size: 18, color: color)
                : Text('＋', style: TextStyle(color: color, fontSize: 19)),
            () => setState(() => negative = neg),
          ),
      ],
    );
  }

  String display(String tag) => label(
    _map(widget.data['display']),
    norm(tag),
    tag == '眼镜' && norm('眼镜娘') == tag ? '眼镜娘' : tag,
  );
  Future<void> conditions() => _sheet<void>(
    context,
    store,
    (sheet) => StatefulBuilder(
      builder: (c, rebuild) {
        void edit(String k, Object? v) {
          if (v == null || v == '') {
            r.remove(k);
          } else {
            r[k] = v;
          }
          rebuild(() {});
          refresh();
        }

        return ListView(
          padding: const EdgeInsets.all(16),
          children: [
            _heading(c, '更多条件', action: _jump('完成', () => Navigator.pop(c))),
            const Text('排除作用于整件作品。日期按设备本地自然日计算，原件缺失含部分缺失。'),
            _section('媒体类型'),
            Wrap(
              spacing: 4,
              children: [
                for (final e in {...primaryKinds, ...fineKinds}.entries)
                  prism.Chip(
                    label: e.value,
                    selected: label(r, 'kind') == e.key,
                    onPressed: () => edit('kind', e.key),
                  ),
              ],
            ),
            LibraryRow(
              title: Text(label(r, 'author').isEmpty ? '所有博主' : '已选择博主'),
              trailing: const GlyphIcon(Glyphs.chevronForward),
              onTap: () async {
                final k = await pushLibraryPage<String>(
                  c,
                  CreatorPage(store: store, picker: true),
                  picker: true,
                );
                if (k != null && c.mounted) edit('author', k);
              },
            ),
            _section('按下载日期'),
            Wrap(
              spacing: 5,
              children: [
                for (final d in [0, 7, 30, 90])
                  prism.Chip(
                    label: d == 0 ? '不限' : '近 $d 天',
                    selected: number(r, 'days') == d && number(r, 'since') == 0,
                    onPressed: () {
                      r.remove('since');
                      r.remove('until');
                      edit('days', d);
                    },
                  ),
              ],
            ),
            LibraryRow(
              title: Text(
                number(r, 'since') == 0
                    ? '指定日期范围'
                    : '${date(number(r, "since"))} 至 ${date(number(r, "until") - 1)}',
              ),
              onTap: () async {
                final v = await askText(
                  c,
                  store,
                  '下载日期',
                  '2026-01-01 2026-12-31',
                );
                if (v == null || !c.mounted) return;
                final pair = v.split(RegExp(r'\s+'));
                final d = DateTime.tryParse(pair.first),
                    end = DateTime.tryParse(pair.last);
                if (pair.length != 2 ||
                    d == null ||
                    end == null ||
                    d.isAfter(end) ||
                    pair.first != d.toIso8601String().split('T')[0] ||
                    pair.last != end.toIso8601String().split('T')[0]) {
                  await _report(c, store, '请填写起止日期，中间用空格分开');
                  return;
                }
                r.remove('days');
                r['until'] = DateTime(
                  end.year,
                  end.month,
                  end.day + 1,
                ).millisecondsSinceEpoch;
                edit('since', d.millisecondsSinceEpoch);
              },
            ),
            LibraryRow(
              title: Text(
                number(r, 'days') > 0 ? '近 ${r["days"]} 天' : '自定义最近 N 天',
              ),
              onTap: () async {
                final v = int.tryParse(
                  await askText(c, store, '滚动日期', '天数 1 至 36500') ?? '',
                );
                if (v != null && v > 0 && v <= 36500 && c.mounted) {
                  r.remove('since');
                  r.remove('until');
                  edit('days', v);
                }
              },
            ),
            _section('收藏与原件'),
            Wrap(
              spacing: 6,
              children: [
                prism.Chip(
                  label: '已收藏',
                  selected: r['favorite'] == true,
                  onPressed: () =>
                      edit('favorite', r['favorite'] == true ? null : true),
                ),
                for (final v in [true, false])
                  prism.Chip(
                    label: v ? '原件可用' : '缺少原件',
                    selected: r['available'] == v,
                    onPressed: () =>
                        edit('available', r['available'] == v ? null : v),
                  ),
              ],
            ),
            _section('分析状态'),
            Wrap(
              spacing: 6,
              children: [
                for (final e in _states.entries)
                  prism.Chip(
                    label: e.value,
                    selected: r['state'] == e.key,
                    onPressed: () =>
                        edit('state', r['state'] == e.key ? null : e.key),
                  ),
              ],
            ),
          ],
        );
      },
    ),
  );
  @override
  Widget build(BuildContext c) {
    if(widget.quick)return quickSheet(c);
    final width = MediaQuery.sizeOf(c).width;
    final q = search.text.trim().toLowerCase();
    final unique = <String, String>{};
    final list = q.isEmpty
        ? cats[category]
        : [
            ...cats.expand((s) => s),
            ...Store.rowList(widget.data['tags']).map((t) => label(t, 'tag')),
          ];
    for (final word in list) {
      if (_accountOnly.contains(word)) continue;
      if (q.isEmpty ||
          word.toLowerCase().contains(q) ||
          norm(word).toLowerCase().contains(q))
        unique.putIfAbsent(norm(word), () => word);
    }
    final results = Store.rowList(preview?['samples']);
    final other = _summary({
      ...r,
      'name': '',
      'all': [],
      'any': [],
      'no': [],
      'same': false,
    });
    return LibraryPage(
      children: [
        _Top(
          '组合筛选',
          back: true,
          actions: [prism.Chip(label: '重置', onPressed: reset)],
        ),
        Expanded(
          child: ListView(
            padding: const EdgeInsets.fromLTRB(13, 4, 13, 28),
            children: [
              _panel(
                c,
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    choice(
                      '包含标签',
                      {false: '全部满足', true: '任一满足'},
                      any,
                      (v) => any = v,
                    ),
                    tokens(false),
                    _jump(
                      advanced ? '收起高级条件' : '高级 · 排除与同画面',
                      () => setState(() {
                        advanced = !advanced;
                        if (!advanced) negative = false;
                      }),
                    ),
                    if (advanced || exclude.isNotEmpty) ...[
                      const SizedBox(height: 1),
                      const prism.Divider(height: 1),
                      const SizedBox(height: 5),
                      Text(
                        '排除标签',
                        style: prism.AppTextStyle.body.of(c, emphasized: true),
                      ),
                      tokens(true),
                    ],
                  ],
                ),
                padding: const EdgeInsets.fromLTRB(15, 7, 12, 3),
              ),
              const SizedBox(height: 6),
              if (advanced || r['same'] == true)
                _panel(
                  c,
                  choice(
                    '匹配范围',
                    {false: '同一作品', true: '同一画面'},
                    r['same'] == true,
                    (v) => r['same'] = v,
                  ),
                  padding: const EdgeInsets.symmetric(
                    horizontal: 15,
                    vertical: 6,
                  ),
                ),
              const SizedBox(height: 6),
              _search(
                c,
                store,
                negative ? '选择排除标签 · 整部作品生效' : '搜索标签',
                (_) => setState(() {}),
                controller: search,
              ),
              Row(
                children: [
                  for (final (i, text) in [
                    '常用',
                    '风格',
                    '穿搭',
                    '拍摄',
                    '主题',
                  ].indexed)
                    Expanded(
                      child: _touch(
                        DecoratedBox(
                          decoration: BoxDecoration(
                            border: Border(
                              bottom: BorderSide(
                                color: i == category ? _ink(c).primary : _clear,
                                width: 2,
                              ),
                            ),
                          ),
                          child: Padding(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 5,
                              vertical: 8,
                            ),
                            child: Text(
                              text,
                              style: prism.AppTextStyle.subheadline
                                  .of(c, emphasized: true)
                                  .copyWith(
                                    color: i == category
                                        ? _ink(c).primary
                                        : _ink(c).onSurfaceVariant,
                                  ),
                            ),
                          ),
                        ),
                        () {
                          search.clear();
                          setState(() => category = i);
                        },
                      ),
                    ),
                ],
              ),
              Wrap(
                spacing: 6,
                runSpacing: 1,
                children: [
                  for (final e in unique.entries.take(
                    q.isEmpty && !moreWords ? 8 : unique.length,
                  ))
                    SizedBox(
                      width: (width - 44) / 4,
                      child: _touch(
                        _panel(
                          c,
                          Padding(
                            padding: const EdgeInsets.symmetric(
                              vertical: 7,
                              horizontal: 4,
                            ),
                            child: Center(
                              child: FittedBox(
                                fit: BoxFit.scaleDown,
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Text(
                                      e.value,
                                      style: prism.AppTextStyle.subheadline
                                          .of(c, emphasized: true)
                                          .copyWith(
                                            color: include.contains(e.key)
                                                ? _ink(c).primary
                                                : exclude.contains(e.key)
                                                ? _ink(c).error
                                                : null,
                                          ),
                                    ),
                                    if (include.contains(e.key))
                                      GlyphIcon(
                                        Glyphs.check,
                                        size: 16,
                                        color: _ink(c).primary,
                                      ),
                                    if (exclude.contains(e.key))
                                      GlyphIcon(
                                        Glyphs.close,
                                        size: 16,
                                        color: _ink(c).error,
                                      ),
                                  ],
                                ),
                              ),
                            ),
                          ),
                          shape: prism.AppShape.full,
                          tint: include.contains(e.key)
                              ? _ink(c).primary
                              : exclude.contains(e.key)
                              ? _ink(c).error
                              : null,
                        ),
                        () => toggle(e.key),
                        shape: prism.AppShape.full,
                      ),
                    ),
                ],
              ),
              if (q.isEmpty && unique.length > 8)
                _jump(
                  moreWords ? '收起词库' : '展开本类 ${unique.length} 词',
                  () => setState(() => moreWords = !moreWords),
                ),
              if (q.isNotEmpty && unique.isEmpty) const Text('没有匹配的标签'),
              _heading(c, '匹配预览', action: _jump('更多条件', conditions)),
              if (other.isNotEmpty || _summary(widget.scope).isNotEmpty)
                Text('$other  ${_summary(widget.scope)}'),
              if (results.isNotEmpty)
                Row(
                  spacing: 4,
                  children: [
                    for (final h in results)
                      SizedBox(
                        width: (width - 34) / 3,
                        height: width * .283,
                        child: LibraryClip(
                          child: Art(number(h, 'id'), key: ValueKey(h['id'])),
                        ),
                      ),
                  ],
                )
              else if (preview != null)
                _panel(
                  c,
                  Column(
                    children: [
                      Text(
                        '当前无匹配 · ${Store.rowList(widget.data["states"]).where((s) => s["state"] == "pending").fold(0, (n, s) => n + number(s, "count"))} 件尚未分析。符合作品级条件的词可能来自不同画面，手动或时序词不能证明同帧。',
                      ),
                      Wrap(
                        children: [
                          _jump('清空条件', reset),
                          _jump(
                            '继续分析',
                            () => pushLibraryPage<void>(
                              c,
                              AiPage(store, panel: '历史作品分析'),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                  padding: const EdgeInsets.all(12),
                ),
              const SizedBox(height: 5),
              Text(
                '排除作用于整件作品。同一画面要求有共同的子图或帧证据。',
                style: prism.AppTextStyle.footnote.of(c),
              ),
            ],
          ),
        ),
        if (error.isNotEmpty)
          Text(error, style: TextStyle(color: _ink(c).error)),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 6, 12, 12),
          child: Row(
            spacing: 8,
            children: [
              Expanded(
                child: _touch(
                  _panel(
                    c,
                    SizedBox(
                      height: 48,
                      child: Center(
                        child: Text(
                          widget.editing ? '保存修改' : '保存为分组',
                          style: prism.AppTextStyle.headline.of(c),
                        ),
                      ),
                    ),
                    shape: prism.AppShape.full,
                  ),
                  save,
                ),
              ),
              Expanded(
                child: _primary(
                  c,
                  Center(
                    child: FittedBox(
                      fit: BoxFit.scaleDown,
                      child: Text(
                        preview == null
                            ? '正在匹配…'
                            : '查看 ${number(preview!, "count")} 件作品',
                      ),
                    ),
                  ),
                  () {
                    if (preview == null) return;
                    if (widget.applyToList) {
                      Navigator.pop(c, rule);
                    } else {
                      _results(c, store, {...rule}..remove('id'));
                    }
                  },
                ),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

Future<void> _editCreator(BuildContext c, Store store, RowData row) async {
  final key = label(row, 'key');
  final data = _map(await Store.call('creatorGroups', {'key': key}));
  if (!c.mounted) return;
  final current = _map(data['current']);
  String main = label(current, 'main', '其他');
  final tags = _strings(current['tags']).toSet();
  final names = {..._strings(data['tags']), ...tags};
  await _sheet<void>(
    c,
    store,
    (ctx) => StatefulBuilder(
      builder: (s, rebuild) {
        Future<void> save(bool remove) async {
          try {
            final ok = await Store.call('creatorGroups', {
              'key': key,
              'data': remove ? {} : {'main': main, 'tags': tags.toList()},
            });
            if (!s.mounted) return;
            if (ok != true) return await _report(s, store, '无法保存分类');
            store.changes.value = {'creatorGroups'};
            Navigator.pop(s);
          } on PlatformException catch (e) {
            if (s.mounted) await _report(s, store, e.message ?? '分类保存失败');
          }
        }

        return Column(
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12),
              child: _heading(
                s,
                label(row, 'name', '博主分类'),
                action: prism.TextButton(
                  onPressed: () => save(false),
                  child: const Text('保存'),
                ),
              ),
            ),
            Expanded(
              child: ListView(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 28),
                children: [
                  _section('主分组 · 不会标记作品'),
                  Wrap(
                    spacing: 6,
                    runSpacing: 6,
                    children: [
                      for (final name in _strings(data['names']))
                        prism.Chip(
                          label: name,
                          selected: main == name,
                          onPressed: () => rebuild(() => main = name),
                        ),
                    ],
                  ),
                  _section(
                    '博主标签',
                    action: prism.TextButton(
                      onPressed: () async {
                        final tag = await askText(s, store, '新标签', '自定义博主标签');
                        if (tag != null && s.mounted)
                          rebuild(() {
                            names.add(tag);
                            tags.add(tag);
                          });
                      },
                      child: const Text('添加'),
                    ),
                  ),
                  Wrap(
                    spacing: 6,
                    runSpacing: 6,
                    children: [
                      for (final name in names)
                        prism.Chip(
                          label: name,
                          selected: tags.contains(name),
                          onPressed: () => rebuild(() {
                            if (!tags.remove(name)) tags.add(name);
                          }),
                        ),
                    ],
                  ),
                  prism.TextButton(
                    onPressed: () => save(true),
                    child: const Text('移除这位博主的分类与标签'),
                  ),
                ],
              ),
            ),
          ],
        );
      },
    ),
  );
}
