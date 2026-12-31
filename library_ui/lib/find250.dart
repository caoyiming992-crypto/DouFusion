part of 'main.dart';

// A deterministic parser. Unrecognised spans stay visible, never invented as tags.
RowData parseQuery250(String text, RowData catalog, DateTime today) {
  final names = <String, String>{};
  for (final row in Store.rowList(catalog['words'])) {
    if (row['disabled'] == true) continue;
    final key = label(row, 'tag');
    if (key.isEmpty) continue;
    names[key] = key;
    if (label(row, 'name').isNotEmpty) names[label(row, 'name')] = key;
  }
  for (final e in _map(catalog['aliases']).entries) {
    final target = names[e.value];
    if (target != null && e.key.isNotEmpty) names[e.key] = target;
  }
  const media = {
    '实况照片': 'motion',
    '实况': 'motion',
    '照片': 'still',
    '图片': 'still',
    '视频': 'video',
  };
  final tokens = {
    ...names.keys,
    ...media.keys,
    '最近一个月',
    '最近一周',
    '今天',
    '同时满足',
    '排除',
    '不要',
    '不含',
    '不包括',
    '或者',
    '或',
    '任一',
    '同画面',
    '同一画面',
    '同作品',
    '跨图',
    '跨帧',
    '同镜头',
    '下载的',
    '以及',
    '并且',
    '的',
    '和',
    '且',
  }..remove('');
  final order = tokens.toList()..sort((a, b) => b.length.compareTo(a.length));
  final all = <String>{},
      any = <String>{},
      no = <String>{},
      unknown = <String>[];
  final result = <String, Object?>{};
  bool exclude = false, either = false, lastWasRequired = false;
  int at = 0;
  final rest = StringBuffer();
  void flush() {
    if (rest.isNotEmpty) {
      unknown.add(rest.toString());
      rest.clear();
    }
  }

  while (at < text.length) {
    if (' ,，、。;+；\n'.contains(text[at])) {
      flush();
      if (text[at].trim().isNotEmpty) {
        if (exclude || either) unknown.add('条件未写完');
        exclude = either = lastWasRequired = false;
      }
      at++;
      continue;
    }
    final t = order.firstWhere((v) => text.startsWith(v, at), orElse: () => '');
    if (t.isEmpty) {
      rest.write(text[at++]);
      continue;
    }
    flush();
    at += t.length;
    if (media.containsKey(t)) {
      if (result['kind'] != null && result['kind'] != media[t])
        unknown.add(t);
      else
        result['kind'] = media[t];
    } else if (t == '今天' ||
        t.startsWith('最近') && (t == '最近一个月' || t == '最近一周')) {
      final start = DateTime(
        today.year,
        today.month,
        today.day -
            (t == '今天'
                ? 0
                : t == '最近一周'
                ? 6
                : 29),
      );
      result['since'] = start.millisecondsSinceEpoch;
      result['until'] = DateTime(
        today.year,
        today.month,
        today.day + 1,
      ).millisecondsSinceEpoch;
    } else if (const {'排除', '不要', '不含', '不包括'}.contains(t)) {
      exclude = true;
    } else if (const {'或', '或者', '任一'}.contains(t)) {
      if (!exclude && lastWasRequired && all.isNotEmpty) {
        final last = all.last;
        all.remove(last);
        any.add(last);
      }
      either = true;
    } else if (t == '同画面' || t == '同一画面' || t == '同镜头') {
      result['same'] = true;
    } else if (t == '同作品' || t == '跨图' || t == '跨帧') {
      result['same'] = false;
    } else if (names.containsKey(t)) {
      lastWasRequired = !exclude && !either;
      (exclude
              ? no
              : either
              ? any
              : all)
          .add(names[t]!);
      exclude = false;
      either = false;
    }
  }
  flush();
  if (either || exclude) unknown.add('条件未写完');
  return {
    ...result,
    'all': all.toList(),
    'any': any.toList(),
    'no': no.toList(),
    'unknown': unknown,
    'original': text,
  };
}

