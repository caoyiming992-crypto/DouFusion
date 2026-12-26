part of 'main.dart';

class PreviewSettings extends StatefulWidget {
  const PreviewSettings(this.store, {super.key});
  final Store store;
  @override
  State<PreviewSettings> createState() => _PreviewSettingsState();
}

class _PreviewSettingsState extends State<PreviewSettings> {
  Store get store => widget.store;
  RowData data = {};
  int revision = 0;
  bool sending = false;

  @override
  void initState() {
    super.initState();
    store.changes.addListener(changed);
    read();
  }

  @override
  void dispose() {
    store.changes.removeListener(changed);
    super.dispose();
  }

  void changed() {
    final event = store.changes.value;
    if (event.contains('availability') || event.contains('preview_ready')) {
      read();
    } else if (event.contains('preview_progress')) {
      read(progress: data.isNotEmpty);
    }
  }

  Future<void> read({bool progress = false}) async {
    final request = ++revision;
    try {
      final result = _map(
        await Store.call('previewSettings', {'progress': progress}),
      );
      if (mounted && request == revision)
        setState(() => data = {...data, ...result});
    } on PlatformException catch (e) {
      if (mounted && request == revision) {
        setState(
          () => data = {...data, 'warning': e.message ?? '无法读取预览状态，请刷新'},
        );
      }
    }
  }

  String get summary {
    final done = number(data, 'done');
    final total = number(data, 'total');
    final added = number(data, 'added');
    final skipped = number(data, 'skipped');
    if (data['backfill'] == true) {
      final note = data['paused'] == true
          ? '已暂停'
          : label(data, 'wait', total == 0 ? '正在准备' : '正在补存');
      return '$note · 已检查 $done/${total > 0 ? total : "…"} 个文件\n已补存 $added · 跳过 $skipped';
    }
    if (done == 0 && data['finished'] == true) return '已检查，当前没有可补存的本地文件';
    if (done == 0 && skipped == 0) return '只补缺失画面，已有预览不重复生成';
    return '已检查 $done 个文件 · 已补存 $added · 跳过 $skipped';
  }

  Future<void> send(String key, [int v = 0]) async {
    if (key == 'enableHistory' &&
        !await _confirmCopy(
          context,
          store,
          '开启永久预览？',
          '会为已有和新下载的作品保存预览。原件移入私密相册后，应用内仍可查看这些画面。不会复制完整原件。',
          '开启并补存',
        ))
      return;
    if (key == 'mode' &&
        v == 2 &&
        !await _confirmCopy(
          context,
          store,
          '保留完整原件？',
          '新下载会额外占用空间，移动相册文件后本机仍有独立可读副本。',
          '开启',
        ))
      return;
    if (key == 'clear' &&
        !await _confirmCopy(
          context,
          store,
          '删除所有永久预览？',
          '清除封面、头像和证据帧。原件、已保留副本及标签不受影响。若原件不再可读，无法重新生成。',
          '删除预览',
        ))
      return;
    if (!mounted || sending) return;
    sending = true;
    try {
      if (key == 'lock') {
        await action(context, 'libraryLock', {'value': v == 1});
      } else {
        await action(context, 'previewAction', {'action': key, 'value': v});
      }
      if (mounted) await read();
    } finally {
      sending = false;
    }
  }

