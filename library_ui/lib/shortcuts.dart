part of 'main.dart';

Future<void> _editHome(BuildContext c, Store store) async {
  try {
    final data = await _groups({});
    if (c.mounted) await pushLibraryPage<void>(c, _HomeEditor(store, data));
  } on PlatformException catch (e) {
    if (c.mounted) await _report(c, store, e.message ?? '无法读取分组');
  }
}

class _HomeEditor extends StatefulWidget {
  const _HomeEditor(this.store, this.data);
  final Store store;
  final RowData data;
  @override
  State<_HomeEditor> createState() => _EditState();
}

class _EditState extends State<_HomeEditor> {
  late final prefs = _map(widget.data['shortcuts']);
  late final tiles = Store.rowList(prefs['tiles']).toList();
  late bool manual = prefs['manual'] != false;
  late bool grid = prefs['grid'] != false;
  late bool all = prefs['all'] != false;
  late int limit = prefs.containsKey('limit') ? number(prefs,'limit') : 8;
  String q = '', detail = '';
  late final catalog = <String, String>{
    'taste': '私人偏好',
    'fav': '已收藏',
    for (final e in _states.entries) 's:${e.key}': e.value,
    for (final g in Store.rowList(widget.data['rules']))
      'g:${g["id"]}': label(g, 'name'),
    for (final word in {
      ...Store.rowList(widget.data['tags']).map((e) => label(e, 'tag')),
      ..._strings(widget.data['raw']),
    })
      't:$word': label(_map(widget.data['display']), word, word),
  };
  Future<void> save({bool reset = false}) async {
    try {
      final ok = await Store.call(
        'saveShortcuts',
        reset
            ? {}
            : {
                'manual': manual,
                'all': all,
                'grid': grid,
                'limit': limit,
                'tiles': tiles,
              },
      );
      if (!mounted) return;
      if (ok != true) {
        await _report(context, widget.store, '未能保存首页设置');
        return;
      }
      widget.store.changes.value = {'groups'};
      Navigator.of(context).pop();
    } on PlatformException catch (e) {
      if (mounted) await _report(context, widget.store, e.message ?? '保存失败');
    }
  }

  Future<void> rename(RowData t) async {
    final name = await askText(
      context,
      widget.store,
      '快捷名称',
      '仅改变此处显示',
      label(t, 'alias', label(t, 'name')),
    );
    if (mounted && name != null) setState(() => t['alias'] = name);
  }