Future<void> query250(BuildContext c, Store store, String text) async {
  try {
    final catalog = _map(
      await Store.call('catalog231', {'ids': <int>[], 'id': 0}),
    );
    if (!c.mounted) return;
    final caller = c;
    final rule = parseQuery250(text, catalog, DateTime.now());
    await _sheet<void>(
      c,
      store,
      (sheet) => StatefulBuilder(
        builder: (c, update) {
          final unknown = _strings(rule['unknown']);
          final since = number(rule, 'since');
          final filtered =
              since > 0 ||
              rule.containsKey('kind') ||
              ['all', 'any', 'no'].any((k) => _strings(rule[k]).isNotEmpty);
          return SafeArea(
            child: SingleChildScrollView(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  _section('组合检索'),
                  Text(text),
                  if (unknown.isNotEmpty)
                    _caption240(c, '未识别，不参与匹配 · ${unknown.join("、")}'),
                  _strip231([
                    for (final pair in [
                      ('all', '同时满足'),
                      ('any', '任一'),
                      ('no', '排除'),
                    ])
                      _jump('修改${pair.$2}', () async {
                        final next = await _pick241(
                          c,
                          store,
                          _strings(rule[pair.$1]),
                        );
                        if (next == null || !c.mounted) return;
                        update(() {
                          for (final k in ['all', 'any', 'no']) {
                            if (k != pair.$1)
                              _strings(rule[k]).removeWhere(next.contains);
                          }
                          rule[pair.$1] = next.toList();
                        });
                      }),
                    _jump('修改日期', () async {
                      final range = await _dates250(c, store);
                      if (range != null && c.mounted)
                        update(() => rule.addAll(range));
                    }),
                  ]),
                  if (since > 0)
                    _jump(
                      '${date(since)} — ${date(number(rule, "until") - 1)} ×',
                      () => update(() {
                        rule.remove('since');
                        rule.remove('until');
                      }),
                    ),
                  if (rule.containsKey('kind'))
                    _jump(
                      '${primaryKinds[rule["kind"]]} ×',
                      () => update(() => rule.remove('kind')),
                    ),
                  for (final p in [('all', '同时'), ('any', '任一'), ('no', '排除')])
                    Wrap(
                      children: [
                        for (final t in _strings(rule[p.$1]))
                          _jump(
                            '${p.$2} · $t ×',
                            () => update(() => _strings(rule[p.$1]).remove(t)),
                          ),
                      ],
                    ),
                  _strip231([
                    for (final flag in [false, true])
                      prism.Chip(
                        label: flag ? '同画面' : '同作品',
                        selected: (rule['same'] == true) == flag,
                        onPressed: () => update(() => rule['same'] = flag),
                      ),
                  ]),
                  if (filtered)
                    _cta231(c, unknown.isEmpty ? '查看匹配作品' : '仅用已识别条件查找', () {
                      Navigator.pop(sheet);
                      unawaited(
                        _results(
                          caller,
                          store,
                          Map.of(rule)
                            ..remove('unknown')
                            ..remove('original'),
                          options: {'kind': label(rule, 'kind')},
                        ),
                      );
                    })
                  else
                    _caption240(c, '没有可核对的标签，返回后可按原文搜索。'),
                ],
              ),
            ),
          );
        },
      ),
    );
  } on PlatformException catch (e) {
    if (c.mounted) await _report(c, store, e.message ?? '词库暂不可读');
  }
}

Future<void> find250(
  BuildContext c,
  Store store, {
  String tag = '',
  RowData? box,
  String focus = '',
}) => pushLibraryPage<void>(c, _Near250(store, tag, box, focus));

class _Near250 extends StatefulWidget {
  const _Near250(this.store, this.tag, this.box, this.focus);
  final Store store;
  final String tag, focus;
  final RowData? box;
  @override
  State<_Near250> createState() => _Near250State();
}