  Widget menu(String title, String key, Map<int, String> choices) => LibraryRow(
    title: Text(title),
    trailing: MenuButton(
      store: store,
      label: choices[data[key]],
      items: [
        for (final e in choices.entries)
          prism.PopupMenuItem(
            label: e.value,
            checked: e.key == data[key],
            onPressed: () => send(key, e.key),
          ),
      ],
    ),
  );
  Widget row(String title, String text, String method, [int v = 0]) =>
      LibraryRow(
        title: Text(title),
        subtitle: Text(text),
        onTap: () => send(method, v),
      );
  @override
  Widget build(BuildContext c) {
    final mode = number(data, 'mode'),
        paused = data['paused'] == true,
        locked = data['lock'] == true;
    void lock(bool value) => send('lock', value ? 1 : 0);
    return LibraryPage(
      children: [
        Header(
          '预览与隐私',
          back: true,
          actions: [prism.TextButton(onPressed: read, child: const Text('刷新'))],
        ),
        Expanded(
          child: ListView(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 40),
            children: data.isEmpty
                ? [const Text('读取中…')]
                : [
                    _section('新下载的保留方式'),
                    prism.Card(
                      padding: EdgeInsets.zero,
                      child: Column(
                        children: [
                          for (final e in const {
                            0: ('仅保留索引', '移动原件后可能无法预览'),
                            1: ('永久预览 · 推荐', '本机独立保存封面和关键帧'),
                            2: ('完整副本和预览', '原画质播放，占用更多存储'),
                          }.entries)
                            LibraryRow(
                              title: Text(e.value.$1),
                              subtitle: Text(e.value.$2),
                              onTap: () => send('mode', e.key),
                              trailing: e.key == mode
                                  ? const GlyphIcon(Glyphs.check)
                                  : null,
                            ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 8),
                    Text(
                      '移入私密相册后，已保留画面仍能从这里查看。切换模式不会删除旧副本和预览。',
                      style: prism.AppTextStyle.footnote.of(c),
                    ),
                    _section('访问保护'),
                    prism.Card(
                      child: LibraryRow(
                        title: const Text('应用锁'),
                        subtitle: const Text('返回应用时使用系统生物识别或锁屏凭据。开启后限制截屏。'),
                        trailing: store.effects('switch')
                            ? prism.Switch(
                                value: locked,
                                semanticLabel: '应用锁',
                                onChanged: lock,
                              )
                            : LibraryStaticSwitch(
                                value: locked,
                                onChanged: lock,
                              ),
                      ),
                    ),
                    _section(
                      '永久预览 · ${fileSize(number(data, "bytes"))} · ${data["n"]} 帧',
                    ),
                    prism.Card(
                      padding: EdgeInsets.zero,
                      child: Column(
                        children: [
                          if (mode > 0) ...[
                            menu('视频抽帧上限', 'count', const {
                              1: '1 帧',
                              4: '4 帧',
                              8: '8 帧',
                              12: '12 帧',
                            }),
                            menu('预览质量', 'quality', const {
                              58: '节省空间',
                              78: '均衡',
                              92: '清晰',
                            }),
                            const LibraryRow(
                              title: Text('AI 命中画面单独保留'),
                              subtitle: Text('按本地画面取图，不上传。预览质量不影响原件。'),
                            ),
                            if (data['backfill'] == true)
                              row(
                                paused ? '继续补存' : '暂停补存',
                                summary,
                                'pause',
                                paused ? 0 : 1,
                              )
                            else ...[
                              row('补存历史预览', summary, 'history'),
                              row('按新设置重新生成', '仅更新本地可读的作品', 'regenerate'),
                            ],
                          ],
                          if (mode == 0)
                            row(
                              '补存历史预览',
                              '当前仅保留索引。点此开启永久预览并补存。',
                              'enableHistory',
                            ),
                          if (label(data, 'warning').isNotEmpty)
                            LibraryRow(title: Text(label(data, 'warning'))),
                          row('删除永久预览', '不删除作品、相册文件或完整副本', 'clear'),
                        ],
                      ),
                    ),
                    _section('其他存储'),
                    const LibraryRow(
                      title: Text('临时缓存可从系统应用信息清理'),
                      subtitle: Text(
                        '原件副本在下载与接入设置中单独管理。删除作品时可选择是否同时删除相册原件。卸载或清除应用数据会丢失本地图库。',
                      ),
                    ),
                  ],
          ),
        ),
      ],
    );
  }
}

class _SavedFrames extends StatelessWidget {
  const _SavedFrames(this.store, this.slide, this.pick);
  final Store store;
  final RowData slide;
  final VoidCallback pick;
  @override
  Widget build(BuildContext c) {
    final list = Store.rowList(slide['frames']);
    final duration = list.fold<int>(
      0,
      (n, f) => number(f, 'duration') > n ? number(f, 'duration') : n,
    );
    return LibraryPage(
      children: [
        Header(
          '已保存画面',
          back: true,
          actions: [
            prism.TextButton(onPressed: pick, child: const Text('重新关联')),
          ],
        ),
        Expanded(
          child: ListView.builder(
            padding: const EdgeInsets.all(14),
            itemCount: list.length + 1,
            itemBuilder: (c, i) {
              if (i == 0)
                return LibraryRow(
                  title: Text(label(slide, 'state')),
                  subtitle: Text(
                    '${fileSize(number(slide, "bytes"))} · ${slide["width"]}×${slide["height"]}${duration > 0 ? " · ${(duration / 1000).toStringAsFixed(1)} 秒" : ""}\n${slide["available"] == true ? "点画面查看原件" : "原件暂不可访问。重新关联后可播放完整内容。"}',
                  ),
                );
              final f = list[i - 1];
              return Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: prism.Card(
                  onPressed: slide['available'] == true
                      ? () => _playHit(c, store, f)
                      : null,
                  child: Column(
                    children: [
                      SizedBox(
                        width: double.infinity,
                        height: MediaQuery.sizeOf(c).height * .46,
                        child: InteractiveViewer(maxScale: 4, child: _frame(f)),
                      ),
                      Text(
                        number(f, 'atMs') < 0
                            ? '静态预览'
                            : _point(f).split(' · ').last,
                      ),
                    ],
                  ),
                ),
              );
            },
          ),
        ),
      ],
    );
  }
}
