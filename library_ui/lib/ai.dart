part of 'main.dart';

RowData _map(Object? data) =>
    Map<String, Object?>.from(data as Map? ?? const {});
String _price(Object? n) => (n as num? ?? 0).toStringAsFixed(7);

Future<String> _ai(String action, [RowData args = const {}]) async {
  try {
    return await Store.call('aiAction', {'action': action, ...args}) as String;
  } on PlatformException catch (e) {
    return e.message ?? '操作未完成';
  }
}

Future<void> _report(BuildContext c, Store s, String text) => modal<void>(
  c,
  store: s,
  title: '智能分析',
  content: SingleChildScrollView(child: Text(text)),
);

class AiPage extends StatefulWidget {
  const AiPage(this.store, {super.key, this.onBack, this.panel = ''});
  final VoidCallback? onBack;
  final String panel;
  final Store store;
  @override
  State<AiPage> createState() => _AiPageState();
}

class _AiPageState extends State<AiPage> {
  RowData data = {};
  bool ratesOpen = false, billsOpen = false;
  Timer? repaint;
  int loadId = 0;
  void progress() {
    if (widget.panel != '历史作品分析' ||
        repaint != null ||
        !store.changes.value.any(
          (e) => {'ai_state', 'availability', 'download_tasks'}.contains(e),
        ))
      return;
    repaint = Timer(const Duration(milliseconds: 700), () {
      repaint = null;
      if (mounted && !busy && ModalRoute.of(context)?.isCurrent == true)
        refresh();
    });
  }

  @override
  void dispose() {
    repaint?.cancel();
    store.changes.removeListener(progress);
    super.dispose();
  }

  bool busy = false;
  String get provider => label(data, 'provider');
  Store get store => widget.store;
  @override
  void initState() {
    super.initState();
    store.changes.addListener(progress);
    refresh();
  }

  Future<void> refresh() async {
    final request = ++loadId;
    try {
      final row = _map(
        await Store.call('aiSettings', {'queue': widget.panel == '历史作品分析'}),
      );
      if (mounted && request == loadId) setState(() => data = row);
    } on PlatformException catch (e) {
      if (mounted) await _report(context, store, e.message ?? '读取失败');
    }
  }

  Future<void> post(String action, [RowData params = const {}]) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      final message = await _ai(action, {'provider': provider, ...params});
      await refresh();
      if (mounted && message != '已更新') await _report(context, store, message);
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> configure(String key, Object value) async {
    if (value == true && ['auto', 'enabled'].contains(key)) {
      if (!await _confirmCopy(
        context,
        store,
        key == 'auto' ? '自动分析新下载？' : '开启 $provider？',
        '仅处理你有权分析的作品。将按需直传压缩图片、视频帧、帧序和词典，不发送原文件或账号。云端可能留存，按用量收费。历史作品需单独开启。',
        '同意',
      ))
        return;
    }
    await post('config', {'key': key, 'value': value});
  }

  Future<void> editKey() async {
    String secret = '';
    final save = await modal<bool>(
      context,
      store: store,
      title: '$provider 个人密钥',
      content: prism.TextField(
        autofocus: true,
        obscureText: true,
        enableInteractiveSelection: true,
        decoration: const prism.InputDecoration(hintText: 'API Key'),
        onChanged: (v) => secret = v,
      ),
      actions: [
        dialogAction(context, '取消'),
        dialogAction(context, '加密保存', true),
      ],
    );
    if (save == true && secret.trim().isNotEmpty)
      await post('secret', {'value': secret.trim()});
    secret = '';
  }

  Widget link(String title, VoidCallback tap, [String? sub]) => LibraryRow(
    title: Text(title),
    subtitle: sub == null ? null : Text(sub),
    trailing: const GlyphIcon(Glyphs.chevronForward),
    onTap: tap,
  );
  Widget confirm(String action, String title, String text, [String? sub]) =>
      link(title, () async {
        if (await _confirmCopy(context, store, title, text, '继续'))
          await post(action);
      }, sub);
  Widget edit(String key, String title) => link(title, () async {
    final v = await askText(context, store, title, '输入新值', '${data[key]}');
    if (v != null) await configure(key, v);
  }, '${data[key]}');
  Widget toggle(String key, String title) {
    void change(bool v) {
      if(key=='duo231'){post(key,{'value':v});}else{configure(key,v);}
    }
    return LibraryRow(
      title: Text(title),
      trailing: store.effects('switch')
          ? prism.Switch(
              semanticLabel: title,
              value: data[key] == true,
              onChanged: change,
            )
          : LibraryStaticSwitch(value: data[key] == true, onChanged: change),
    );
  }

  Widget section(String title, List<Widget> rows) => Column(
    crossAxisAlignment: CrossAxisAlignment.stretch,
    children: [
      _section(title),
      prism.Card(
        padding: EdgeInsets.zero,
        child: Column(children: rows),
      ),
    ],
  );
  Future<void> open(String panel) async {
    await pushLibraryPage<void>(context, AiPage(store, panel: panel));
    if (mounted) await refresh();
  }