class _Near250State extends State<_Near250> {
  bool get teaching => widget.tag.isNotEmpty;
  bool busy = false;
  final selected = <int>{}, skip = <int>{};
  late Future<RowData> data = load();
  Future<RowData> load() async => _map(
    await Store.call(teaching ? 'miss250' : 'region250', {
      'tag': widget.tag,
      'focus': widget.focus,
      'box': widget.box,
    }),
  );
  Future<void> decide(List<RowData> rows, int sign) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      final ids = rows.map((r) => number(r, 'id')).toList();
      final result = _map(
        await Store.call('aiAction', {
          'action': 'edit231',
          'changes': {widget.tag: sign},
          'ids': ids,
          'operation': 'near-${DateTime.now().microsecondsSinceEpoch}',
          'origin': '确认建议',
          'checked': {
            for (final r in rows) '${number(r, "id")}': r['revision'],
          },
          'receipt': true,
        }),
      );
      if (!mounted) return;
      final batch = number(result, 'batch');
      if (result['saved'] == true) {
        selected.removeAll(ids);
        skip.addAll(ids);
        widget.store.changes.value = {'learning', 'ai_hit'};
      }
      final undo = await modal<bool>(
        context,
        store: widget.store,
        title: result['saved'] == true ? '已记录' : '未修改',
        message: label(result, 'message'),
        actions: [
          if (batch > 0) dialogAction(context, '撤销', true),
          dialogAction(context, '好'),
        ],
      );
      if (undo == true && mounted) {
        final note = await _ai('undo231', {'key': '$batch'});
        skip.removeAll(ids);
        widget.store.changes.value = {'learning', 'ai_hit'};
        if (mounted) {
          data = load();
          await _report(context, widget.store, note);
        }
      }
    } on PlatformException catch (e) {
      if (mounted) await _report(context, widget.store, e.message ?? '未保存');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext c) => LibraryPage(
    children: [
      _Top(
        teaching ? '找漏标 · ${widget.tag}' : '相似画面 · ${widget.focus}',
        back: true,
      ),
      Expanded(
        child: FutureBuilder<RowData>(
          future: data,
          builder: (c, s) {
            if (s.hasError)
              return ListView(
                padding: const EdgeInsets.all(18),
                children: [
                  Text(
                    s.error is PlatformException
                        ? (s.error as PlatformException).message ?? '暂不可用'
                        : '读取失败',
                  ),
                  _jump('重新查找', () => setState(() => data = load())),
                ],
              );
            if (!s.hasData) return const Center(child: Text('正在比对本机特征…'));
            final result = s.data!;
            final rows = Store.rowList(result['rows'])
                .where((r) => !skip.contains(number(r, 'id')))
                .toList();
            return ListView.builder(
              padding: const EdgeInsets.fromLTRB(14, 6, 14, 32),
              itemCount: rows.length + 1,
              itemBuilder: (c, i) {
                if (i == 0) {
                  final history = _map(result['history']);
                  return Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      _caption240(
                        c,
                        '已检查 ${result["scanned"]} 件 · 可补分析 ${result["pending"]} 件',
                      ),
                      if (teaching)
                        _caption240(
                          c,
                          '本次参考正例 ${result["positive"]} · 反例 ${result["negative"]}',
                        ),
                      if (teaching) ...[
                        _caption240(
                          c,
                          '${result["learning"] == true ? "已允许本机学习" : "学习已关闭，仅修改作品"} · 待提取 ${number(history, "waiting")} · 留验 ${number(history, "held")}${number(history, "stamp") > 0 ? " · " + date(number(history, "stamp")) : ""}',
                        ),
                        _strip231([
                          _jump(
                            '学习记录',
                            () => pushLibraryPage<void>(
                              c,
                              _Tasks231(widget.store, tab: '学习记录'),
                            ),
                          ),
                          _jump(
                            '历史学习',
                            () => pushLibraryPage<void>(
                              c,
                              StudyPage241(widget.store),
                            ),
                          ),
                          if (number(result, 'pending') > 0)
                            _jump(
                              '补分析',
                              () => pushLibraryPage<void>(
                                c,
                                _Plan231(widget.store),
                              ),
                            ),
                        ]),
                      ],
                      if (rows.isEmpty)
                        Text(
                          teaching
                              ? '没有更多候选。可先给一件作品标注并允许本机学习。'
                              : '未找到有对应区域特征的作品',
                        ),
                      if (selected.isNotEmpty)
                        _strip231([
                          for (final p in [(1, '符合'), (-1, '不符合')])
                            _jump(
                              '选中 ${selected.length} 件 · ${p.$2}',
                              () => decide(
                                rows
                                    .where(
                                      (r) => selected.contains(number(r, 'id')),
                                    )
                                    .toList(),
                                p.$1,
                              ),
                            ),
                        ]),
                    ],
                  );
                }
                final r = rows[i - 1], id = number(r, 'id');
                return Padding(
                  padding: const EdgeInsets.only(top: 10),
                  child: prism.Card(
                    child: Column(
                      children: [
                        LibraryRow(
                          title: Text(label(r, 'why')),
                          subtitle: Text(
                            '排序分 ${(r["score"] as num).toStringAsFixed(2)}${number(r, "atMs") < 0 ? "" : " · ${(number(r, "atMs") / 1000).toStringAsFixed(1)} 秒"}',
                          ),
                          leading: SizedBox(
                            width: 68,
                            height: 84,
                            child: _Frame(r, key: ValueKey(id)),
                          ),
                          onTap: () => _playHit(c, widget.store, r),
                        ),
                        if (teaching)
                          _strip231([
                            _jump(
                              selected.contains(id) ? '取消选择' : '多选',
                              () => setState(() {
                                if (!selected.add(id)) selected.remove(id);
                              }),
                            ),
                            _jump('符合', () => decide([r], 1)),
                            _jump('不符合', () => decide([r], -1)),
                            _jump(
                              '跳过',
                              () => setState(() {
                                skip.add(id);
                                selected.remove(id);
                              }),
                            ),
                          ]),
                      ],
                    ),
                  ),
                );
              },
            );
          },
        ),
      ),
    ],
  );
}

