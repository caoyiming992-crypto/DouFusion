part of 'main.dart';

String _money23(Object? value) {
  final n = (value as num?)?.toDouble() ?? 0;
  return n > 0 && n < .000001 ? '<0.000001' : n.toStringAsFixed(n < .1 ? 6 : 3);
}

String _sum23(RowData q) {
  final counts = _map(q['counts']);
  final n = (q['ids'] as List? ?? []).length;
  final unit = q['provider'] == 'DeepSeek' ? '¥' : r'$';
  final avg = ((q['cost'] as num?) ?? 0) / max(1, n);
  final rate = double.tryParse(label(q, 'fx')) ?? 0;
  return [
    '${q["provider"]} · ${q["model"]} · $n 件',
    if (q['valid'] != true) '单价未知，请先设置',
    if (counts.isNotEmpty)
      counts.entries
          .map((e) => '${mediaTypes[e.key] ?? '其他'} ${e.value}')
          .join(' · '),
    '${q["frames"]} 帧 · ${q["calls"]} 次 · 跳过 ${q["skipped"]} 件',
    if(q['valid']==true)...[
      '预计 $unit${_money23(q["cost"])} · 预留上界 $unit${_money23(q["upper"])}',
      if(q['window']!=null)'${q["window"]} · 按当前时段估算，按较高时段预留',
      if (rate > 0 && unit != '¥') '按手设汇率 $rate（${q["fxDate"] ?? ""}）约 ¥${_money23(avg * n * rate)}',
      '每件 $unit${_money23(avg)} · 百件 $unit${_money23(avg * 100)}',
    ],
    '剩余 $unit${_money23(q["available"])} · 按下载时间由新到旧约可分析 ${q["can"]} 件',
    '用量样本 ${q["samples"]} · 同档不足 3 次用初步估算，否则取中位数。以服务商账单为准。',
  ].join('\n');
}

class _QuotePage extends StatefulWidget {
  const _QuotePage(this.store, {this.ids = const []});
  final Store store;
  final List<int> ids;
  @override
  State<_QuotePage> createState() => _QuoteState();
}

class _QuoteState extends State<_QuotePage> {
  Store get store => widget.store;
  bool video = false, exact = false, busy = false, stopped = false;
  int n = 10, serial = 0, finished = 0;
  bool get duel => widget.ids.isNotEmpty;
  final enabled = {'OpenAI': true, 'DeepSeek': true};
  List<RowData> quotes = [];
  String message = '', trial = '';
  RowData stats = {};
  final results = <int, RowData>{};
  @override
  void initState() {
    super.initState();
    if (!duel) load();
  }

  Future<void> load() async {
    final token = ++serial;
    setState(() {
      busy = true;
      quotes = [];
      message = '';
      trial = '';
    });
    try {
      final row = _map(
        await Store.call(duel ? 'duel23' : 'quote23', {
          'offset': n,
          'video': video,
          'exact': exact,
          'ids': widget.ids,
          ...enabled,
        }),
      );
      if (!mounted || serial != token) return;
      quotes = duel ? Store.rowList(row['quotes']) : [row];
      trial = label(row, 'trial');
    } on PlatformException catch (e) {
      message = e.message ?? '本机选帧未完成';
    } finally {
      if (mounted && token == serial) setState(() => busy = false);
    }
  }