  static const _retention={'off':'关闭','once':'只留下一次','keep':'保留最近的回答'};
  Future<void> retention()async{
    final choice=await _sheet<String>(context,store,(c)=>ListView(padding:const EdgeInsets.all(16),children:[
      _Top('保留 AI 原文',actions:[_round(c,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(c))]),
      const Text('仅在本机加密保存云端最终回答。默认关闭，不存推理过程和请求图片。原文可能包含敏感描述。'),
      const SizedBox(height:10),
      _panel(c,Column(children:[
        for(final e in _retention.entries)
          LibraryRow(title:Text(e.value),subtitle:Text(switch(e.key){
            'off'=>'停止保留，已有回答仍按期限清理',
            'once'=>'仅下一次作品请求，失败也会消耗次数',
            _=>'至多 7 天或 50 MiB，先到先清理'
          }),trailing:label(data,'rawMode','off')==e.key?const GlyphIcon(Glyphs.check):null,onTap:()=>Navigator.pop(c,e.key))
      ])),
      LibraryRow(title:const Text('清除所有原文'),subtitle:Text('已占用 ${fileSize(number(data,'rawBytes'))} · 保留账目、作品和标签'),
        onTap:()=>Navigator.pop(c,'delete')),
    ]));
    if(!mounted || choice==null)return;
    if(choice=='delete'&&!await _confirmCopy(context,store,'清除所有回答原文？','将同时清除两家服务的回答正文，清除后不可恢复。','清除'))return;
    if(mounted)await post('rawMode',{'value':choice});
  }
  Widget overview(BuildContext c, String unit) {
    final models={'SigLIP 2 · 通用画面':data['device']==true,'Marqo FashionCLIP · 穿搭':data['outfit']==true,'SegFormer B0 · 衣物区域':data['segment']==true};
    final amount = (_map(data['monthly'])['amount'] as num? ?? 0).toDouble();
    final limit = (data['month'] as num? ?? 0).toDouble();
    String money(double n) =>
        n > 0 && n < .01 ? '<${unit}0.01' : '$unit${n.toStringAsFixed(2)}';
    Widget item(String title, String detail, {VoidCallback? tap}) => _touch(
      Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16),
        child: Row(
          children: [
            Text(title, style: prism.AppTextStyle.body.of(c, emphasized: true)),
            const SizedBox(width: 10),
            Expanded(
              child: Align(
                alignment: Alignment.centerRight,
                child: _one(
                  detail,
                  style: prism.AppTextStyle.subheadline
                      .of(c)
                      .copyWith(color: _ink(c).onSurfaceVariant),
                ),
              ),
            ),
            const GlyphIcon(Glyphs.chevronForward, size: 16),
          ],
        ),
      ),
      tap ?? () => open(title),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _heading(c,'手机离线整理'),
        _panel(c,Column(children:[
          item('本地视觉模型', models.values.every((v)=>v)?'三项已内置':'检查安装包',
            tap:()=>_sheet<void>(c,store,(sheet)=>ListView(padding:const EdgeInsets.all(16),children:[
              _Top('本地视觉模型',actions:[_round(sheet,'关闭',const GlyphIcon(Glyphs.close),()=>Navigator.pop(sheet))]),
              for(final e in models.entries)
                LibraryRow(title:Text(e.key),subtitle:Text(e.value?'已随安装包提供':'未找到匹配的模型文件')),
              Text('离线处理 · 已提取 ${number(data,"deviceCount")} 件特征。组件就绪仅说明资源已安装，实际依据请到作品查看。不会推断年龄和私密分级。'),
              const SizedBox(height:10),_caption240(c,label(data,'pipeline')),
            ]))),
          item('新下载自动打标签',data['active']==true?_modeLabel(label(data,'mode'),provider):'已关闭',
            tap:()async{await _chooseMode(c,store,data,fromSettings:true);if(mounted)await refresh();}),
          item('跟随词库识别标题',data['title231']==true?'已开启 · 关闭会移除标题依据':'关闭 · 支持别名、自建词和话题',tap:()=>post('title231',{'value':data['title231']!=true})),
          if (data['title231']==true) item('整理已有标题','不发网 · 不计作同画面证据',tap:()=>post('titlesHistory',{})),
          item('分析历史作品','范围与报价',tap:()=>pushLibraryPage<void>(c,_Plan231(store))),
          item('AI 任务中心','进度与记录',tap:()=>pushLibraryPage<void>(c,_Tasks231(store))),
          item('智能分组与标签','我的词库与分组',tap:()async{await _center(c,store);if(mounted)await refresh();}),
        ])),
        _heading(c,'可选云端服务'),
        _panel(
          c,
          Column(
            children: [
              toggle('enabled', '授权当前云服务'),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 12),
                child: _segment(
                  c,
                  store,
                  {'OpenAI': 'OpenAI', 'DeepSeek': 'DeepSeek'},
                  provider,
                  (v) {
                    if (v != provider) post('switch', {'value': v});
                  },
                ),
              ),
              item('当前模型', label(data, 'model')),
              item('API 密钥', data['hasKey'] == true ? '••••••••' : '未配置'),
              item(
                '测试连接',
                busy ? '处理中…' : label(data, 'connection', '未测试'),
                tap: () => post('models'),
              ),
            ],
          ),
          padding: const EdgeInsets.symmetric(vertical: 5),
        ),
        _heading(c, '自动整理'),
        _panel(
          c,
          Column(
            children: [
              if(provider=='DeepSeek') ...[
                toggle('duo231','仅云任务也做本机对照'),
                const Padding(padding:EdgeInsets.fromLTRB(16,0,16,8),child:Text('用于普通 DeepSeek 请求的附加对照，不会额外发送。双路自动分析独立保存结果，不依赖此开关。')),
              ],
              item('保留 AI 原文',_retention[label(data,'rawMode')]??'关闭',tap:retention),
              item(
                '我的审美',
                data['learn'] == true ? '允许学习' : '学习暂停',
                tap: () async {
                  await pushLibraryPage<void>(c, _Learning(store));
                  await refresh();
                },
              ),
              item(
                '比较两个模型',
                '选择作品',
                tap: () => pushLibraryPage<void>(
                  c,
                  WorkPage(store: store, nested: true, select: true),
                ),
              ),

              item('历史作品分析', '待分析 ${number(data, "remaining")} 件'),
            ],
          ),
        ),
        _heading(c, '用量与预算'),
        _panel(
          c,
          Column(
            children: [
              item(
                '本月预估',
                '${money(amount)} / ${money(limit)}',
                tap: () => open('用量与预算'),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 10),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(8),
                  child: ColoredBox(
                    color: _ink(c).primary.withValues(alpha: .10),
                    child: Align(
                      alignment: Alignment.centerLeft,
                      child: FractionallySizedBox(
                        widthFactor: limit <= 0
                            ? 0
                            : (amount / limit).clamp(0, 1),
                        child: ColoredBox(
                          color: _ink(c).primary,
                          child: const SizedBox(height: 7),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
              item('今日预估',money((_map(data['today'])['amount'] as num? ?? 0).toDouble()),tap:()=>open('用量与预算')),
              item('本月可用预算',money(max(0.0,limit-amount)),tap:()=>open('用量与预算')),
              item('待核账','${number(_map(data['monthly']),'unknown')} 笔',tap:()=>open('用量与预算')),
              item('高级设置', ''),
            ],
          ),
        ),
        const SizedBox(height: 12),
        _panel(c, item('数据管理', '')),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    final ds = provider == 'DeepSeek', currency = ds ? '¥' : r'$';
    final panel = widget.panel;
    final stats = Store.rowList(data['status'])
        .map((r) => '${_states[r["status"]] ?? r["status"]} ${r["n"]}')
        .join(' · ');
    final url = ds ? 'https://api.deepseek.com' : 'https://api.openai.com/v1';
    return LibraryPage(
      children: [
        _Top(
          panel.isEmpty ? 'AI 智能分析' : panel,
          back: true,
          onBack: widget.onBack,
          actions: [
            if (panel.isNotEmpty)
              prism.TextButton(
                onPressed: refresh,
                child: Text(busy ? '处理中…' : '刷新'),
              ),
          ],
        ),
        Expanded(
          child: AbsorbPointer(
            absorbing: busy,
            child: ListView(
              padding: EdgeInsets.fromLTRB(14, 4, 14, panel.isEmpty ? 115 : 45),
              children: data.isEmpty
                  ? [const Text('正在读取本机设置…')]
                  : [
                      if (panel.isEmpty) overview(context, currency),
                      if (panel == 'API 密钥')
                        section(url, [
                          link(
                            data['hasKey'] == true
                                ? '密钥 •••••••• · 替换'
                                : '填写个人 API Key',
                            editKey,
                            '仅在本机加密保存。Root、注入或设备失陷可能泄露密钥。替换后需重新开启云端并为旧队列重新报价。',
                          ),
                          if (data['hasKey'] == true)
                            confirm(
                              'secret',
                              '清除本服务密钥',
                              '将关闭当前服务的分析，保留已有标签和用量。',
                            ),
                        ]),
                      if (panel == '当前模型')
                        section(provider, [
                          if (ds) ...[
                            const LibraryRow(
                              title: Text('deepseek-flash'),
                              subtitle: Text('V4.1-Flash-1214 · 服务版本可更新'),
                            ),
                          ] else ...[
                            Padding(
                              padding: const EdgeInsets.all(12),
                              child: Wrap(
                                spacing: 6,
                                runSpacing: 6,
                                children: [
                                  for (final m in [
                                    'gpt-6-luna',
                                    'gpt-6.1-terra',
                                    'gpt-6.2-sol',
                                    'gpt-6.3-astra',
                                  ])
                                    prism.Chip(
                                      label: m,
                                      selected: data['model'] == m,
                                      onPressed: () => configure('model', m),
                                    ),
                                ],
                              ),
                            ),
                            edit('model', '视觉模型 ID · 自定义需设单价'),
                          ],
                        ]),
                      if (panel == '历史作品分析')
                        section('队列与历史作品', [
                          LibraryRow(
                            title: Text(stats.isEmpty ? '当前没有任务' : stats),
                            subtitle: Text(
                              [
                                label(data, 'progress'),
                                label(data, 'reason'),
                                if (data.containsKey('spent'))
                                  '今日含预留 ${_money23(data["spent"])} · 每件均费 ${_money23(data["avg"])} ${provider == "DeepSeek" ? "元" : "美元"}',
                                if (data.containsKey('estimate'))
                                  '当前配置剩余估价 ${_money23(data["estimate"])} · ${number(data, "estimateFrames")} 帧',
                                if (number(data, 'waiting') > 0)
                                  number(data, 'seconds') > 0
                                      ? '约需 ${number(data, "seconds")} 秒，不含排队'
                                      : '耗时暂无样本',
                              ].where((x) => x.isNotEmpty).join('\n'),
                            ),
                          ),
                          link('选择条数与报价', () async {
                            await pushLibraryPage<void>(
                              context,
                              _Plan231(store),
                            );
                            await refresh();
                          }, '查看本次可选范围和实际数量'),
                          toggle('paused', '暂停任务'),
                          link(
                            '本地复核旧标签',
                            () => post('audit'),
                            '撤下明确矛盾的模型依据，保留人工标签和原始报告，不联网',
                          ),
                          if (number(data, 'undoAudit') > 0)
                            link(
                              '撤销上次本地复核',
                              () => post('undoAudit'),
                              '仅恢复仍对应原作品的依据，不覆盖后来的手动修改',
                            ),
                          link(
                            '重试明确失败的任务',
                            () => post('retry'),
                            '不会重发被拒绝或结果未知的请求。',
                          ),
                          confirm('cancel', '取消当前服务的队列', '已发出的调用仍可能计费。'),
                        ]),
                      if (panel == '数据管理')
                        section('本地数据', [
                          link('编辑标签、判据与别名', () async {
                            await pushLibraryPage<void>(
                              context,
                              _Words(store, _map(data['words']),data['mature']==true),
                            );
                            await refresh();
                          }),
                          confirm(
                            'clear',
                            '清除两家 AI 结果',
                            '关闭两家服务并移除云分析、原文和对照结果。保留本机分析、人工修正、用量、原件与收藏。',
                          ),
                        ]),

                      if (panel == '用量与预算')
                        section('用量与预算 · $currency', [
                          for(final span in const {'today':'今日','monthly':'本月'}.entries)
                            LibraryRow(title:Text('${span.value}预估 $currency${_price(_map(data[span.key])['amount'])}'),
                              subtitle:Text('可用 $currency${_price(max(0.0,(data[span.key=='today'?'day':'month'] as num? ?? 0)-(_map(data[span.key])['amount'] as num? ?? 0)))} · 待核 ${number(_map(data[span.key]),'unknown')} 笔')),
                          link(billsOpen ? '收起账目与用量明细' : '账目与用量明细',
                            () => setState(() => billsOpen = !billsOpen),
                            '预占已计入预计支出，服务商账单为准'),
                          LibraryDisclosure(
                            store:store,
                            open:billsOpen,
                            builder:(_)=>Column(children:[
                              for (final e in const {
                                'today': '今日',
                                'monthly': '本月',
                                'total': '累计',
                              }.entries)
                                usage(e.value, _map(data[e.key]), currency),
                              for (final e in Store.rowList(data['recentCost']))
                                LibraryRow(
                                  title: Text(
                                    '预计 $currency${_money23(e["estimate"])} · ${e["pending"] == 1 ? "预占" : "结算估算"} $currency${_money23(e["amount"])}',
                                  ),
                                  subtitle:Text(_billDetail(e)),
                                ),
                              _jump('复制用量明细', () async {
                                final lines=[
                                  '${data["provider"]} · $currency · 按用量估算',
                                  for(final key in ['today','monthly','total'])
                                    '$key ${_map(data[key])}',
                                  for(final r in Store.rowList(data['recentCost']))
                                    '${_billDetail(r)}\n预计 ${r["estimate"]} · ${r["pending"]==1?"预占":"结算估算"} ${r["amount"]}',
                                ];
                                await Clipboard.setData(ClipboardData(text:lines.join('\n')));
                                if(mounted) await _report(context,store,'用量明细已复制');
                              }),
                            ]),
                          ),
                          link(
                            '按件试算',
                            () => pushLibraryPage<void>(
                              context,
                              _Plan231(store),
                            ),
                            '未分析 ${data["remaining"]} 件',
                          ),
                          edit('single', '单次上限'),
                          edit('batch', '每批上限'),
                          if (!ds) edit('fx', '美元兑人民币 · 手动汇率'),
                          edit('day', '每日上限'),
                          edit('month', '每月上限'),
                          const LibraryRow(
                            title: Text('按 usage 估算，非账单'),
                            subtitle: Text(
                              '未知结果保留预占，包含在预计支出内。设为 0 停止新推理。请同时在服务商控制台限制费用。',
                            ),
                          ),
                        ]),

                      if (panel == '高级设置') ...[
                        section('识别与复核', [
                          link('标签规则与抽帧', () async {
                            await pushLibraryPage<void>(
                              context,
                              _ReviewPage(store),
                            );
                            refresh();
                          }, label(data, 'precision')),
                          link(
                            '识别评估 · 高级',
                            () =>
                                pushLibraryPage<void>(context, _Trials(store)),
                            '本地清单 · 按件授权',
                          ),
                          link(
                            '私人偏好',
                            () => pushLibraryPage<void>(
                              context,
                              _Personal(store, options: true),
                            ),
                            '仅在本机统计 · 独立清空',
                          ),
                        ]),
                        section(url, [
                          if (ds) toggle('thinking', '思考模式'),
                          toggle('observe241', '单项画面观察 · 1 至 4 帧'),
                          if(data['observe241']==true)
                            LibraryRow(title: Text('按可见衣物、场景和连续动作分析'), subtitle: Text('可在抽帧档位选择「四帧」。只对已授权的单项生效，观察提示可能增加费用。同批多项、超过 4 帧或仅预览仍按原协议，不追加请求。')),
                          link(
                            '测试连接与模型列表',
                            () => post('models'),
                            label(data, 'connection'),
                          ),
                          confirm(
                            'test',
                            '几何图识别测试',
                            '本次预留 $currency${_money23(data["demoCost"])}，可能产生费用。仅发送几何图。模型列表不能证明视觉权限。',
                            label(data, 'demoStatus', '尚未测试几何图'),
                          ),
                          edit('timeout', '请求超时 · 秒'),
                        ]),

                        section('自动整理', [
                          toggle('background', '允许后台执行'),
                          toggle('fromPreview', '原件不可用时允许上传预览补充分析'),
                          toggle('mobile', '允许计费网络'),
                          toggle('charging', '历史批量仅充电时执行'),
                          toggle('unmetered', '历史批量仅非计费网络'),
                          toggle('wifi', '历史批量仅 Wi-Fi'),
                          if (ds) toggle('idle', '历史批量仅空闲时段'),
                          const LibraryRow(
                            title: Text('任务绑定提交时的服务和模型'),
                            subtitle: Text(
                              '切换后不会转交其他服务。原队列切回对应服务和模型后继续。低电、过热、下载活跃时让行。',
                            ),
                          ),
                        ]),
                        const SizedBox(height: 12),
                        prism.Card(
                          padding: EdgeInsets.zero,
                          child: link(
                            ratesOpen ? '收起单价' : '查看与更新单价',
                            () => setState(() => ratesOpen = !ratesOpen),
                          ),
                        ),
                        LibraryDisclosure(
                          store: store,
                          open: ratesOpen,
                          builder: (_) => section('每百万 Token 单价 · $currency', [
                            if (ds)
                              LibraryRow(
                                title: Text(
                                  data['peak'] == true ? '当前高峰' : '当前空闲',
                                ),
                                subtitle: const Text(
                                  '北京时间周一至五 09–12、14–18 点为高峰，假日除外。日历覆盖 2026–2027。',
                                ),
                              ),
                            edit('inRate', ds ? '高峰输入 · 未命中' : '输入 · 未命中'),
                            edit('cacheRate', ds ? '高峰输入 · 命中' : '输入 · 命中'),
                            edit('outRate', ds ? '高峰输出' : '输出'),
                            if (ds) ...[
                              edit('idleInRate', '空闲输入 · 未命中'),
                              edit('idleCacheRate', '空闲输入 · 命中'),
                              edit('idleOutRate', '空闲输出'),
                            ],
                          ]),
                        ),
                      ],
                    ],
            ),
          ),
        ),
      ],
    );
  }

  String _billDetail(RowData row) => [
    label(row,'price'),
    '输入 ${number(row,"input")}（缓存 ${number(row,"cached")}） · 输出 ${number(row,"output")}',
    label(row,'request'),
  ].join('\n');

  Widget usage(String title, RowData v, String currency) => LibraryRow(
    title: Text(
      '$title · ${v["tokens"]} Token · 结算估算 $currency${_price(v["paid"] ?? (v["amount"] as num? ?? 0) - (v["held"] as num? ?? 0))}',
    ),
    subtitle: Text(
      '命中 ${v["cached"]} · 未命中 ${v["missed"]} · 待核 ${v["unknown"]} 笔 $currency${_price(v["held"])}',
    ),
  );
}

Widget _glassBar(BuildContext c, Store s, Widget child) {
  final track = Padding(padding: const EdgeInsets.all(4), child: child);
  return s.glass == null
      ? track
      : prism.LiquidGlass(
          style: prism.LiquidGlassStyle.pill(prism.Theme.of(c).colorScheme),
          child: track,
        );
}

class _Words extends StatefulWidget {
  const _Words(this.store, this.data,this.review);
  final bool review;
  final Store store;
  final RowData data;
  @override
  State<_Words> createState() => _WordsState();
}

class _WordsState extends State<_Words> {
  Future<void> edit(
    String group, [
    String? key,
    String? initial,
    bool remove = false,
  ]) async {
    final name =
        key ?? await askText(context, widget.store, '新增$group', '词条名称');
    if (name == null || !mounted) return;
    final v = remove
        ? ''
        : await askText(
            context,
            widget.store,
            name,
            group == '别名' ? '已有标签名' : '画面判据',
            initial ?? '',
          );
    if (v == null) return;
    if (remove || group == '别名') {
      final impact = _map(await Store.call('wordImpact', {'key': name}));
      if (!mounted ||
          !await _confirmCopy(
            context,
            widget.store,
            remove ? '删除词条？' : '确认别名关联？',
            '当前原词关联 ${impact["works"]} 件作品和 ${impact["rules"]} 个分组。合并会迁移引用且无法自动拆分。删除不会移除作品标签，被引用的规则需先修改。',
            '确认',
          ))
        return;
    }
    final result = await _ai('word', {'group': group, 'key': name, 'value': v});
    if (!mounted) return;
    if (result != '已更新') return _report(context, widget.store, result);
    widget.store.changes.value = {'groups'};
    final data = _map(await Store.call('aiSettings'));
    if (mounted) setState(() => widget.data.addAll(_map(data['words'])));
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      const Header('标签词典', back: true),
      Expanded(
        child: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            const Text('修改判据后，新分析生效。普通识别和私密复核分开管理。'),
            if(!widget.review)_jump('受限标签与内容分级',()async{
              await pushLibraryPage<void>(context,_ReviewPage(widget.store));
              if(context.mounted)Navigator.pop(context);
            }),
            for (final g in ['自定义', '别名', '风格', if(widget.review)'受限风格']) ...[
              _section(
                g,
                action: prism.TextButton(
                  onPressed: () => edit(g),
                  child: const Text('添加'),
                ),
              ),
              prism.Card(
                child: Column(
                  children: [
                    for (final e in _map(widget.data[g]).entries)
                      LibraryRow(
                        title: Text(e.key),
                        subtitle: Text('${e.value}'),
                        onTap: () => edit(g, e.key, '${e.value}'),
                        trailing: g == '别名' || g == '自定义'
                            ? prism.TextButton(
                                onPressed: () => edit(g, e.key, null, true),
                                child: const Text('删除'),
                              )
                            : null,
                      ),
                    if (_map(widget.data[g]).isEmpty) const Text('暂无词条'),
                  ],
                ),
              ),
            ],
            for (final e in widget.data.entries)
              if (e.value is List) ...[
                _section(e.key),
                Text((e.value as List).join(' · ')),
              ],
          ],
        ),
      ),
    ],
  );
}

