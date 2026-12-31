part of 'main.dart';

class _LinkRequest {
  static int _sequence = 0;
  final int id = ++_sequence;
  final Stopwatch watch;
  late final Future<RowData?> result;

  _LinkRequest(String link, [Stopwatch? started])
    : watch = started ?? (Stopwatch()..start()) {
    result = Store.channel.invokeMapMethod<String, Object?>('resolveWorkLink', {
      'link': link,
      'request': id,
    });
    // A malformed link may fail before the route mounts its FutureBuilder.
    result.ignore();
  }
}

class LinkWorkPage extends StatefulWidget {
  const LinkWorkPage._(this.store, this.link, this.initial);
  final Store store;
  final String link;
  final _LinkRequest initial;

  static Future<void> open(
    BuildContext context,
    Store store,
    String link, [
    Stopwatch? watch,
  ]) => pushLibraryPage<void>(
    context,
    LinkWorkPage._(store, link, _LinkRequest(link, watch)),
  );

  @override
  State<LinkWorkPage> createState() => _LinkWorkPageState();
}

class _LinkWorkPageState extends State<LinkWorkPage> {
  late var request = widget.initial;
  bool sending = false;
  bool accepted = false;
  bool reported = false;

  Future<void> reportToNative(String command, RowData arguments) async {
    try {
      await Store.call(command, arguments);
    } on PlatformException {
      // The activity can close before a queued message is handled.
    }
  }

  @override
  void dispose() {
    unawaited(reportToNative('cancelWorkLink', {'request': request.id}));
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      Header('解析作品链接', back: true),
      Expanded(
        child: FutureBuilder<RowData?>(
          future: request.result,
          builder: (context, snapshot) {
            if (snapshot.hasError)
              return Center(
                child: SingleChildScrollView(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        snapshot.error is PlatformException
                            ? (snapshot.error as PlatformException).message ??
                                  '解析失败'
                            : '解析失败',
                      ),
                      prism.TextButton(
                        onPressed: () => setState(() {
                          reported = false;
                          request = _LinkRequest(widget.link);
                        }),
                        child: const Text('重试'),
                      ),
                      prism.TextButton(
                        onPressed: () =>
                            action(context, 'openLink', {'link': widget.link}),
                        child: const Text('打开完整解析'),
                      ),
                    ],
                  ),
                ),
              );
            final data = snapshot.data;
            if (data == null)
              return const Center(child: prism.ActivityIndicator());
            if (!reported) {
              reported = true;
              final id = request.id;
              WidgetsBinding.instance.addPostFrameCallback((_) {
                if (!mounted || request.id != id) return;
                request.watch.stop();
                unawaited(
                  reportToNative('workLinkRendered', {
                    'ms': request.watch.elapsedMilliseconds,
                  }),
                );
              });
            }
            return ListView(
              padding: const EdgeInsets.all(16),
              children: [
                if (data['advanced'] == true)
                  prism.Card(
                    child: LibraryRow(
                      title: const Text('在完整解析中浏览合集或博主作品'),
                      trailing: const GlyphIcon(Glyphs.chevronForward),
                      onTap: () =>
                          action(context, 'openLink', {'link': widget.link}),
                    ),
                  )
                else ...[
                  prism.Card(
                    child: LibraryRow(
                      title: Text(
                        label(data, 'title', '未命名作品'),
                        style: prism.AppTextStyle.body.of(
                          context,
                          emphasized: true,
                        ),
                      ),
                      subtitle: Text(
                        [
                          label(data, 'author'),
                          label(data, 'kind'),
                        ].where((e) => e.isNotEmpty).join('  ·  '),
                      ),
                    ),
                  ),
                  const SizedBox(height: 12),
                  prism.FilledButton(
                    onPressed: sending || accepted ? null : () => submit(data),
                    child: Text(
                      accepted
                          ? '已加入下载队列'
                          : sending
                          ? '正在提交'
                          : '保存作品',
                    ),
                  ),
                ],
              ],
            );
          },
        ),
      ),
    ],
  );

  Future<void> submit(RowData data) async {
    setState(() => sending = true);
    try {
      final added = await Store.call('saveWorkLink', {'key': data['key']});
      if (!mounted) return;
      setState(() => accepted = added == true);
      if (!accepted)
        await modal<void>(
          context,
          store: widget.store,
          title: '未添加新任务',
          message: '作品可能已在队列中，请在下载队列查看。',
          actions: [dialogAction(context, '关闭')],
        );
    } on PlatformException catch (error) {
      if (mounted)
        await modal<void>(
          context,
          store: widget.store,
          title: '提交失败',
          message: error.message ?? '无法提交作品',
          actions: [dialogAction(context, '关闭')],
        );
    } finally {
      if (mounted) setState(() => sending = false);
    }
  }
}

