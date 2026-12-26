part of 'main.dart';

List<Widget> _evidence(
  BuildContext c,
  Store store,
  RowData review,
  void Function(String, int) vote,
) => [
  if (review.isNotEmpty)
    LibraryRow(
      title: Text(label(review, 'scope')),
      subtitle: Text(label(review, 'version')),
    ),
  for (final row in Store.rowList(review['neighbors']))
    LibraryRow(
      title: Text(label(row, 'tag')),
      subtitle: Text(label(row, 'why')),
      trailing: _jump('判断', () => vote(label(row, 'tag'), 1)),
    ),
  for (final r in Store.rowList(review['candidates']))
    _panel(
      c,
      Column(
        children: [
          LibraryRow(
            title: Text('待确认 · ${r['tag']}'),
            subtitle: Text(label(r, 'why', '未计入自动分组')),
          ),
          for (final f in Store.rowList(r['frames']))
            Builder(
              builder: (c) {
                final h = {...f, 'atMs': f['timeMs'], 'frame': f['id']};
                return LibraryRow(
                  leading: SizedBox.square(dimension: 56, child: _frame(h)),
                  title: Text(_point(h)),
                  subtitle: Text(
                    '${f['track'] == 'preview' ? '仅预览 · ' : ''}${f['basis']}',
                  ),
                  onTap: () => _playHit(c, store, h),
                );
              },
            ),
          Wrap(
            children: [
              _jump('确认作品标签', () => vote(label(r, 'tag'), 1)),
              _jump('排除', () => vote(label(r, 'tag'), -1)),
            ],
          ),
        ],
      ),
    ),
];

Future<bool> _checkLibraryLock(BuildContext c,Store store)async{
  Future<bool> locked()async=>_map(await Store.call('previewSettings'))['lock']==true;
  if(await locked())return true;
  if(!c.mounted||!await _confirmCopy(c,store,'先开启应用锁','受限标签与内容分级需要应用锁保护。普通整理不受影响，作品文件不会移动。','前往设置')||!c.mounted)return false;
  await pushLibraryPage<void>(c,PreviewSettings(store));
  return locked();
}

class _ReviewPage extends StatefulWidget {
  const _ReviewPage(this.store);
  final Store store;
  @override
  State<_ReviewPage> createState() => _RulesState();
}

class _RulesState extends State<_ReviewPage> {
  Store get store => widget.store;
  RowData info = {}, settings = {};
  bool technical = false;
  String query = '', filter = '';
  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load() async {
    try {
      final next = _map(await Store.call('ruleInfo'));
      final config = _map(await Store.call('aiSettings'));
      if (mounted)
        setState(() {
          info = next;
          settings = config;
        });
    } on PlatformException catch (e) {
      if (mounted) _report(context, store, e.message ?? '无法读取');
    }
  }

  Future<void> change(String action, Object value, [String key = '']) async {
    if(action=='mature'&&value==true&&(!await _checkLibraryLock(context,store)||!mounted))return;
    final msg = await _ai(action, {'value': value, 'key': key});
    if (!mounted) return;
    if (msg != '已更新') {
      await _report(context, store, msg);
      return;
    }
    store.changes.value = {'groups','ai_hit','learning','policy'};
    load();
  }

  Future<void> edit(RowData r) async {
    final id = label(r, 'id');
    final name = await askText(
      context,
      store,
      '仅修改本机显示名',
      '输入标准名恢复默认',
      label(r, 'display', id),
    );
    if (name != null && mounted) change('display', name == id ? '' : name, id);
  }