String _point(RowData hit) {
  final ms = number(hit, 'atMs'), sec = ms ~/ 1000;
  final time = ms < 0
      ? '静态'
      : '约 ${sec ~/ 60}:${(sec % 60).toString().padLeft(2, "0")}';
  return '第 ${number(hit, "slot") + 1} 项 · $time';
}

Future<void> _playHit(
  BuildContext c,
  Store store,
  RowData hit, {
  bool start = false,
  RowData? fallback,
}) async {
  try {
    if (await Store.call('preview', {
          'id': hit['item'],
          if (hit['whole'] == true) 'whole':true else 'seekMs': start ? 0 : hit['atMs'],
        }) ==
        true)
      return;
  } on PlatformException {
    /* Show local recovery guidance. */
  }
  if (c.mounted && fallback != null) {
    openLocalWork(c, store, fallback);
    return;
  }
  if (c.mounted) await _report(c, store, '该画面已无法读取，请在本地详情中重新关联原件。');
}

class _Frame extends StatefulWidget {
  const _Frame(this.hit, {super.key,this.onDisplayed});
  final VoidCallback? onDisplayed;
  final RowData hit;
  @override
  State<_Frame> createState() => _FrameState();
}

class _FrameState extends State<_Frame> {
  late final bytes = Store.channel.invokeMethod<Uint8List>('aiFrame', {
    'id': widget.hit['item'],
    'atMs': widget.hit['atMs'],
    if(widget.onDisplayed!=null)'practice':true,
  });
  @override
  Widget build(BuildContext c) => FutureBuilder<Uint8List?>(
    future: bytes,
    builder: (c, s) => s.hasData
        ? Image.memory(s.data!, fit: BoxFit.contain,
            frameBuilder: _onDisplay(widget.onDisplayed),
            errorBuilder: (_,_,_)=>const Center(child:Text('无法读取')))
        : Center(
            child: Text(
              s.connectionState == ConnectionState.done ? '无法读取' : '读取中…',
            ),
          ),
  );
}