class DownloadQueuePage extends StatefulWidget {
  const DownloadQueuePage({required this.store, super.key,this.failed=false});
 final bool failed;
  final Store store;

  @override
  State<DownloadQueuePage> createState() => _DownloadQueuePageState();
}

class _DownloadQueuePageState extends State<DownloadQueuePage> {
  static const statuses = {
    '': '全部',
    'QUEUED': '排队中',
    'DOWNLOADING': '下载中',
    'FAILED': '失败',
    'COMPLETED': '已完成',
  };
  late String status = widget.failed?'FAILED':'';
  late final feed = PageFeed(
    widget.store,
    'queue',
    350,
    (tables) => tables.contains('download_tasks'),
    filter: () => {'status': status},
  );
  late final AppLifecycleListener _lifecycle;

  @override
  void initState() {
    super.initState();
    unawaited(Store.call('queueVisibility', {'visible': true}));
    _lifecycle = AppLifecycleListener(
      onPause: () => feed.setVisible(false),
      onResume: () {
        // Intermediate progress is not persisted while nobody views the queue.
        if (feed.visible) return;
        if (feed.rows.any(
          (row) => row['status'] == 'DOWNLOADING' || row['status'] == 'QUEUED',
        )) {
          feed.dirty = true;
        }
        feed.setVisible(true);
      },
    );
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    unawaited(Store.call('queueVisibility', {'visible': false}));
    feed.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      Header(
        '下载队列',
        back: true,
        actions: [
        prism.IconButton(tooltip:'解析链接',onPressed:()=>Dashboard(store:widget.store,show:(_){}).submitLink(context),icon:const GlyphIcon(AppGlyphs.link)),
          MenuButton(
            store: widget.store,
            label: statuses[status],
            items: [
              for (final entry in statuses.entries)
                prism.PopupMenuItem(
                  label: entry.value,
                  checked: status == entry.key,
                  onPressed: () {
                    if (status == entry.key) return;
                    setState(() => status = entry.key);
                    feed.resetView();
                  },
                ),
            ],
          ),
        ],
      ),
      _LibraryFeed(
        feed: feed,
        empty: status.isEmpty ? '暂无下载任务' : '没有${statuses[status]}的任务',
        tile: (context, i) {
          final row = feed.rows[i];
          final state = label(row, 'status');
          final error = label(row, 'error');
          final author = label(row, 'author');
          final saved = number(row, 'saved');
          final colors = prism.Theme.of(context).colorScheme;
          final note = prism.AppTextStyle.footnote
              .of(context)
              .copyWith(color: colors.onSurfaceVariant);
          return prism.Card(
            key: ValueKey(row['task'] ?? i),
            padding: EdgeInsets.zero,
            child: LibraryRow(
              title: Text(
                label(row, 'title', '未命名下载'),
                maxLines: 2,
                overflow: TextOverflow.ellipsis,
                style: prism.AppTextStyle.callout.of(context, emphasized: true),
              ),
              subtitle: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  if (author.isNotEmpty || saved > 0)
                    Text(
                      [
                        if (author.isNotEmpty) author,
                        if (saved > 0) date(saved),
                      ].join('  ·  '),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: note,
                    ),
                  const SizedBox(height: 4),
                  Text(
                    '${statuses[state] ?? state} · ${number(row, 'progress')}%',
                    style: note.copyWith(
                      color: state == 'FAILED'
                          ? colors.error
                          : colors.onSurface,
                    ),
                  ),
                  if (state == 'FAILED' && error.isNotEmpty)
                    Text(
                      error,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: note,
                    ),
                ],
              ),
              onTap: () => taskDetail(context, row),
              trailing: const GlyphIcon(Glyphs.chevronForward),
            ),
          );
        },
      ),
    ],
  );
  Future<void> taskDetail(BuildContext context, RowData row) async {
    final store = widget.store;
    final state = label(row, 'status');
    final failure = label(row, 'error');
    final target = {
      'task': row['task'],
      'saved': row['saved'],
      'status': state,
      'retries': row['retries'],
    };
    final retry = await modal<bool>(
      context,
      store: store,
      title: label(row, 'title', '下载详情'),
      message: [
        '${statuses[state] ?? state} · ${number(row, 'progress')}%',
        label(row, 'author'),
        date(number(row, 'saved')),
        if (failure.isNotEmpty) failure,
      ].where((text) => text.isNotEmpty).join('\n'),
      actions: [
        dialogAction(context, '关闭'),
        dialogAction(
          context,
          state == 'COMPLETED' || state == 'FAILED' ? '移除任务记录' : '取消下载',
          false,
        ),
        if (state == 'FAILED') dialogAction(context, '重试', true),
      ],
    );
    if (retry != null && context.mounted) {
      await action(context, 'queueAction', {...target, 'retry': retry});
      if (mounted) feed.reload(preserve: true);
    }
  }
}