  Future<void> submit() async {
    if (busy || quotes.isEmpty) return;
    final ids = (quotes.first['ids'] as List).cast<int>();
    if (ids.isEmpty ||
        quotes.any(
          (q) =>
              q['valid'] != true ||
              number(q, 'can') < ids.length ||
              !listEquals((q['ids'] as List).cast<int>(), ids),
        )) {
      await _report(context, store, '没有可分析作品、可用画面不一致或额度不足。请缩小范围或检查预算。');
      return;
    }
    if (!await _confirmCopy(
          context,
          store,
          duel ? '授权对照 · ${ids.length} 件' : '仅分析这 ${ids.length} 件',
          '仅选择有权分析的作品。将向下列服务直接发送压缩画面、顺序和识别规则，按实际用量收费。不同币种分开结算。\n\n${quotes.map(_sum23).join("\n\n")}',
          '授权并开始',
        ) ||
        !mounted ||
        busy)
      return;
    setState(() {
      busy = true;
      stopped = false;
      message = '';
      stats = {};
      finished = 0;
      results.clear();
    });
    try {
      if (!duel) {
        message = await _ai('history', {
          'ids': ids,
          'provider': quotes.first['provider'],
          'params': quotes.first['params'],
        });
        if (message == '已更新') message = '已提交，不会自动扩展范围。返回队列查看进度。';
      } else {
        for (final id in ids) {
          if (stopped || !mounted) break;
          final row = _map(
            await Store.call('duel23', {
              'ids': [id],
              ...enabled,
              'trial': trial,
              for (final q in quotes) ...{
                '${q["provider"]}Params': q['params'],
                '${q["provider"]}Approval': q['approval'],
                '${q["provider"]}Upper': q['upper'],
              },
            }),
          );
          if (!mounted) break;
          setState(() {
            finished++;
            message = label(row, 'status');
            stats = _map(row['stats']);
            results[id] = _map(_map(row['current'])['results']);
          });
          if (message != '已完成') break;
        }
      }
    } on PlatformException catch (e) {
      message = e.message ?? '已停止，请核对用量';
    } finally {
      if (mounted)
        setState(() {
          busy = false;
          quotes = [];
          trial = '';
        });
    }
  }

  void stop() {
    stopped = true;
    if (trial.isNotEmpty)
      unawaited(Store.call('stop23', {'trial': trial}).then((_) {}));
  }

  @override
  void dispose() {
    if (busy && duel) stop();
    super.dispose();
  }

  @override
  Widget build(BuildContext c) => _sheetPage(duel ? '同帧比较' : '按作品估价', [
    if (!duel) const Text('默认排除已人工标注和训练中的作品。需要补充其他维度，可到作品的智能整理单独授权分析。'),
    if (duel) ...[
      const Text('先在详情标记符合或不符合。只统计双方都成功且有明确判断的标签。个人列复用本次输出，无额外请求。'),
      Wrap(
        children: [
          for (final service in enabled.keys)
            prism.Chip(
              label: service,
              selected: enabled[service]!,
              onPressed: () {
                if (!busy)
                  setState(() {
                    enabled[service] = !enabled[service]!;
                    quotes = [];
                  });
              },
            ),
        ],
      ),
      Wrap(children: [for (final id in widget.ids) _portrait(id)]),
      _jump('仅本机选帧并报价', () {
        if (!busy) load();
      }),
    ] else ...[
      Wrap(
        spacing: 6,
        children: [
          for (final v in [10, 20, 50, 100, 0])
            prism.Chip(
              label: v == 0 ? '全部' : '$v 条',
              selected: n == v,
              onPressed: () {
                if (!busy) {
                  n = v;
                  load();
                }
              },
            ),
          _jump('自定义', () async {
            if (busy) return;
            final x = int.tryParse(await askText(c, store, '条数', '正整数') ?? '');
            if (mounted && x != null && x > 0) {
              n = x;
              load();
            }
          }),
        ],
      ),
      Wrap(
        spacing: 6,
        children: [
          prism.Chip(
            label: video ? '仅视频' : '混合库',
            selected: video,
            onPressed: () {
              if (!busy) {
                video = !video;
                load();
              }
            },
          ),
          prism.Chip(
            label: exact ? '已选帧' : '按本地元数据估算',
            selected: exact,
            onPressed: () {
              if (!busy) {
                exact = !exact;
                load();
              }
            },
          ),
          _jump('重新报价', () {
            if (!busy) load();
          }),
        ],
      ),
      const Text('仅新任务 · 默认试算最近 10 条。点估算模式可切换本机解码，跳过无有效画面的作品。'),
    ],
    for (final q in quotes)
      _panel(c, Text(_sum23(q)), padding: const EdgeInsets.all(14)),
    if (!busy && quotes.isNotEmpty)
      _jump(duel ? '核对上传范围与费用' : '确认范围与预算', submit),
    if (busy)
      LibraryRow(
        title: Text(
          trial.isEmpty ? '正在核对本地素材…' : '已处理 $finished / ${widget.ids.length}',
        ),
        trailing: trial.isEmpty ? null : _jump('停止后续发送', stop),
      ),
    if (message.isNotEmpty) Text(message),
    if (stats.isNotEmpty) ...[
      _heading(c, '配对结果 · 样本有限，不自动切换'),
      for (final e in stats.entries)
        LibraryRow(
          title: Text(e.key),
          subtitle: Text(label(_map(e.value), 'summary')),
          onTap: () => _report(
            c,
            store,
            _map(_map(e.value)['terms']).entries
                .map((x) => '${x.key}  ${x.value}')
                .join('\n'),
          ),
        ),
      _jump('复制匿名统计', () async {
        await Clipboard.setData(
          ClipboardData(
            text: stats.entries
                .map((e) => '${e.key}\n${label(_map(e.value), "summary")}')
                .join('\n'),
          ),
        );
      }),
      for (final pair in results.entries)
        for (final side in pair.value.entries)
          LibraryRow(
            leading: _portrait(pair.key),
            title: Text(side.key.split('/').first),
            subtitle: Text(_strings(_map(side.value)['personal']).join(' · ')),
            onTap: () => _inspect(c, store, [pair.key]),
          ),
    ],
  ]);
}