Widget _frame(RowData h) =>
    _Frame(h, key: ValueKey((h['item'], h['atMs'], h['frame'])));

void _inspect(BuildContext c, Store store, List<int> ids) =>
    pushLibraryPage<void>(c, _AiDetail(store, ids));

class _AiDetail extends StatefulWidget {
  const _AiDetail(this.store, this.ids);
  final Store store;
  final List<int> ids;
  @override
  State<_AiDetail> createState() => _AiDetailState();
}

class _AiDetailState extends State<_AiDetail> {
  Store get store => widget.store;
  List<int> get ids => widget.ids;
  final expanded = <String>{};
  @override
  void initState(){
    super.initState();
    store.changes.addListener(changed);
  }
  void changed(){
    if(ids.length==1&&store.changes.value.any(const {'learning','ai_hit','ai_state'}.contains))reload();
  }
  @override
  void dispose(){
    store.changes.removeListener(changed);
    super.dispose();
  }
  late Future<RowData> detail = load();
  Future<RowData> load() async => ids.length == 1
      ? _map(await Store.call('aiDetail', {'id': ids.first}))
      : {};
  bool busy = false;
  void reload() => setState(() {
    detail = load();
  });
  Future<void> run(String action, [RowData args = const {}]) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      final msg = await _ai(action, {'ids': ids, ...args});
      if (!mounted) return;
      reload();
      if (msg != '已更新' && msg != '已更新人工标记') await _report(context, store, msg);
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> manage(String action) async {
    final data = _map(await Store.call('aiSettings'));
    if (!mounted) return;
    if (action == 'compare') {
      await pushLibraryPage<void>(context, _QuotePage(store, ids: ids));
      return;
    }
    if(action=='adult'){
      if(!await _checkLibraryLock(context,store)||!mounted)return;
      if(data['mature']!=true){
        await pushLibraryPage<void>(context,_ReviewPage(store));
        if(!mounted||_map(await Store.call('aiSettings'))['mature']!=true||!mounted)return;
      }
      final source=await modal<String>(
        context,store:store,title:'可靠的成年依据',
        content:const Text('仅复核已可靠确认全部人物为成年人的作品。外貌、衣着和 限制展示 分级不构成证明。混龄或无法确认请取消。'),
        actions:[
          dialogAction(context,'取消'),
          dialogAction(context,'官方资料','official'),
          dialogAction(context,'本人确知','personal'),
        ]);
      if(source!=null&&mounted)await run(action,{'value':true,'key':source});
      return;
    }
    final explanation = switch (action) {
      'high' =>
        '使用 ${data['provider']} · ${data['model']}，发送所选作品的压缩画面，最多 48 帧，每批最多 6 帧。单批预估 ${data['provider'] == 'DeepSeek' ? '¥' : 'USD '}${_price(data['reserve'])}，多批分别计费。只发送获准作品。',
      'ignore' => '停止所选任务，清除机器结果，保留人工标记和原件。',
      'skipUncertain' => '所选作品将停止识别和学习，移除已有机器结果与特征，保留人工标记、原件和账目。已发送请求仍可能计费。',
      _ =>
        '使用 ${data["provider"]} · ${data["model"]} 发送所选作品压缩画面，可能重复计费。请先核对未知账单，仅选获准内容。',
    };
    if (await _confirmCopy(
          context,
          store,
          '已选 ${ids.length} 件',
          explanation,
          '确认',
        ) &&
        mounted) {
      await run(action,{'provider':data['provider'],'value':true});
    }
  }