const _copyNotice =
    '会额外占用与原件相当的空间。移入私密相册后，打开 DouFusion 仍能直接查看副本，不受相册密码保护。卸载应用或清除数据会删除副本。';

Future<bool> _confirmCopy(
  BuildContext context,
  Store store,
  String title,
  String message,
  String ok,
) async =>
    await modal<bool>(
      context,
      store: store,
      title: title,
      message: message,
      actions: [dialogAction(context, '取消'), dialogAction(context, ok, true)],
    ) ==
    true;

Future<void> _runCopy(
  BuildContext context,
  Store store,
  String command,
  RowData args,
) async {
  String? message;
  try {
    message = await Store.call(command, args) as String?;
  } on PlatformException catch (error) {
    if (context.mounted)
      await modal<void>(
        context,
        store: store,
        title: '未能完成',
        message: error.message ?? '请检查文件与可用空间',
      );
    return;
  }
  if (message == null || !context.mounted) return;
  Store.thumbCache.clear();
  await modal<void>(
    context,
    store: store,
    title: '应用内原件',
    message: message.trim(),
  );
}

class SavedOriginalsPage extends StatefulWidget {
  const SavedOriginalsPage({required this.store, super.key});
  final Store store;

  @override
  State<SavedOriginalsPage> createState() => _SavedOriginalsPageState();
}

class _SavedOriginalsPageState extends State<SavedOriginalsPage> {
  late final feed = PageFeed(widget.store, 'savedOriginals', 360, (_) => false);

  @override
  void dispose() {
    feed.dispose();
    unawaited(Store.call('closeOriginals'));
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      Header('已保留原件', back: true),
      _LibraryFeed(
        feed: feed,
        empty: '暂无应用内副本',
        tile: (context, i) {
          final row = feed.rows[i];
          final key = label(row, 'key');
          return prism.Card(
            key: ValueKey(key),
            child: LibraryRow(
              leading: SizedBox.square(
                dimension: 60,
                child: LibraryClip(child: Art(0, coverRef: key)),
              ),
              title: Text(key.endsWith('.mp4') ? '视频' : '图片或实况'),
              subtitle: Text(
                "${fileSize(number(row, 'bytes'))} · ${date(number(row, 'saved'))}",
              ),
              onTap: () => action(context, 'viewOriginal', {'key': key}),
              trailing: const GlyphIcon(Glyphs.chevronForward),
            ),
          );
        },
      ),
    ],
  );
}

class DownloadSettingsPage extends StatefulWidget {
  const DownloadSettingsPage({required this.store, super.key});
  final Store store;
  @override
  State<DownloadSettingsPage> createState() => _DownloadSettingsPageState();
}