class _Learning extends StatefulWidget {
  const _Learning(this.store);
  final Store store;
  @override
  State<_Learning> createState() => _LearningState();
}

class _LearningState extends State<_Learning> {
  RowData data = {};
  Store get store => widget.store;
  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load() async {
    final x = _map(await Store.call('local23'));
    if (mounted) setState(() => data = x);
  }

  Future<void> change(String action, Object value, [String key = '']) async {
    final msg = await _ai(action, {'key': key, 'value': value});
    if (!mounted) return;
    await load();
    if (mounted && msg != '已更新') await _report(context, store, msg);
  }

  List<Widget> history(BuildContext c, RowData h) {
    final state = label(h, 'state', '未启动'), auto = h['automatic'] == true;
    return [
      studyLink(c,store),
      _strip231([_jump('学习记录',()=>pushLibraryPage<void>(c,_Tasks231(store,tab:'学习记录'))),
        if(number(h,'held')>0)_jump('转为学习 · ${number(h,"held")} 件',()async{
          if(await _confirmCopy(c,store,'转为学习示例？','保留标注，作废这些作品的独立验证成绩。请先开启从标注学习。','转换')&&mounted)await change('convert231',true);
        })]),
      LibraryRow(
        title: Text('教 AI 这样标 · ${number(h, "remaining")} 件待标'),
        subtitle: const Text('资源页多选作品即可开始。保存标签和参与学习可以分开。'),
        trailing: number(h, 'remaining') > 0
            ? _jump('继续', () async {
                await pushLibraryPage<void>(c, _Training23(store));
                if (mounted) await load();
              })
            : null,
      ),
      LibraryRow(
        title: const Text('自动更新历史分类'),
        subtitle: const Text('本地免费 · 不改原始识别及人工决定'),
        trailing: _jump(auto ? '已开启' : '已关闭', () async {
          if (auto ||
              await _confirmCopy(
                c,
                store,
                '允许更新历史分类？',
                '将对已保存作品提取和保存本机特征。以后纠正、撤销、调整规则会重新计算建议，只有已验证并开启的词可自动加入或移出分组。可暂停或撤销最近一批。',
                '开启',
              ))
            await change('reclass', !auto);
        }),
      ),
      Text(
        '本地特征 ${number(h, "profiles")} 件 · $state\n检查 ${number(h, "checked")} 次 · 新增 ${number(h, "added")} 词 · 移除 ${number(h, "removed")} 词 · 未变 ${number(h, "same")} · 跳过 ${number(h, "skipped")} ${label(h, "error")}',
      ),
      Wrap(
        children: [
          if (state == '暂停' || state == '运行')
            _jump(
              state == '暂停' ? '恢复' : '暂停',
              () => change('continueLocal', state == '暂停'),
            )
          else
            _jump('免费重分类', () async {
              if (await _confirmCopy(
                c,
                store,
                '在手机上重新分类？',
                '只提取缺失的本机特征，预览不全的作品会跳过，不调用云端。',
                '开始',
              ))
                await change('rescan', true);
            }),
          _jump('刷新进度', load),
          _jump('估算其余作品费用', () => pushLibraryPage<void>(c, _Plan231(store))),
        ],
      ),
    ];
  }