  Future<void> correct(String label, int value) async {
    final name = await askText(context, store, label, '单个标签名');
    if (name != null && mounted) await vote(name.trim(), value);
  }

  Future<void> correctTag(String tag)async{
    final action=await _sheet<String>(context,store,(sheet)=>SafeArea(
      child:ListView(shrinkWrap:true,padding:const EdgeInsets.all(16),children:[
        _section(tag),
        for(final op in ['正确','排除','替换','找漏标','更多'])
          LibraryRow(title:Text(op),onTap:()=>Navigator.pop(sheet,op)),
      ])));
    if(!mounted||action==null)return;
    if(action=='找漏标')return find250(context,store,tag:tag);
    if(action=='替换'){
      await _edit231(context,store,ids,replace:tag);
      if(mounted)reload();
    }else if(action=='更多'){
      final option=await _sheet<String>(context,store,(sheet)=>SafeArea(
        child:ListView(shrinkWrap:true,padding:const EdgeInsets.all(16),children:[
          _section(tag),
          for(final op in ['仅本条 · 符合','仅本条 · 不符合',if(ids.length==1)...['独立验证 · 符合','独立验证 · 不符合']])
            LibraryRow(title:Text(op),onTap:()=>Navigator.pop(sheet,op)),
        ])));
      if(option==null||!mounted)return;
      await vote(tag,option.endsWith('不符合')?-1:1,
        once:option.startsWith('仅本条'),verify:option.startsWith('独立验证'));
    }else{
      await vote(tag,action=='正确'?1:-1);
    }
  }
  Future<void> vote(String tag,int value,{bool once=false,bool verify=false})async{
    if(tag.isEmpty||busy)return;
    if(value==0)return run('manual',{'key':tag,'value':0,'teach':false});
    setState(()=>busy=true);
    try{
      final teach=once?false:await _learn250(context,store);
      if(teach==null||!mounted)return;
      final result=_map(await Store.call('aiAction',{
        'action':'edit231','ids':ids,'changes':{tag:value},
        'operation':'correct-${DateTime.now().microsecondsSinceEpoch}',
        'origin':'作品纠正','teach':teach,'verify':verify,'receipt':true,
      }));
      if(!mounted)return;
      if(result['saved']==true)store.changes.value={'learning','ai_hit'};
      await _receipt250(context,store,result);
      if(mounted&&ids.length>1)reload();
    }on PlatformException catch(e){
      if(mounted)await _report(context,store,e.message??'保存失败');
    }finally{if(mounted)setState(()=>busy=false);}
  }