class _DownloadSettingsPageState extends State<DownloadSettingsPage> {
  Store get store => widget.store;
  late var load = read();
  Future<RowData> read() async =>
      await Store.channel.invokeMapMethod<String, Object?>(
        'downloadSettings',
      ) ??
      {};

  void refresh() {
    if (mounted) setState(() { load = read(); });
  }

  bool copying = false;

  Future<void> manageCopies(bool clear) async {
    if (copying) return;
    final ok = await _confirmCopy(
      context,
      store,
      clear ? '清除全部应用内副本？' : '为已有作品补存原件？',
      clear
          ? '只清除 DouFusion 中的副本。如果相册原件已移走或无法访问，清除后将不能在这里查看。此操作无法撤销。'
          : '仅复制已有下载记录中仍可读取的文件。请保持应用在前台。\n$_copyNotice',
      clear ? '清除副本' : '开始补存',
    );
    if (!ok || !mounted) return;
    setState(() => copying = true);
    try {
      await _runCopy(
        context,
        store,
        clear ? 'clearOriginals' : 'retainOriginals',
        {'id': 0},
      );
    } finally {
      copying = false;
      refresh();
    }
  }

  Future<void> setValue(String key, Object value) async {
    if (key == 'keepOriginals' && value == true) {
      if (!await _confirmCopy(
            context,
            store,
            '新下载同时保留应用内原件？',
            _copyNotice,
            '开启',
          ) ||
          !mounted)
        return;
    }
    await action(context, 'setDownloadSetting', {'key': key, 'value': value});
    refresh();
  }

  Widget toggle(String title, String key, RowData data) => LibraryRow(
    title: Text(title),
    trailing: store.effects('switch')
        ? prism.Switch(
            semanticLabel: title,
            value: data[key] == true,
            onChanged: (value) => setValue(key, value),
          )
        : LibraryStaticSwitch(
            value: data[key] == true,
            onChanged: (value) => setValue(key, value),
          ),
  );