  @override
  Widget build(BuildContext c) {
    final all = Store.rowList(info['items']);
    final aliases = _map(info['aliases']);
    final categories = _map(info['categories']);
    bool match(String s) => s.toLowerCase().contains(query);
    final rows = all
        .where(
          (r) =>
              (filter.isEmpty ||
                  r['category'] == filter ||
                  _strings(categories[filter])
                      .any((t) => label(aliases, t, t) == r['id'])) &&
              ([
                    r['tag'],
                    r['id'],
                    r['display'],
                  ].any((v) => match(v?.toString() ?? '')) ||
                  aliases.entries.any(
                    (e) => e.value == r['id'] && match(e.key),
                  )),
        )
        .toList();
    return _sheetPage('标签规则与抽帧', [
      _segment(
        c,
        store,
        {
          for (final v in ['智能', '经济', '均衡', '高精度', '四帧']) v: v,
        },
        label(info, 'profile', '均衡'),
        (v) => change('precision', v),
      ),
      const Text('只影响后续分析。每批最多 6 张，长视频可能分批收费。预览与风格只作建议，受限风格须逐件核实。'),
      Text(label(info, 'profile', '均衡') == '四帧'
          ? '每段视频至多 4 帧。优先保留清晰画面并兼顾时间覆盖与画面差异，重复帧不会补足。照片按实际张数，图集不作为连续动作。'
          : '11 秒视频经济最多 4 帧，均衡 8 帧，高精度 12 帧。智能随片长调整，四帧档固定上限。'),
      _jump('按当前档位估价', () => pushLibraryPage<void>(c, _QuotePage(store))),
      const Text('观察重点 · 优先说明，不放宽证据要求'),
      Wrap(
        spacing: 4,
        children: [
          for (final name in [
            '私人审美',
            '穿搭',
            '表演风格',
            '动作',
            '造型反差',
            '配饰',
            '拍摄方式',
            '场景',
          ])
            prism.Chip(
              label: name,
              selected: _strings(settings['focus']).contains(name),
              onPressed: () => change(
                'focus',
                !_strings(settings['focus']).contains(name),
                name,
              ),
            ),
        ],
      ),
      _jump('存储与应用锁', () async {await pushLibraryPage<void>(c, PreviewSettings(store));if(mounted)load();}),
      for (final e in {'learn': '从人工纠正学习', 'mature': '受限标签与内容分级'}.entries)
        _panel(
          c,
          LibraryRow(
            title: Text(e.value),
            subtitle: Text(
              e.key == 'learn'
                  ? '明确授权的正反例只在手机上使用，不增加请求。'
                  : '开启后可查看受保护的词库。实际复核仍需逐件提供可靠依据。限制展示 仅为手动内容分级，不会移动文件或推断年龄。',
            ),
            trailing: _jump(
              settings[e.key] == true ? '已开' : '关闭',
              () => change(e.key, settings[e.key] != true),
            ),
          ),
        ),
      for (final f in Store.rowList(info['feedback']))
        LibraryRow(
          title: Text('${f['key']} · ${f['positive']}/${f['n']} 接受'),
          trailing: f['adopted'] != 0
              ? _jump('回滚', () => change('rollback', true, label(f, 'key')))
              : f['direction'] == 0
              ? null
              : _jump('采纳排序', () => change('adopt', true, label(f, 'key'))),
        ),
      _jump('清空纠正学习', () async {
        if (await _confirmCopy(
              c,
              store,
              '清除本地学习',
              '清空训练、留验样本、成绩和个人预测。保留作品、标签、人工纠正和私人偏好。',
              '清除',
            ) &&
            mounted)
          change('forget', true);
      }),
      _search(
        c,
        store,
        '标签、别名或显示名',
        (v) => setState(() => query = v.trim().toLowerCase()),
      ),
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: Row(
          children: [
            for (final k in {
              '',
              ...all.map((r) => label(r, 'category')),
              ...categories.keys,
            })
              _jump(
                '${filter == k ? '✓ ' : ''}${k.isEmpty ? '全部' : k}',
                () => setState(() => filter = k),
              ),
          ],
        ),
      ),
      _heading(
        c,
        '${rows.length} 条规则',
        action: filter.isEmpty
            ? null
            : _jump(
                '${rows.any((r) => r['active'] == true) ? '停用' : '启用'}本类',
                () => change(
                  'category',
                  !rows.any((r) => r['active'] == true),
                  filter,
                ),
              ),
      ),
      _jump(
        technical ? '收起技术详情' : '技术详情',
        () => setState(() => technical = !technical),
      ),
      for (final r in rows)
        _panel(
          c,
          LibraryRow(
            title: Text(
              '${label(r, 'display').isEmpty ? r['tag'] : r['display']}${technical ? " · ${r['mode']}" : ""}',
            ),
            subtitle: Text(
              '${r['custom'] == true ? '同名自定义优先 · ' : ''}${technical ? " ${r['source']} · ${info['revision']} · " : ""}${r['category']} · 至少 ${r['minEvidence']} 处\n${r['include']}\n排除 · ${r['exclude']}',
            ),
            onTap: () => edit(r),
            trailing: _jump(
              r['active'] == true ? '启用' : '停用',
              () => change('rule', r['active'] != true, label(r, 'id')),
            ),
          ),
        ),
    ]);
  }
}