  Future<void> similar(String focus) async {
    final result = _map(await Store.call('matches240', {
      'id': ids.first,
      'focus': focus,
    }));
    final list = (result['ids'] as List).cast<int>();
    final note = [
      result['basis'],
      if (result['pending'] != 0) '已比对 ${result['indexed']} 件，${result['pending']} 件缺少可比特征。可到历史分析补本机特征，静态图没有连续动作。',
      if (result['interrupted'] == true) '正在下载，已查 ${result['indexed']} 件',
    ].join(' · ');
    if (!mounted) return;
    if (list.isEmpty) {
      await _report(context, store, '未找到足够相似的本地画面。\n$note');
      return;
    }
    await pushLibraryPage<void>(
      context,
      _sheetPage('$focus · 相似作品', [
        LibraryRow(title: Text(note)),
        for (final id in list)
          LibraryRow(
            leading: _portrait(id),
            title: const Text('查看相似作品'),
            subtitle: Text('$focus · 本机匹配'),
            onTap: () => pushLibraryPage<void>(
              context,
              LocalWorkPage(store: store, work: {'id': id}),
            ),
          ),
      ]),
    );
  }

  Future<void> recalc() async {
    final local = _map(await Store.call('local23'));
    final args = {'ids': ids, 'revision': local['revision']};
    final msg = await Store.call('recalc23', args) as String;
    if (!mounted) return;
    if (!msg.startsWith('预览')) {
      await _report(context, store, msg);
      return;
    }
    if (await _confirmCopy(context, store, '本机重算 · 不上传', msg, '应用') &&
        mounted) {
      final result =
          await Store.call('recalc23', {...args, 'apply': true}) as String;
      if (mounted) {
        reload();
        await _report(context, store, result);
      }
    }
  }