  Widget selection(
    String title,
    String key,
    Map<Object, String> options,
    RowData data,
  ) => LibraryRow(
    title: Text(title),
    trailing: MenuButton(
      store: store,
      label: options[data[key]],
      items: [
        for (final option in options.entries)
          prism.PopupMenuItem(
            label: option.value,
            checked: data[key] == option.key,
            onPressed: () => setValue(key, option.key),
          ),
      ],
    ),
  );

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      Header(
        _compactCaption(context) ? '下载与接入' : '下载与抖音接入',
        back: true,
        actions: [
          prism.TextButton(onPressed: refresh, child: const Text('刷新')),
        ],
      ),
      Expanded(
        child: FutureBuilder<RowData>(
          future: load,
          builder: (context, snapshot) {
            if (snapshot.hasError)
              return Center(
                child: prism.TextButton(
                  onPressed: refresh,
                  child: const Text('读取失败，重试'),
                ),
              );
            final data = snapshot.data;
            if (data == null)
              return const Center(child: prism.ActivityIndicator());
            final signer = label(data, 'signer');
            return ListView(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 28),
              children: [
                _section('抖音接入'),
                prism.Card(
                  child: Column(
                    children: [
                      LibraryRow(title: Text(label(data, 'status'))),
                      if (signer.isNotEmpty)
                        LibraryRow(
                          title: const Text('授权当前安装的抖音'),
                          onTap: () => authorize(data),
                          trailing: const GlyphIcon(Glyphs.chevronForward),
                        ),
                      if (data['enrolled'] == true)
                        LibraryRow(
                          title: const Text('关闭抖音接入'),
                          onTap: disableBridge,
                        ),
                      toggle('分享面板保存', 'share', data),
                      toggle('评论媒体长按保存', 'comments', data),
                    ],
                  ),
                ),
                _section('下载'),
                prism.Card(
                  child: Column(
                    children: [
                      selection('视频画质', 'quality', const {
                        0: '最高可用',
                        1: '中等',
                        2: '省流量',
                      }, data),
                      selection('图集并发数', 'concurrency', {
                        for (var n = 1; n <= 6; n++) n: '$n',
                      }, data),
                      toggle('下载进度和完成通知', 'notifications', data),
                      if (data['notificationAllowed'] != true)
                        LibraryRow(
                          title: const Text('授予系统通知权限'),
                          onTap: () =>
                              action(context, 'notificationPermission'),
                        ),
                    ],
                  ),
                ),
                _section('存储'),
                prism.Card(
                  child: Column(
                    children: [
                      selection('保存位置', 'gallery', const {
                        true: '系统相册',
                        false: '下载目录',
                      }, data),
                      LibraryRow(
                        title: const Text('保存子目录'),
                        trailing: Text(label(data, 'folder')),
                        onTap: () async {
                          final name = await askText(
                            context,
                            store,
                            '保存子目录',
                            '名称',
                            label(data, 'folder'),
                          );
                          if (name != null && mounted)
                            await setValue('folder', name);
                        },
                      ),
                      selection('实况照片', 'motionPhoto', const {
                        true: '实况封装与原件',
                        false: '仅原件',
                      }, data),
                    ],
                  ),
                ),
                _section('应用内原件'),
                prism.Card(
                  child: Column(
                    children: [
                      toggle('新下载保留原件副本', 'keepOriginals', data),
                      LibraryRow(
                        title: Text(
                          "已占用 ${fileSize(number(data, 'copyBytes'))}",
                        ),
                        subtitle: const Text(
                          '移入私密相册后仍可在此查看，无需相册密码。关闭开关不会移除已有副本。',
                        ),
                      ),
                      LibraryRow(
                        title: const Text('查看已保留原件'),
                        subtitle: const Text('包括只删记录后保留的文件和重下前的不同版本'),
                        trailing: const GlyphIcon(Glyphs.chevronForward),
                        onTap: copying
                            ? null
                            : () => pushLibraryPage<void>(
                                context,
                                SavedOriginalsPage(store: store),
                              ),
                      ),
                      if (label(data, 'copyWarning').isNotEmpty)
                        LibraryRow(title: Text(label(data, 'copyWarning'))),
                      LibraryRow(
                        title: Text(copying ? '正在处理，请保持前台…' : '为已有作品补存原件'),
                        onTap: copying ? null : () => manageCopies(false),
                      ),
                      if (number(data, 'copyBytes') > 0 && !copying)
                        LibraryRow(
                          title: const Text('清除应用内副本'),
                          onTap: () => manageCopies(true),
                        ),
                    ],
                  ),
                ),
                _section('诊断'),
                prism.Card(
                  child: Column(
                    children: [
                      if (number(data, 'seenAt') > 0)
                        LibraryRow(
                          title: const Text('最近模块响应'),
                          subtitle: Text(date(number(data, 'seenAt'))),
                        ),
                      if (number(data, 'seenAt') > 0)
                        LibraryRow(
                          title: const Text('模块入口'),
                          subtitle: Text(
                            '分享 ${(number(data, 'seenHooks') & 1) != 0 ? '已注册' : '未注册'}'
                            ' · 评论 ${(number(data, 'seenHooks') & 2) != 0 ? '已注册' : '未注册'}',
                          ),
                        ),
                      if (number(data, 'foregroundDenied') > 0)
                        LibraryRow(
                          title: const Text('系统限制过即时下载'),
                          subtitle: Text(
                            '系统任务仍可调度 · ${date(number(data, 'foregroundDenied'))}',
                          ),
                        ),
                      if (label(data, 'timing').isNotEmpty)
                        LibraryRow(
                          title: const Text('最近一项下载耗时'),
                          subtitle: Text(
                            label(
                              data,
                              'timing',
                            ).split(' · ').take(3).join(' · '),
                          ),
                          trailing: const GlyphIcon(Glyphs.chevronForward),
                          onTap: () => modal<void>(
                            context,
                            store: widget.store,
                            title: '下载耗时明细',
                            message: label(data, 'timing'),
                          ),
                        ),
                      if (label(data, 'error').isNotEmpty)
                        LibraryRow(
                          title: const Text('最近失败详情'),
                          onTap: () => modal<void>(
                            context,
                            store: store,
                            title: '最近失败详情',
                            message: label(data, 'error'),
                            actions: [dialogAction(context, '关闭')],
                          ),
                        ),
                      LibraryRow(
                        title: const Text('链接解析高级设置'),
                        trailing: const GlyphIcon(Glyphs.chevronForward),
                        onTap: () => action(context, 'nativeSettings'),
                      ),
                    ],
                  ),
                ),
              ],
            );
          },
        ),
      ),
    ],
  );

  Future<void> authorize(RowData data) async {
    final granted = await modal<bool>(
      context,
      store: store,
      title: '授权抖音进程提交下载',
      message:
          '请确认当前安装的是可信来源的抖音。\n${label(data, 'version')}\n签名 SHA-256\n${label(data, 'signer')}',
      actions: [dialogAction(context, '取消'), dialogAction(context, '授权', true)],
    );
    if (granted != true || !mounted) return;
    final result = await Store.call('enableBridge', {'signer': data['signer']});
    if (result != true && mounted) {
      await modal<void>(
        context,
        store: store,
        title: '授权失败',
        message: '抖音版本或签名已改变。',
        actions: [dialogAction(context, '关闭')],
      );
    }
    refresh();
  }

  Future<void> disableBridge() async {
    final disabled = await modal<bool>(
      context,
      store: store,
      title: '关闭抖音接入',
      actions: [
        dialogAction(context, '取消'),
        dialogAction(context, '关闭接入', true),
      ],
    );
    if (disabled != true || !mounted) return;
    await action(context, 'disableBridge');
    refresh();
  }
}