  @override
  Widget build(BuildContext c) {
    final used = tiles.map((x) => x['ref']).toSet();
    final choices = catalog.entries
        .where(
          (e) =>
              !used.contains(e.key) &&
              ('${e.key}${e.value}').toLowerCase().contains(q.toLowerCase()),
        )
        .toList();
    return LibraryPage(
      children: [
        _Top(
          '首页分组',
          back: true,
          actions: [
            _jump('取消', () => Navigator.pop(c)),
            _jump('保存', () => save()),
          ],
        ),
        Expanded(
          child: CustomScrollView(
            slivers: [
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(14, 4, 14, 8),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      _segment(
                        c,
                        widget.store,
                        {false: '自动推荐', true: '手动固定'},
                        manual,
                        (x) => setState(() => manual = x),
                      ),
                      Wrap(
                        spacing: 6,
                        children: [
                          for (final v in {0, 1, 4, 8, 12, 16, limit})
                            prism.Chip(
                              label: '$v 项',
                              selected: v == limit,
                              onPressed: () => setState(() => limit = v),
                            ),
                          _jump('自定义', () async {
                            final n = int.tryParse(
                              await askText(
                                    c,
                                    widget.store,
                                    '展示数量',
                                    '0 至 64',
                                  ) ??
                                  '',
                            );
                            if (mounted && n != null && n >= 0 && n <= 64)
                              setState(() => limit = n);
                          }),
                          _jump(
                            grid ? '多行网格' : '单行横滑',
                            () => setState(() => grid = !grid),
                          ),
                          _jump(
                            all ? '保留全部标签' : '隐藏全部标签',
                            () => setState(() => all = !all),
                          ),
                          _jump('恢复默认', () async {
                            if (await _confirmCopy(
                              c,
                              widget.store,
                              '恢复默认布局？',
                              '清除快捷设置，不影响作品和分组。',
                              '恢复',
                            ))
                              await save(reset: true);
                          }),
                        ],
                      ),
                      if (manual)
                        const Text('长按拖动排序，点击编辑。置顶项优先展示。长按首页卡片也可以进入。')
                      else
                        const Text('按使用情况自动推荐，保留手动排列。'),
                    ],
                  ),
                ),
              ),
              if (manual) ...[
                SliverReorderableList(
                  itemCount: tiles.length,
                  onReorderItem: (a, b) => setState(() {
                    tiles.insert(b, tiles.removeAt(a));
                  }),
                  itemBuilder: (c, i) {
                    final row = tiles[i], ref = label(row, 'ref');
                    final valid =
                        catalog.containsKey(ref) ||
                        ref.startsWith('t:') &&
                            _map(widget.data['aliases'])
                                .containsKey(ref.substring(2));
                    return ReorderableDelayedDragStartListener(
                      key: ValueKey(ref),
                      index: i,
                      child: _panel(
                        c,
                        Column(
                          children: [
                            LibraryRow(
                              title: Text(
                                label(
                                  row,
                                  'alias',
                                  catalog[ref] ?? label(row, 'name'),
                                ),
                              ),
                              subtitle: Text(
                                !valid
                                    ? '来源已删除，请移除后重新选择'
                                    : row['hide'] == true
                                    ? '已隐藏'
                                    : row['pin'] == true
                                    ? '置顶'
                                    : '长按拖动',
                              ),
                              onTap: () => setState(
                                () => detail = detail == ref ? '' : ref,
                              ),
                              trailing: _jump(
                                '移除',
                                () => setState(() => tiles.removeAt(i)),
                              ),
                            ),
                            if (detail == ref)
                              Wrap(
                                spacing: 4,
                                children: [
                                  _jump('改名', () => rename(row)),
                                  for (final e in {
                                    'pin': '置顶',
                                    'hide': '隐藏',
                                    'show': '数量',
                                  }.entries)
                                    prism.Chip(
                                      label: e.value,
                                      selected: row[e.key] == null
                                          ? e.key == 'show'
                                          : row[e.key] == true,
                                      onPressed: () => setState(
                                        () => row[e.key] = row[e.key] == null
                                            ? e.key != 'show'
                                            : row[e.key] != true,
                                      ),
                                    ),
                                  for (int k = 0; k < _icons.length; k++)
                                    _round(
                                      c,
                                      '图标 ${k + 1}',
                                      GlyphIcon(
                                        _icons[k],
                                        color: k == number(row, 'icon')
                                            ? _ink(c).primary
                                            : _ink(c).onSurfaceVariant,
                                      ),
                                      () => setState(() => row['icon'] = k),
                                    ),
                                  if (ref != 'taste') ...[
                                    _OrderMenu(
                                      widget.store,
                                      primaryKinds,
                                      label(row, 'kind'),
                                      (s) => setState(() => row['kind'] = s),
                                    ),
                                    _OrderMenu(
                                      widget.store,
                                      _WorkPageState.orders,
                                      label(row, 'sort', 'saved'),
                                      (s) => setState(() => row['sort'] = s),
                                    ),
                                    _OrderMenu(
                                      widget.store,
                                      {
                                        'dense': '三列',
                                        'grid': '两列',
                                        'list': '列表',
                                      },
                                      label(row, 'layout', 'dense'),
                                      (s) => setState(() => row['layout'] = s),
                                    ),
                                  ],
                                ],
                              ),
                          ],
                        ),
                      ),
                    );
                  },
                ),
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.all(12),
                    child: _search(
                      c,
                      widget.store,
                      '添加标签、已存组合或状态',
                      (v) => setState(() => q = v.trim()),
                    ),
                  ),
                ),
                SliverList.builder(
                  itemCount: choices.length,
                  itemBuilder: (c, i) {
                    final e = choices[i];
                    return LibraryRow(
                      title: Text(e.value),
                      subtitle: Text(
                        e.key.startsWith('g:')
                            ? '智能分组'
                            : e.key.startsWith('t:')
                            ? '作品标签'
                            : '系统入口',
                      ),
                      trailing: _jump(
                        '添加',
                        () => setState(
                          () => tiles.add({
                            'name': e.value,
                            'ref': e.key,
                            'icon': tiles.length % 4,
                          }),
                        ),
                      ),
                    );
                  },
                ),
              ],
              const SliverToBoxAdapter(child: SizedBox(height: 52)),
            ],
          ),
        ),
      ],
    );
  }
}