Future<void> perf250(BuildContext c, Store s) async {
  try {
    final rows = Store.rowList(await Store.call('perf250'));
    if (!c.mounted) return;
    final times = rows.map((r) => number(r, 'elapsed')).toList()..sort();
    final n = times.length;
    int pct(double p) => times[(p * n).ceil() - 1];
    final export = await _sheet<bool>(
      c,
      s,
      (sheet) => SafeArea(
        child: ListView(
          shrinkWrap: true,
          padding: const EdgeInsets.all(18),
          children: [
            _Top(
              '离线性能',
              actions: [
                _round(
                  sheet,
                  '关闭',
                  const GlyphIcon(Glyphs.close),
                  () => Navigator.pop(sheet),
                ),
              ],
            ),
            if (n == 0)
              const Text('暂无本机记录。开启本机自动分析，保存作品并等分析完成后回到这里。')
            else ...[
              _section('最近 $n 次本机提交'),
              Text('中位数 ${pct(.5)} ms · P95 ${pct(.95)} ms'),
              Text(
                '共 ${rows.fold<int>(0, (a, r) => a + number(r, 'frames'))} 帧 · 含 ${rows.where((r) => number(r, 'attempt') > 1).length} 次续跑',
              ),
              _caption240(sheet, '统计最近一次领取到提交的时间，包含部分完成。未计入排队时间和中断前的耗时。'),
              for (final r in rows.take(5))
                LibraryRow(
                  title: Text("${number(r, 'frames')} 帧"),
                  trailing: Text("${number(r, 'elapsed')} ms"),
                ),
            ],
            _cta231(sheet, '导出脱敏记录', () => Navigator.pop(sheet, true)),
          ],
        ),
      ),
    );
    if (export == true && c.mounted)
      await _exportReport(c, s, {'mode': 'recent'});
  } on PlatformException catch (e) {
    if (c.mounted) await _report(c, s, e.message ?? '读取失败');
  }
}

Future<RowData?> _dates250(BuildContext c, Store store) async {
  final v = await askText(c, store, '下载日期', '2026-01-01 2026-12-31');
  if (v == null || !c.mounted) return null;
  final pair = v.split(RegExp(r'\s+'));
  final d = DateTime.tryParse(pair.first), end = DateTime.tryParse(pair.last);
  if (pair.length != 2 ||
      d == null ||
      end == null ||
      d.isAfter(end) ||
      pair.first != d.toIso8601String().split('T')[0] ||
      pair.last != end.toIso8601String().split('T')[0]) {
    await _report(c, store, '请填写起止日期，中间用空格分开');
    return null;
  }
  return {
    'since': d.millisecondsSinceEpoch,
    'until': DateTime(end.year, end.month, end.day + 1).millisecondsSinceEpoch,
  };
}