class _Trials extends StatefulWidget {
  const _Trials(this.store);
  final Store store;
  @override
  State<_Trials> createState() => _TrialsState();
}

class _TrialsState extends State<_Trials> {
  RowData info = {};
  bool busy = false, both = false;
  Store get store => widget.store;
  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load([String op = 'list', RowData args = const {}]) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      final next = _map(await Store.call('blind', {'op': op, ...args}));
      if (mounted) setState(() => info = next);
    } on PlatformException catch (e) {
      if (mounted) await _report(context, store, e.message ?? '未完成');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> mark(RowData r) async {
    final fields = <String, String>{};
    for (final e in {
      'gold': '确认标签 · 用顿号分隔',
      'unknown': '无法评估的词 · 两侧屏蔽',
      'points': '证据 · 项号 / 时间',
    }.entries) {
      if (!mounted) return;
      final text = await askText(context, store, e.value, '无请填 -');
      if (text == null) return;
      fields[e.key] = text == '-' ? '' : text;
    }
    if (mounted) load('label', {'code': r['code'], ...fields});
  }

  Future<void> run(RowData r) async {
    if (await _confirmCopy(
          context,
          store,
          '单件付费评估 ${r['code']}',
          '只发送此样本的匿名画面，可能分多批收费。重复测试会再次计费，先核对未知账单。仅选有权处理的内容。\n${info['version']}${both ? '\n${info['other']}' : ''}',
          '同意发送',
        ) &&
        mounted) {
      await load('run', {
        'code': r['code'],
        'both': both,
        'version': info['version'],
        'other': info['other'],
      });
    }
  }

  @override
  Widget build(BuildContext c) {
    final rows = Store.rowList(info['rows']);
    final ready = rows.isNotEmpty && rows.every((r) => r['labels'] != null);
    return _sheetPage('盲标与模型评估', [
      const Text('仅在本机按固定种子抽样，按作者和预览相似度去重。先看原件再盲标，全部标完才可逐件授权。未覆盖的标签不代表通过。'),
      if (busy)
        const Text('处理中…')
      else if (rows.isEmpty)
        _primary(c, const Text('建立本机清单'), () async {
          if (await _confirmCopy(
                c,
                store,
                '本机抽样',
                '读取本地标签和已存缩略图，最多选 60 件。不会发送。',
                '建立',
              ) &&
              mounted)
            load('sample');
        }),
      Text(
        '缺口 · ${_map(info['gaps']).entries.map((e) => '${e.key} ${e.value}').join(' / ')}',
      ),
      if (ready)
        _segment(
          c,
          store,
          {false: '当前服务', true: '双服务'},
          both,
          (v) => setState(() => both = v),
        ),
      if (rows.isNotEmpty && !busy)
        Wrap(
          children: [
            _jump('刷新', () => load()),
            _jump('导出匿名 JSONL', () async {
              if (!await _confirmCopy(
                c,
                store,
                '导出评估',
                '包含标准词、证据位置、模型版本及调用统计。请保存至可信位置。',
                '选择位置',
              ))
                return;
              final ok = await Store.call('exportBlind');
              if (c.mounted)
                _report(c, store, ok == true ? '已导出' : '未导出，请检查授权和锁定状态');
            }),
            _jump('清空清单', () async {
              if (await _confirmCopy(
                    c,
                    store,
                    '删除盲标与结果',
                    '不清除用量、原件或正式标签。',
                    '清空',
                  ) &&
                  mounted)
                load('clear');
            }),
          ],
        ),
      for (final r in rows)
        _panel(
          c,
          Column(
            children: [
              LibraryRow(
                leading: _portrait(number(r, 'work')),
                title: Text('${r['code']} · ${r['split']}'),
                subtitle: Text(r['labels'] == null ? '未标注' : '已标注'),
                onTap: () =>
                    _playHit(c, store, {'item': r['open'], 'atMs': -1}),
              ),
              if (!busy)
                Wrap(
                  children: [
                    if (r['done'] != true) _jump('人工标注', () => mark(r)),
                    if (ready) _jump('授权评估', () => run(r)),
                    if (r['done'] == true)
                      _jump(
                        '核对结果',
                        () => _report(
                          c,
                          store,
                          '${r['labels']}\n${r['results']}',
                        ),
                      ),
                  ],
                ),
            ],
          ),
        ),
    ]);
  }
}
