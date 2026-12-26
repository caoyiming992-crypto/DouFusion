part of 'main.dart';

class _Training23 extends StatefulWidget {
  const _Training23(this.store);
  final Store store;
  @override
  State<_Training23> createState() => _TrainState();
}

class _TrainState extends State<_Training23> {
  Store get store => widget.store;
  RowData data = {};
  List<RowData> queue = [], frames = [];
  int id = 0, pos = 0, frame = 0, revision = 0;
  bool busy = false;
  (int,int)? visible;
  int get previous => number(data,'previous');
  String error = '';
  Timer? slide;
  late final AppLifecycleListener life;
  @override
  void initState() {
    super.initState();
    life = AppLifecycleListener(onPause: stop);
    store.trainingNext = () => move(1, play: true);
    load();
  }

  void stop() {
    slide?.cancel();
    slide = null;
  }

  @override
  void dispose() {
    stop();
    store.trainingNext = null;
    life.dispose();
    super.dispose();
  }

  Future<void> load([int next = 0, bool play = false]) async {
    stop();
    setState(() {
      busy = true;
      error = '';
    });
    try {
      final row = _map(await Store.call('train23', {'id': next}));
      if (!mounted) return;
      setState(() {
        data = row;
        revision++;
        if(id!=number(row,'work'))visible=null;
        id = number(data, 'work');
        queue = Store.rowList(data['queue']);
        pos = queue.indexWhere((e) => e['work'] == id);
        frames = Store.rowList(data['positions']);
        frame = 0;
      });
    } on PlatformException catch (e) {
      error = e.message ?? '读取失败';
    } finally {
      if (mounted) setState(() => busy = false);
    }
    if (play && mounted && pos >= 0 && error.isEmpty) await run();
  }

  Future<void> move(int n, {bool play = false}) async {
    if(!busy&&n<0&&previous>0){
      await load(previous);
      return;
    }
    if (busy || pos + n < 0 || pos + n >= queue.length) {
      stop();
      return;
    }
    await load(number(queue[pos + n], 'work'), play);
  }

  Future<void> run() async {
    if (data['video'] == true) {
      try {
        if (await Store.call('preview', {'id': id, 'seekMs': -23}) == true)
          return;
      } on PlatformException {
        if (!mounted) return;
      }
    }
    stop();
    slide = Timer.periodic(const Duration(milliseconds: 1500), (_) {
      if (!mounted || ModalRoute.of(context)?.isCurrent != true) {
        stop();
        return;
      }
      if (frame + 1 < frames.length) {
        setState(() => frame++);
      } else {
        move(1, play: true);
        if (slide == null && mounted) setState(() {});
      }
    });
    setState(() {});
  }

  Future<void> save(
    String action, [
    String tag = '',
    Object value = true,
  ]) async {
    if (busy) return;
    stop();
    setState(() => busy = true);
    final reply = await _ai(action, {
      'ids': [id],
      'key': tag,
      'value': value,
      'teach': true,
      'verify': queue[pos]['verify'] == 1,
    });
    if (!mounted) return;
    if (!reply.startsWith('已') && !reply.startsWith('开启')) {
      await _report(context, store, reply);
    }
    if (mounted) await load(action == 'advance' ? 0 : id);
  }

  @override
  Widget build(BuildContext c) {
    if (error.isNotEmpty)
      return _sheetPage('审美训练', [Text(error), _jump('重新读取', load)]);
    if (queue.isEmpty || pos < 0)
      return _sheetPage('审美训练', [
        Text(busy ? '正在读取本机画面' : '本轮结束 · 人工决定已保存'),
        if (!busy)
          _jump('估算未标注作品', () => pushLibraryPage<void>(c, _Plan231(store))),
      ]);
    final verify = queue[pos]['verify'] == 1;
    final current = (id,frame);
    void revealed() {
      if(mounted && (id,frame)==current && visible!=current) {
        setState(()=>visible=current);
      }
    }
    final hit = frames.isEmpty
        ? null
        : {'item': frames[frame]['item'], 'atMs': frames[frame]['ms']};
    return LibraryPage(
      children: [
        _Top(
          '${verify ? "独立验证" : "审美练习"}  ${pos + 1}/${queue.length}',
          back: true,
        ),
        Expanded(
          child: IgnorePointer(
            ignoring: busy,
            child: _Labels231(
              store,
              [id],
              key: ValueKey((id,revision)),
              verify: verify,
              frameReady: visible==current,
              onEdit: stop,
              skip: () => save('advance'),
              next: () => load(),
              practice: Column(
                children: [
                  GestureDetector(
                    onHorizontalDragEnd: (d) {
                      if ((d.primaryVelocity ?? 0).abs() > 80)
                        move(d.primaryVelocity! < 0 ? 1 : -1);
                    },
                    onTap: () {
                      stop();
                      _playHit(c, store, hit ?? {'item': id, 'atMs': -1});
                    },
                    child: SizedBox(
                      height: MediaQuery.sizeOf(c).height * .43,
                      width: double.infinity,
                      child: hit == null
                          ? Art(id, fit: BoxFit.contain, onDisplayed: revealed)
                          : _Frame(hit,key:ValueKey(current),onDisplayed:revealed),
                    ),
                  ),
                  if (busy)
                    const Text('正在提取本机特征…')
                  else if (label(data, 'source').isNotEmpty)
                    Text(label(data, 'source')),
                  _strip231([
                    if (pos > 0 || previous>0) _jump('上一件', () => move(-1)),
                    if (frame > 0) _jump('上一帧', () => setState(() => frame--)),
                    Text('画面 ${frame + 1}/${max(1, frames.length)}'),
                    if (frame + 1 < frames.length)
                      _jump('下一帧', () => setState(() => frame++)),
                    _jump(slide == null ? '连续播放' : '暂停', () {
                      if (slide != null) {
                        setState(stop);
                      } else {
                        run();
                      }
                    }),
                    _jump('撤销', () => save('undo')),
                  ]),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }
}