void openLocalWork(BuildContext context, Store store, RowData work) {
  pushLibraryPage<void>(context, LocalWorkPage(store: store, work: work));
}

class LocalWorkPage extends StatefulWidget {
  const LocalWorkPage({required this.store, required this.work, super.key});
  final Store store;
  final RowData work;

  @override
  State<LocalWorkPage> createState() => _LocalWorkPageState();
}

class _LocalWorkPageState extends State<LocalWorkPage> {
  int get id => number(widget.work, 'id');
  Store get store => widget.store;
  late var details = loadDetails();
  bool copying = false;
  bool showOriginals = false;
  Future<RowData?> loadDetails() =>
      Store.channel.invokeMapMethod<String, Object?>('localDetail', {'id': id});

  Future<void> retain([RowData? slide, String? name]) async {
    if (copying) return;
    final ok = await _confirmCopy(
      context,
      store,
      slide == null ? '保留这件作品的原件？' : '重新关联 · $name',
      slide == null
          ? '复制此作品中仍可读取的原件，含实况原始文件。\n$_copyNotice'
          : '原位置不可访问。请确认选择的是这一项的原文件。若文件已加密，请先在相册中解锁并导出。不会改动相册。\n$_copyNotice',
      slide == null ? '保留' : '选择原件',
    );
    if (!ok || !mounted) return;
    setState(() => copying = true);
    try {
      if (slide == null) {
        await _runCopy(context, store, 'retainOriginals', {'id': id});
      } else {
        await _runCopy(context, store, 'pickOriginal', {
          'id': slide['id'],
          'video': slide['video'],
        });
      }
    } finally {
      if (mounted)
        setState(() {
          copying = false;
          details = loadDetails();
        });
    }
  }