  @override
  Widget build(BuildContext c) => _sheetPage('我的审美', [
    const Text('只在手机上使用画面和你明确给出的正反例。收藏与观看不参与内容判断。'),
    ...history(c, _map(data['history'])),
    for (final e in {'learn': '纠正时允许学习', 'personal': '使用本地预测'}.entries)
      LibraryRow(
        title: Text(e.value),
        subtitle: Text(e.key == 'learn' ? '暂停不会删除已学示例' : '关闭会撤下自动标签，保留手动决定和示例'),
        trailing: _jump(
          data[e.key] == true ? '已开启' : '已关闭',
          () => change(e.key, data[e.key] != true),
        ),
      ),
    _jump('新建私人词', () async {
      final tag = await askText(c, store, '私人风格词', '仅在本机使用，勿用于推断年龄或身体特征');
      if (tag != null && mounted) await change('privateWord', true, tag);
    }),
    const Text(
      '先到作品添加示例。3 条相似正例可建议，至少 10 条独立预测阳性、精确率达到 90% 且另有负例验证后，才可逐词启用自动分组。',
    ),
    for (final row in Store.rowList(data['checks'])) ...[
      LibraryRow(
        title: Text(label(row, 'tag')),
        subtitle: Text(
          '独立验证 ${row["n"]} 条 · 猜对 ${row["good"]}/${row["predicted"]} · 负例 ${row["negative"]} · 漏标 ${row["missed"]}\n${row["pass"] == true ? "允许自动应用" : "未达门槛 · 仅建议"}',
        ),
        trailing: row['pass'] == true || row['auto'] == true
            ? _jump(
                row['auto'] == true ? '撤下自动' : '自动应用',
                () =>
                    change('applyTag', row['auto'] != true, label(row, 'tag')),
              )
            : null,
      ),
      _jump('建议阈值 ${row["threshold"]}', () async {
        final n = int.tryParse(
          await askText(c, store, '分值百分比', '10 至 90，变更后独立验证需重新积累') ?? '',
        );
        if (mounted && n != null && n >= 10 && n <= 90)
          await change('threshold', n, label(row, 'tag'));
      }),
    ],
    for (final r in Store.rowList(data['stats']))
      LibraryRow(
        title: Text('${r["tag"]} · ${r["scene"]}'),
        subtitle: Text(
          '${r["positive"]} 正例 · ${number(r, "n") - number(r, "positive")} 反例',
        ),
      ),
    _jump('撤销最近一批重算', () => change('undoBatch', true)),
    _jump('清空学习', () async {
      if (await _confirmCopy(c, store, '清空本机示例和预测？', '将清空训练、留验样本、成绩和个人预测。手动标签、收藏和原件保持不变。', '清空') &&
          mounted)
        await change('forget', true);
    }),
  ]);
}