class _TypeScale extends TextScaler {
  const _TypeScale(this.system, this.factor);
  final TextScaler system;
  final double factor;
  @override
  double scale(double size) => system.scale(size) * factor;
  @override
  double get textScaleFactor => scale(14) / 14;
}

Widget _sized(BuildContext c, RowData prefs, Widget child) {
  final media = MediaQuery.of(c);
  final scale = int.parse(label(prefs, 'typeSize', '100')) / 100;
  final padding = switch (prefs['density']) {
    '紧凑' => 0.0,
    '宽松' => 6.0,
    _ => 2.0,
  };
  return MediaQuery(
    data: media.copyWith(textScaler: _TypeScale(media.textScaler, scale)),
    child: RowSpacing(extra: padding, child: child),
  );
}

class _Readability extends StatefulWidget {
  const _Readability(this.store);
  final Store store;
  @override
  State<_Readability> createState() => _ReadabilityState();
}

class _ReadabilityState extends State<_Readability> {
  late String density = label(widget.store.appearance, 'density', '标准'),
      scale = label(widget.store.appearance, 'typeSize', '100');
  RowData get prefs => {'density': density, 'typeSize': scale};
  @override
  Widget build(BuildContext c) => _sheetPage('字体与密度', [
    _segment(
      c,
      widget.store,
      {
        for (final x in ['紧凑', '标准', '宽松']) x: x,
      },
      density,
      (s) => setState(() => density = s),
    ),
    Wrap(
      spacing: 6,
      children: [
        for (final x in ['90', '95', '100', '105', '110'])
          prism.Chip(
            label: '$x%',
            selected: scale == x,
            onPressed: () => setState(() => scale = x),
          ),
      ],
    ),
    Builder(
      builder: (context) => _sized(
        context,
        {
          ...prefs,
          'typeSize':
              (100 *
                      int.parse(scale) /
                      int.parse(
                        label(widget.store.appearance, 'typeSize', '100'),
                      ))
                  .round()
                  .toString(),
        },
        prism.Card(
          child: Column(
            children: [
              const LibraryRow(
                title: Text('作品与收藏'),
                subtitle: Text('预览 · 保留系统无障碍缩放'),
              ),
              const LibraryRow(
                title: Text('最近下载'),
                subtitle: Text('视频 · 图片 · 实况'),
              ),
            ],
          ),
        ),
      ),
    ),
    Wrap(
      children: [
        _jump(
          '恢复默认',
          () => setState(() {
            density = '标准';
            scale = '100';
          }),
        ),
        _jump('取消', () => Navigator.pop(c)),
        _jump('保存', () async {
          await Store.call('setAppearance', prefs);
          if (!mounted) return;
          await widget.store.restore();
          if (c.mounted) Navigator.pop(c);
        }),
      ],
    ),
  ]);
}