  Future<void> preview(RowData slide) async {
    final ok = await Store.call('preview', {'id': slide['id']});
    if (ok == true || !mounted) return;
    await modal<void>(
      context,
      store: store,
      title: '无法预览',
      message: '请检查原件是否已移动、转入私密相册或失去访问权限。',
      actions: [dialogAction(context, '关闭')],
    );
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      Header(
        '本地资源',
        back: true,
        actions: [
          _jump('标签与纠正',()=>_inspect(context,store,[id])),
          MenuButton(
            store: store,
            items: [
              prism.PopupMenuItem(
                label: '收藏或添加标签',
                onPressed: () => addTo(context, store, [id]),
              ),
              prism.PopupMenuItem(
                label: '取消收藏',
                onPressed: () => action(context, 'membership', {
                  'id': 1,
                  'ids': [id],
                  'add': false,
                }),
              ),
              prism.PopupMenuItem(
                label: '分享文件',
                onPressed: () => action(context, 'share', {
                  'ids': [id],
                }),
              ),
              prism.PopupMenuItem(
                label: '打开原作品',
                onPressed: () => action(context, 'original', {'id': id}),
              ),

              prism.PopupMenuItem(label: '补全封面与照片', onPressed: () async {
                await pushLibraryPage<void>(context, PreviewSettings(store,repair:true));
                if (mounted) setState(() => details = loadDetails());
              }),
              prism.PopupMenuItem(label: '校验并补存原件', onPressed: () => retain()),
              prism.PopupMenuItem(
                label: '重新下载',
                onPressed: () async {
                  final url =
                      await Store.call('originalUrl', {'id': id}) as String?;
                  if (!context.mounted) return;
                  if (url != null && url.isNotEmpty) {
                    await LinkWorkPage.open(context, store, url);
                  } else {
                    await modal<void>(
                      context,
                      store: store,
                      title: '原作品链接不可用',
                      message: '此记录未保存可用于重新解析的作品编号。',
                      actions: [dialogAction(context, '关闭')],
                    );
                  }
                },
              ),
              if (label(widget.work, 'authorKey').isNotEmpty)
                prism.PopupMenuItem(
                  label: '打开博主主页',
                  onPressed: () => action(context, 'authorLink', {
                    'key': widget.work['authorKey'],
                  }),
                ),
              prism.PopupMenuItem(
                label: '删除',
                danger: true,
                onPressed: () async {
                  final removed = await remove(context, store, {
                    id: label(widget.work, 'revision'),
                  });
                  if (removed && context.mounted) Navigator.pop(context);
                },
              ),
            ],
          ),
        ],
      ),

      Expanded(
        child: FutureBuilder<RowData?>(
          future: details,
          builder: (context, snapshot) {
            if (snapshot.hasError)
              return Center(
                child: prism.TextButton(
                  onPressed: () => setState(() { details = loadDetails(); }),
                  child: const Text('读取失败，重试'),
                ),
              );
            if (snapshot.connectionState != ConnectionState.done)
              return const Center(child: prism.ActivityIndicator());
            final value = snapshot.data;
            if (value == null) return const Center(child: Text('作品记录已移除'));
            final slides = Store.rowList(value['slides']);
            final originals = Store.rowList(value['originals']);
            final total = slides.length + originals.length;
            final files = slides.followedBy(originals);
            final canRetain = files.any(
              (row) => row['available'] == true && row['kept'] != true,
            );
            final kept = files.where((row) => row['kept'] == true).length;
            return CustomScrollView(
              slivers: [
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.all(14),
                    child: prism.Card(
                      child: LibraryRow(
                        title: Text(label(value, 'title', '未填写作品描述')),
                        subtitle: Text(
                          [
                            label(value, 'author'),
                            '${slides.length} 项媒体 · ${fileSize(number(value, 'bytes'))}',
                          ].where((text) => text.isNotEmpty).join('\n'),
                        ),
                      ),
                    ),
                  ),
                ),
                SliverToBoxAdapter(child:Padding(padding:const EdgeInsets.fromLTRB(14,0,14,10),child:_WorkTags231(store,id))),
                if (total > 0)
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(14, 0, 14, 12),
                      child: prism.Card(
                        child: Column(
                          children: [
                            LibraryRow(
                              title: Text(
                                copying
                                    ? '正在处理原件…'
                                    : '已在应用内保留 $kept / $total 个文件',
                              ),
                              subtitle: Text(
                                kept == total
                                    ? '移动相册文件后仍能在这里查看'
                                    : canRetain
                                    ? '请在移动或加密前保留原件'
                                    : '请点选无法访问的文件，重新关联原件',
                              ),
                              trailing: canRetain && !copying
                                  ? prism.TextButton(
                                      onPressed: () => retain(),
                                      child: const Text('保留'),
                                    )
                                  : null,
                            ),
                            if (originals.isNotEmpty)
                              LibraryRow(
                                title: Text(
                                  showOriginals ? '收起实况原件' : '查看实况原件',
                                ),
                                trailing: Text('${originals.length} 个文件'),
                                onTap: () => setState(
                                  () => showOriginals = !showOriginals,
                                ),
                              ),
                            LibraryDisclosure(
                              store: store,
                              open: showOriginals,
                              builder: (context) => Column(
                                children: [
                                  for (final extra in originals)
                                    LibraryRow(
                                      title: Text(label(extra, 'type')),
                                      subtitle: Text(
                                        extra['available'] != true
                                            ? '点此重新关联原件'
                                            : extra['kept'] == true
                                            ? '应用内原件'
                                            : '相册或下载目录',
                                      ),
                                      trailing: Text(
                                        fileSize(number(extra, 'bytes')),
                                      ),
                                      onTap: () => extra['available'] == true
                                          ? preview(extra)
                                          : retain(extra, label(extra, 'type')),
                                    ),
                                ],
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                if(slides.any((s)=>Store.rowList(s['frames']).isNotEmpty))
                  const SliverToBoxAdapter(child:Padding(padding:EdgeInsets.all(14),child:Text('长按查看已存画面 · 原件不可用时点按可重新关联'))),
                if (slides.isEmpty)
                  const SliverToBoxAdapter(
                    child: Center(child: Text('没有可用的本地文件')),
                  ),
                SliverPadding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 30),
                  sliver: SliverGrid.builder(
                    gridDelegate: SliverGridDelegateWithMaxCrossAxisExtent(
                      maxCrossAxisExtent: slides.length == 1 ? 460 : 230,
                      childAspectRatio:
                          MediaQuery.textScalerOf(context).scale(14) > 19
                          ? 0.63
                          : 0.755,
                      mainAxisSpacing: 10,
                      crossAxisSpacing: 10,
                    ),
                    itemCount: slides.length,
                    itemBuilder: (context, i) {
                      final slide = slides[i];
                      final present = slide['available'] == true;
                      final hasFrames=Store.rowList(slide['frames']).isNotEmpty;
                      void showFrames()=>pushLibraryPage<void>(context,_SavedFrames(store,slide,(){
                        Navigator.pop(context);
                        retain(slide,label(slide,'type'));
                      }));
                      final bytes=number(slide,'bytes');
                      final width = number(slide, 'width'),
                          height = number(slide, 'height');
                      return GestureDetector(onLongPress:hasFrames?showFrames:null,child:prism.Card(
                        onPressed: present
                            ? () => preview(slide)
                            : hasFrames?showFrames:() => retain(
                                slide,
                                "${label(slide, 'type')} ${i + 1}",
                              ),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            Expanded(
                              child: LibraryClip(
                                child: present||hasFrames
                                    ? Art(number(slide, 'id'),fit:BoxFit.contain)
                                    : const Center(
                                        child: Text(
                                          '原位置不可访问\n点此重新关联',
                                          textAlign: TextAlign.center,
                                        ),
                                      ),
                              ),
                            ),
                            Padding(
                              padding: const EdgeInsets.fromLTRB(5, 7, 5, 4),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    "${label(slide, 'type')} ${i + 1} · ${label(slide,'state',present?'原件可用':'选择原件')}",
                                    style: prism.AppTextStyle.subheadline.of(
                                      context,
                                      emphasized: true,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                  if (bytes > 0 || width > 0 && height > 0)
                                    FittedBox(
                                      fit: BoxFit.scaleDown,
                                      alignment: Alignment.centerLeft,
                                      child: Text(
                                        [
                                          if (bytes > 0) fileSize(bytes),
                                          if (width > 0 && height > 0)
                                            '$width×$height',
                                        ].join(' · '),
                                        style: prism.AppTextStyle.footnote
                                            .of(context)
                                            .copyWith(
                                              color: prism.Theme.of(context)
                                                  .colorScheme
                                                  .onSurfaceVariant,
                                            ),
                                      ),
                                    ),
                                ],
                              ),
                            ),
                          ],
                        ),
                      ));
                    },
                  ),
                ),
              ],
            );
          },
        ),
      ),
    ],
  );
}