  @override
  Widget build(BuildContext c) => LibraryPage(
    children: [
      Header(
        '标签与纠正',
        back: true,
        actions: [
          prism.TextButton(
            onPressed: reload,
            child: Text(busy ? '处理中…' : '刷新'),
          ),
        ],
      ),
      Expanded(
        child: AbsorbPointer(
          absorbing: busy,
          child: FutureBuilder<RowData>(
            future: detail,
            builder: (c, s) {
              final data = s.data ?? {},
                  state = _map(data['state']),
                  hits = Store.rowList(data['hits']),
                  calls = Store.rowList(data['calls']);
              final grouped = <String, List<RowData>>{};
              for (final h in hits) {
                (grouped[label(h, 'tag')] ??= []).add(h);
              }
              final frames = grouped.values.toList();
              return ListView.builder(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 30),
                itemCount: frames.length + 1,
                itemBuilder: (c, i) {
                  if (i == 0)
                    return Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        _section(
                          ids.length == 1
                              ? label(
                                  state,
                                  'status',
                                  s.hasError
                                      ? '无法读取'
                                      : s.hasData
                                      ? '尚未分析'
                                      : '读取中…',
                                )
                              : '已选 ${ids.length} 件',
                        ),
                        if(_strings(data['first']).isNotEmpty)
                          _caption240(c,'继续分析中 · ${_strings(data['first']).join("、")}'),
                        _strip231([
  _jump('编辑标签',()async{await _edit231(c,store,ids);if(mounted)reload();}),
  _jump('本机分析',()=>pushLibraryPage<void>(c,_Plan231(store,ids:ids))),
  if(ids.length==1)_jump('原回答和判定',()=>pushLibraryPage<void>(c,_Replies231(store,ids.first))),
  _jump('高级验证',()async{if(await _confirmCopy(c,store,'仅作独立验证？','保留原标注，验证集不参与学习。','加入验证')&&mounted){final msg=await _ai('enroll',{'ids':ids,'value':true});if(!c.mounted)return;
      if(msg!='已加入')await _report(c,store,msg);
      if(c.mounted&&msg.startsWith('已加入')&&!msg.startsWith('已加入 0 件'))await pushLibraryPage<void>(c,_Training23(store));}}),
  if(ids.length==1)_jump('私密分级',()async{
    final marked=hits.any((r)=>r['tag']=='限制展示'&&r['manual']==1);
    if(!marked&&(!await _checkLibraryLock(c,store)||!c.mounted))return;
    if(await _confirmCopy(c,store,marked?'解除私密分级？':'标记 限制展示 私密作品？','仅手动分级，不证明年龄。需要先开启媒体库锁；标记后不参与云端分析、普通推荐和学习。',marked?'解除':'标记')&&mounted)await run('manual',{'key':'限制展示','value':marked?0:1});
  }),
]),
                        for (final issue in Store.rowList(data['issues'])) ...[
                          LibraryRow(
                            title: Text(
                              '${issue["stage"]} · ${issue["reason"]}',
                            ),
                            subtitle: Text(
                              '#${issue["task"]} · ${issue["provider"]} · ${issue["model"]} · ${issue["code"]}\n${DateTime.fromMillisecondsSinceEpoch(number(issue, "stamp"))} · 已保留 ${issue["finished"]} 项 · ${issue["billing"]}\n${issue["scope"]} · ${issue["advice"]}',
                            ),
                          ),
                          if (issue['selected'] == 1 && ![
                                '已取消',
                                '模型拒绝',
                                '请求结果未知，请核账后手动重试',
                                '分析中',
                                '待分析',
                                '提取中',
                              ].contains(issue['taskStatus']) &&
                              issue['billing'] != '待核账' && issue['scope'] != '不自动重发' && !const ['响应格式不符','输出截断','信息不足','已结算待复核'].contains(issue['taskStatus']))
                            _jump('重试未完成部分', () async {
                              if (await _confirmCopy(
                                    c,
                                    store,
                                    '重试剩余任务？',
                                    '已成功的批次会复用，其余请求可能计费。请确认仍使用原服务商和模型。',
                                    '继续',
                                  ) &&
                                  mounted)
                                await run('retry');
                            }),
                        ],
                        Wrap(
                          spacing: 6,
                          children: [
                            _jump('我的审美', () async {
                              await pushLibraryPage<void>(c, _Learning(store));
                              if (mounted) reload();
                            }),
                            _jump('本机重算', recalc),
                            if (ids.length == 1)
                              for (final focus in ['综合', '动作', '穿搭'])
                                _jump('相似 · $focus', () => similar(focus)),
                          ],
                        ),
                        for (final tag in _strings(data['visible']))
                          LibraryRow(
                            title: GestureDetector(
                              behavior: HitTestBehavior.opaque,
                              onLongPress:()=>correctTag(tag),
                              child:Padding(padding:const EdgeInsets.symmetric(vertical:8),child:Text(tag)),
                            ),
                            subtitle: Text(
                              hits.any(
                                    (h) => h['tag'] == tag && h['manual'] == 1,
                                  )
                                  ? '我的标记'
                                  : hits.any(
                                      (h) =>
                                          h['tag'] == tag &&
                                          h['frame'] == 'work:personal',
                                    )
                                  ? '本地自动 · 可撤销'
                                  : '画面确认',
                            ),
                            trailing: Wrap(
                              children: [
                                _jump('符合', () => vote(tag, 1)),
                                _jump('不符', () => vote(tag, -1)),
                              ],
                            ),
                            onTap: () => _results(c, store, {
                              'all': [tag],
                              'name': tag,
                            }),
                          ),
                        if (state.isNotEmpty)
                          LibraryRow(
                            title: Text(label(state, 'summary', switch (state['status']) {
                              '响应格式不符' => '本次回包无法解析，未保存描述。请核对用量，不会自动重发。',
                              '信息不足' => '没有可确认的画面依据，未自动重试。',
                              '输出截断' => '服务输出未完成，已停止重发。',
                              '完成' => '已完成，未附文字描述',
                              _ => label(state, 'status', '尚未分析'),
                            })),
                            subtitle: Text(
                              '${state["provider"]} · ${state["target"]} · ${number(data, "source") >= 2 ? "已确认成年" : "普通范围"}',
                            ),
                          ),
                        prism.Card(
                          child: Wrap(
                            spacing: 6,
                            children: [
                              for (final e in const {
                                '添加标签': 1,
                                '排除标签': -1,
                                '撤销修正': 0,
                              }.entries)
                                prism.TextButton(
                                  onPressed: () => correct(e.key, e.value),
                                  child: Text(e.key),
                                ),
                              prism.TextButton(
                                onPressed: () => manage('ignore'),
                                child: const Text('忽略'),
                              ),
                              if (number(data, 'source') < 0)
                                const Text('已跳过 · 年龄不确定')
                              else
                                prism.TextButton(
                                  onPressed: () => manage('skipUncertain'),
                                  child: const Text('年龄不确定，跳过'),
                                ),
                              if (number(data, 'source') >= 2)
                                prism.TextButton(
                                  onPressed: () =>
                                      run('adult', {'value': false}),
                                  child: const Text('恢复普通范围'),
                                )
                              else if (number(data, 'source') == 0)
                                prism.TextButton(
                                  onPressed: ids.length == 1
                                      ? () => manage('adult')
                                      : null,
                                  child: const Text('确认成年范围'),
                                ),
                              prism.TextButton(
                                onPressed: () =>
                                    pushLibraryPage<void>(c, AiPage(store)),
                                child: const Text('选择服务与模型'),
                              ),
                              prism.TextButton(
                                onPressed: () => manage('redo'),
                                child: const Text('分析或重新分析'),
                              ),
                              if (ids.length <= 30)
                                prism.TextButton(
                                  onPressed: () => manage('compare'),
                                  child: const Text('比较两个模型'),
                                ),
                            ],
                          ),
                        ),
                        if (ids.length == 1) ...[
                          Wrap(
                            children: [
                              _jump('撤销上次纠正', () => run('undo')),
                              _jump('高精度复核', () => manage('high')),
                            ],
                          ),
                          ..._evidence(c, store, _map(data['review']), vote),
                        ],
                        if (calls.isNotEmpty)
                          LibraryRow(
                            title: const Text('最近调用'),
                            subtitle: Text(
                              calls
                                  .take(3)
                                  .map(
                                    (r) =>
                                        '${date(number(r, "stamp"))} · ${r["provider"]} · ${r["model"]} · ${r["tokens"]} Token · ${r["pending"] == 1 ? "待核" : "估算"} ${r["provider"] == "DeepSeek" ? "¥" : r"$"}${_price(r["amount"])}',
                                  )
                                  .join('\n'),
                            ),
                          ),
                        if (hits.isNotEmpty) ...[_section('画面依据')],
                      ],
                    );
                  final rows = frames[i - 1],
                      h = rows.first,
                      manual = h['frame'] == '*',
                      unanchored =
                          manual || label(h, 'frame').startsWith('work:');
                  return Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: prism.Card(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          LibraryRow(
                            title: Text('${h["tag"]} · ${rows.length} 条依据'),
                            onTap: () => setState(() {
                              if (!expanded.add(h['tag'] as String))
                                expanded.remove(h['tag']);
                            }),
                            trailing: Text(
                              expanded.contains(h['tag']) ? '收起' : '展开',
                            ),
                            subtitle: Text(
                              unanchored
                                  ? label(h, 'basis')
                                  : label(h, 'frame').startsWith('seq:')
                                  ? '序列 · 仅作品级'
                                  : '按素材与帧定位',
                            ),
                          ),
                          if (expanded.contains(h['tag'])) ...[
                            if (!unanchored)
                              Text(
                                rows
                                    .map((r) => label(r, 'basis'))
                                    .toSet()
                                    .join('\n'),
                              ),
                            for (final r in rows)
                              LibraryRow(
                                leading:
                                    number(r, 'manual') == 0 &&
                                        !label(r, 'frame').startsWith('work:')
                                    ? SizedBox.square(
                                        dimension: 54,
                                        child: _frame(r),
                                      )
                                    : null,
                                title: Text(
                                  number(r, 'manual') < 0
                                      ? '已排除'
                                      : number(r, 'manual') > 0
                                      ? '我的标记'
                                      : label(r, 'frame').startsWith('work:')
                                      ? (label(r,'frame')=='work:title'?'作者标题提及 · 非画面证据':'本机建议')
                                      : _point(r),
                                ),

                                onTap:
                                    number(r, 'manual') != 0 ||
                                        label(r, 'frame').startsWith('work:')
                                    ? null
                                    : () => _playHit(c, store, r),
                                trailing: number(r, 'atMs') < 0
                                    ? null
                                    : _jump(
                                        '片段与保存',
                                        () =>pushLibraryPage<void>(c,RegionPage241(store,ids.first,
                                          player:{'item':r['item'],'seekMs':r['atMs']})),
                                      ),
                              ),
                          ],
                        ],
                      ),
                    ),
                  );
                },
              );
            },
          ),
        ),
      ),
    ],
  );
}
