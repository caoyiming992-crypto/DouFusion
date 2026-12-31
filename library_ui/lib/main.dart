import 'dart:async';
import 'dart:convert' show jsonDecode;
import 'dart:collection';

import 'package:flutter/foundation.dart' show mapEquals, listEquals;
import 'dart:math' show max;
import 'package:flutter/widgets.dart';
import 'package:flutter/gestures.dart' show EagerGestureRecognizer;
import 'package:prism_ui/icons/glyphs.dart';
import 'package:prism_ui/prism_list.dart';
import 'package:flutter/services.dart';
import 'package:prism_ui/icons/glyph.dart';
import 'package:prism_ui/haptics.dart';
import 'package:prism_ui/icons/glyph_icon.dart';
import 'package:prism_ui/prism_ui.dart' as prism;
import 'package:prism_ui/metrics.dart' show pageToolbarHeight;

import 'app_glyphs.dart';
import 'ui_localizations.dart';
import 'library_components.dart';

part 'library_pages.dart';
part 'ai.dart';
part 'insights.dart';
part 'training.dart';
part 'studio.dart';
part 'lessons.dart';
part 'regions.dart';
part 'find250.dart';
part 'rules.dart';
part 'shelf.dart';
part 'shortcuts.dart';
part 'previews.dart';
part 'visual.dart';
part 'groups.dart';
part 'personal.dart';
part 'review.dart';

typedef RowData = Map<String, Object?>;
const tabNames = ['作品', '标签', '任务', '我的审美'];
const tabIcons = [AppGlyphs.photos,AppGlyphs.layers,AppGlyphs.profiles,AppGlyphs.star];
const mediaTypes = <String, String>{
  '': '全部',
  'video': '视频',
  'image': '图片',
  'album': '图集',
  'live': '实况',
  'liveAlbum': '纯实况图集',
  'mixed': '混合实况',
  'comment': '评论媒体',
  'unknown': '类型未知',
};
const primaryKinds = {'': '全部', 'video': '视频', 'still': '图片', 'motion': '实况'};

const fineKinds = {
  'image': '单张静态图',
  'staticAlbum': '纯静态图集',
  'singleLive': '单张实况',
  'liveAlbum': '纯实况图集',
  'mixed': '混合实况图集',
  'album': '全部图集',
  'photosOnly': '静态作品',
  'comment': '评论媒体',
  'unknown': '类型未知',
};
String parentKind(String kind) => switch (kind) {
  'image' || 'staticAlbum' || 'photosOnly' => 'still',
  'singleLive' || 'liveAlbum' || 'mixed' => 'motion',
  'video' || 'motion' || 'still' => kind,
  _ => '',
};

void main(List<String> arguments) {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const LibraryApp());
}

class Store extends ChangeNotifier {
  static const channel = MethodChannel('doufusion/media-library');
  static final thumbCache = LinkedHashMap<Object, Future<Uint8List?>>();
  static final _thumbAliases = LinkedHashMap<int, String>();
  static final defaults = <String, Object?>{
    'quality': 'ultra',
    'motion': 'full',
    'dock': true,
    'lens': true,
    'press': true,
    'page': true,
    'dialog': true,
    'menu': true,
    'switch': true,
    'haptic': true,
  };
  RowData appearance = Map.of(defaults);
  final changes = ValueNotifier<Set<String>>(const {});
  final previews = ValueNotifier(0);
  final totals = ValueNotifier<RowData>({});
  final collections = ValueNotifier<List<RowData>>([]);
  late final Future<List<RowData>> initialRecent = loadHome();
  String lastReceipt = '';
  bool closed = false;
  void Function(int)? inspect;
  void Function(RowData)? teach;
  VoidCallback? trainingNext;

  late final AppLifecycleListener _lifecycle;

  Timer? midnight;
  void watchDay() {
    midnight?.cancel();
    final now = DateTime.now();
    midnight = Timer(
      DateTime(now.year, now.month, now.day + 1).difference(now),
      () {
        changes.value = {'localDay'};
        watchDay();
      },
    );
  }

  Store() {
    watchDay();
    _lifecycle = AppLifecycleListener(
      onResume: () {
        watchDay();
        changes.value = {'availability', 'localDay'};
      },
      onPause: () {
        midnight?.cancel();
        thumbCache.clear();
        PaintingBinding.instance.imageCache.clear();
      },
    );
    channel.setMethodCallHandler((event) async {
      if(!closed&&event.method=='trainingNext'){trainingNext?.call();return null;}
      if(!closed&&event.method=='teach241'){teach?.call(_map(event.arguments));return null;}
      if(!closed&&event.method=='inspect23'){inspect?.call(event.arguments as int);return null;}
      if (event.method != 'changed' || closed) return null;
      final tables = (event.arguments as List).cast<String>().toSet();
      final resourcesChanged = tables.contains('resources');
      if (resourcesChanged || tables.contains('preview_ready')) {
        thumbCache.clear();
        _thumbAliases.clear();
      } else {
        for (final change in tables.where((e) => e.startsWith('preview:'))) {
          final id = int.parse(change.substring(8));
          thumbCache.remove(id);
          thumbCache.remove(_thumbAliases.remove(id));
        }
      }
      if (tables.contains('preview_ready') || tables.contains('preview_frames')) {
        previews.value++;
      }
      changes.value = tables;
      if (resourcesChanged ||
          tables.contains('library_collections') ||
          tables.contains('library_memberships')) {
        unawaited(refreshCollections());
      }
      if (resourcesChanged || tables.contains('download_tasks')) {
        unawaited(
          refreshTotals(
            tasksOnly: !resourcesChanged && totals.value.isNotEmpty,
          ),
        );
      }
      return null;
    });
    unawaited(restore());
    unawaited(refreshTotals(tasksOnly:true));
  }

  Future<List<RowData>> loadHome() async {
    try {
      final home = await channel.invokeMapMethod<String, Object?>('home');
      if (closed || home == null) return const [];
      totals.value = Map<String, Object?>.from(home['stats'] as Map);
      collections.value = rowList(home['collections']);
      return rowList(home['recent']);
    } on PlatformException {
      unawaited(refreshTotals());
      unawaited(refreshCollections());
      return list('recent');
    }
  }

  static List<RowData> rowList(Object? value) => (value as List? ?? const [])
      .map((row) => Map<String, Object?>.from(row as Map))
      .toList();

  bool yes(String key) => appearance[key] == true;
  bool effects(String key) => motion != 'off' && yes(key);
  String get motion => appearance['motion'] as String;
  prism.LiquidGlassQuality? get glass => switch (appearance['quality']) {
    'ultra' => prism.LiquidGlassQuality.ultra,
    'standard' => prism.LiquidGlassQuality.standard,
    _ => null,
  };

  Future<void> restore() async {
    try {
      final config = await channel.invokeMapMethod<String, Object?>(
        'appearance',
      );
      if (config == null || closed) return;
      final restored = {...defaults, ...config};
      if (mapEquals(appearance, restored)) return;
      appearance = restored;
      notifyListeners();
    } on PlatformException {
      /* Start with the current settings already in memory. */
    }
  }

  // Library view preferences are local to their page. Switching order or
  // layout must not rebuild the dock, host shader or inactive tabs.
  void rememberView(String name, String value) {
    if (appearance[name] == value) return;
    appearance[name] = value;
    unawaited(call('setAppearance', {name: value}));
  }

  String order(String key, Map<String, String> options) {
    final current = appearance[key];
    return current is String && options.containsKey(current)
        ? current
        : options.keys.first;
  }

  Future<void> accent(String? hex) async {
    await call('setAppearance', {'accent': hex});
    if (closed) return;
    if (hex == null) {
      appearance.remove('accent');
    } else {
      appearance['accent'] = hex;
    }
    notifyListeners();
  }

  void set(String name, Object value) {
    appearance = {...appearance, name: value};
    notifyListeners();
    unawaited(call('setAppearance', {name: value}));
  }

  static Future<Object?> call(String command, [RowData? args]) =>
      channel.invokeMethod(command, args);
  static Future<List<RowData>> list(String command, [RowData? args]) async =>
      rowList(await channel.invokeListMethod<Object?>(command, args));

  Future<void> refreshTotals({bool tasksOnly = false}) async {
    try {
      final updated = await channel.invokeMapMethod<String, Object?>(
        tasksOnly ? 'taskStats' : 'stats',
      );
      if (!closed && updated != null) {
        totals.value = tasksOnly ? {...totals.value, ...updated} : updated;
      }
    } on PlatformException {
      /* A subsequent invalidation can retry. */
    }
  }

  Future<void> refreshCollections() async {
    try {
      final updated = await list('collections');
      if (!closed) collections.value = updated;
    } on PlatformException {
      /* Keep the rendered collection list on read failure. */
    }
  }

  static Future<Uint8List?> thumb(int id, String? coverRef) {
    if (id == 0 && coverRef == null) return Future.value();
    final key = coverRef ?? id;
    if (id != 0 && coverRef != null) {
      _thumbAliases.remove(id);
      _thumbAliases[id] = coverRef;
      if (_thumbAliases.length > 192) _thumbAliases.remove(_thumbAliases.keys.first);
    }
    final existing = thumbCache.remove(key);
    final result =
        existing ??
        channel.invokeMethod<Uint8List>('thumb', {
          'id': id,
          if (id == 0) 'key': coverRef,
        });
    thumbCache[key] = result;
    if (existing == null) {
      unawaited(
        result.then<void>(
          (bytes) {
            if (bytes == null && identical(thumbCache[key], result))
              thumbCache.remove(key);
          },
          onError: (Object _) {
            if (identical(thumbCache[key], result)) thumbCache.remove(key);
          },
        ),
      );
    }
    if (thumbCache.length > 96) thumbCache.remove(thumbCache.keys.first);
    return result;
  }

  @override
  void dispose() {
    closed = true;
    midnight?.cancel();
    _lifecycle.dispose();
    channel.setMethodCallHandler(null);
    changes.dispose();
    previews.dispose();
    totals.dispose();
    collections.dispose();
    thumbCache.clear();
    super.dispose();
  }
}

class LibraryApp extends StatefulWidget {
  const LibraryApp({super.key});
  @override
  State<LibraryApp> createState() => _LibraryAppState();
}

class _LibraryAppState extends State<LibraryApp> {
  late final Store store = Store();
  final nav = GlobalKey<NavigatorState>();
  final key = GlobalKey<_ShellState>();
  @override void initState(){
    super.initState();
    store.teach=(details)async{
      final c=nav.currentState?.overlay?.context;
      if(c==null||!c.mounted)return;
      await pushLibraryPage<void>(c,RegionPage241(store,number(details,'id'),player:details));
      if(c.mounted)await Store.call('preview',{...details,'id':details['item']});
    };
    store.inspect=(id){
      final c=nav.currentState?.overlay?.context;
      if(c!=null&&c.mounted)unawaited(_edit231(c,store,[id]));
    };
  }
  static final lightTheme = prism.ThemeData(
    colorScheme: prism.ColorScheme.fromSeed(
      seedColor: const Color(0xff007aff),
      style: prism.ColorStyle.vivid,
    ),
  );
  static final darkTheme = prism.ThemeData(
    colorScheme: prism.ColorScheme.fromSeed(
      seedColor: const Color(0xff007aff),
      brightness: Brightness.dark,
      style: prism.ColorStyle.vivid,
    ),
  );
  @override
  void dispose() {
    store.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: store,
    builder: (context, _) => prism.PrismApp(
      navigatorKey: nav,
      debugShowCheckedModeBanner: false,
      title: 'DouFusion',
      liquidGlass: store.glass,
      localizationsDelegates: const [LibraryUiDelegate()],
      theme: _theme(
        MediaQuery.platformBrightnessOf(context) == Brightness.dark
            ? darkTheme
            : lightTheme,
        store.appearance['accent'],
      ),
      builder: (context, child) => prism.ViewScope(
        size: MediaQuery.sizeOf(context),
        isMobile: true,
        child: _PreviewScope(
          notifier: store.previews,
          child: _sized(context,store.appearance,PrismHaptics(
            enabled: store.yes('haptic'),
            child: store.motion == 'off'
                ? MediaQuery(
                    data: MediaQuery.of(context)
                        .copyWith(disableAnimations: true),
                    child: child!,
                  )
                : child!,
          )),
        ),
      ),
      home: Shell(key: key, store: store),
    ),
  );
}

class Shell extends StatefulWidget {
  const Shell({super.key, required this.store});
  final Store store;
  @override
  State<Shell> createState() => _ShellState();
}

class _ShellState extends State<Shell> with SingleTickerProviderStateMixin {
  late final _pageMotion =
      AnimationController(
        vsync: this,
        value: 1,
        duration: prism.fadeTabDuration,
      )..addStatusListener((status) {
        if (status == AnimationStatus.completed && previousTab != null) {
          setState(() => previousTab = null);
        }
      });
  @override
  void dispose() {
    _pageMotion.dispose();
    super.dispose();
  }

  int tab = 0;
  int? previousTab;
  final active = <int>{0};
  final pages = <int, Widget>{};

  @override
  void didUpdateWidget(Shell oldWidget) {
    super.didUpdateWidget(oldWidget);
    pages.clear();
    if (!store.effects('page')) {
      previousTab = null;
      _pageMotion.stop();
    }
  }

  Store get store => widget.store;
  void select(int next) {
    if (next == tab) return;
    if (store.yes('haptic')) unawaited(Store.call('haptic'));
    setState(() {
      previousTab = store.effects('page') ? tab : null;
      tab = next;
      active.add(next);
    });
    if (store.effects('page')) {
      _pageMotion.duration = store.motion == 'fast'
          ? const Duration(milliseconds: 90)
          : prism.fadeTabDuration;
      _pageMotion.forward(from: 0);
    }
  }

  Widget page(int index) => switch (index) {
    0 => _Shelf(store, select),
    1 => _TagShelf(store, select),
    2 => _Tasks231(store, docked:true),
    _ => _TasteShelf(store),
  };

  @override
  Widget build(BuildContext context) {
    final colors = prism.Theme.of(context).colorScheme;
    final dock = store.effects('lens') && store.motion == 'full'
        ? prism.LiquidGlassScope(
            enabled: store.glass != null && store.yes('dock'),
            quality: store.glass ?? prism.LiquidGlassQuality.standard,
            child: prism.NavigationDock(
              destinations: [
                for (int i = 0; i < tabNames.length; i++)
                  prism.NavigationDockDestination(
                    glyph: tabIcons[i],
                    label: tabNames[i],
                  ),
              ],
              selectedIndex: tab,
              onSelected: select,
            ),
          )
        : flatDock(colors);

    return ColoredBox(
      color: prism.SurfaceLevel.page.colorOf(colors),
      child: Stack(
        alignment: Alignment.bottomCenter,
        children: [
          SafeArea(
            bottom: false,
            child: Stack(
              fit: StackFit.expand,
              children: [
                for (final i in [...active.where((i) => i != tab), tab])
                  Offstage(
                    key: ValueKey(i),
                    offstage:
                        i != tab &&
                        !(i == previousTab && store.effects('page')),
                    child: IgnorePointer(
                      ignoring: i != tab,
                      child: ExcludeSemantics(
                        excluding: i != tab,
                        child: prism.FadeThroughTransition(
                          animation: i == tab && store.effects('page')
                              ? _pageMotion
                              : kAlwaysCompleteAnimation,
                          secondaryAnimation: kAlwaysDismissedAnimation,
                          child: TickerMode(
                            enabled: i == tab,
                            child: pages.putIfAbsent(i, () => page(i)),
                          ),
                        ),
                      ),
                    ),
                  ),
              ],
            ),
          ),
          if (store.glass != null && store.yes('dock'))
            Positioned(
              left: 0,
              right: 0,
              bottom: 0,
              height: prism.NavigationDock.insetOf(context) + 16,
              child: IgnorePointer(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [
                        for (final a in const [0.0, .48, .72, .94, 1.0])
                          prism.SurfaceLevel.page
                              .colorOf(colors)
                              .withValues(alpha: a),
                      ],
                      stops: const [0, .18, .5, .79, 1],
                    ),
                  ),
                ),
              ),
            ),
          if (store.motion == 'off')
            dock
          else
            prism.AnimatedVisibility.bottomNavigation(
              visible: true,
              child: dock,
            ),
        ],
      ),
    );
  }

  Widget flatDock(prism.ColorScheme colors) {
    Widget item(int index) {
      final selected = index == tab;
      final ink = selected ? colors.primary : colors.onSurfaceVariant;
      return Expanded(
        child: Semantics(
          selected: selected,
          button: true,
          child: GestureDetector(
            onTap: () => select(index),
            behavior: HitTestBehavior.opaque,
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 8),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  GlyphIcon(tabIcons[index], color: ink),
                  const SizedBox(height: 3),
                  Text(
                    tabNames[index],
                    style: TextStyle(
                      fontSize: prism.AppTextStyle.caption2.size,
                      color: ink,
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
    }

    Widget nav = Row(children: List.generate(tabNames.length, item));
    if (store.glass != null && store.yes('dock')) {
      nav = prism.LiquidGlass(
        style: prism.LiquidGlassStyle.pill(colors),
        child: nav,
      );
    } else {
      nav = DecoratedBox(
        decoration: ShapeDecoration(
          shape: prism.AppShape.full,
          color: colors.surfaceContainerHighest,
        ),
        child: nav,
      );
    }
    return SafeArea(
      top: false,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(12, 0, 12, 10),
        child: nav,
      ),
    );
  }
}

String label(RowData row, String key, [String fallback = '']) {
  final value = row[key] as String?;
  return value == null || value.trim().isEmpty ? fallback : value;
}

int number(RowData row, String key) => (row[key] as num?)?.toInt() ?? 0;
String fileSize(int bytes) {
  if (bytes >= 1 << 30) return '${(bytes / (1 << 30)).toStringAsFixed(2)} GiB';
  if (bytes >= 1 << 20) return '${(bytes / (1 << 20)).toStringAsFixed(2)} MiB';
  if (bytes >= 1 << 10) return '${(bytes / (1 << 10)).toStringAsFixed(1)} KiB';
  return '$bytes B';
}

String date(int ms) {
  if (ms <= 0) return '—';
  final time = DateTime.fromMillisecondsSinceEpoch(
    ms < 100000000000 ? ms * 1000 : ms,
  ).toLocal();
  return '${time.year}.${time.month.toString().padLeft(2, '0')}.${time.day.toString().padLeft(2, '0')}';
}

Future<void> action(BuildContext context, String name, [RowData? args]) async {
  try {
    await Store.call(name, args);
  } on PlatformException catch (error) {
    if (context.mounted)
      await modal(context, title: '操作未完成', message: error.message ?? '请重试');
  }
}

Widget dialogAction<T>(BuildContext context, String title, [T? result]) =>
    prism.TextButton(
      onPressed: () => Navigator.pop<T>(context, result),
      child: Text(title),
    );

Future<T?> modal<T>(
  BuildContext context, {
  Store? store,
  required String title,
  String? message,
  Widget? content,
  List<Widget>? actions,
}) {
  final buttons = actions ?? [dialogAction(context, '好')];
  final body = content ?? (message == null ? null : Text(message));
  if (store != null && store.effects('dialog')) {
    return prism.showFloatingDialog<T>(
      context: context,
      child: prism.AlertDialog(
        title: title,
        child: body,
        actions: buttons,
        hasFields: content != null,
      ),
    );
  }
  return showGeneralDialog<T>(
    context: context,
    barrierDismissible: true,
    barrierLabel: '关闭',
    barrierColor: prism.Theme.of(context).colorScheme.alertScrim,
    transitionDuration: Duration.zero,
    pageBuilder: (context, _, _) => Center(
      child: prism.LiquidGlassScope(
        enabled: false,
        child: prism.AlertDialog(title: title, child: body, actions: buttons),
      ),
    ),
  );
}

Widget command(Store store, String title, Glyph glyph, VoidCallback invoke) =>
    store.effects('press') && store.motion == 'full'
    ? prism.TonalButton(glyph: glyph, label: title, onPressed: invoke)
    : prism.TextButton(onPressed: invoke, child: Text(title));

class Header extends StatelessWidget implements PreferredSizeWidget {
  const Header(
    this.title, {
    super.key,
    this.back = false,
    this.actions = const [],
  });
  final String title;
  final bool back;
  final List<Widget> actions;

  @override
  Size get preferredSize => const Size.fromHeight(pageToolbarHeight);

  @override
  Widget build(BuildContext context) => prism.ScaffoldBar(
    isCompact: false,
    listenable: libraryBarIdle,
    loading: libraryBarNotLoading,
    builder: (context) => prism.AppBar(
      leading: back
          ? prism.IconButton(
              onPressed: () => Navigator.maybePop(context),
              tooltip: '返回',
              icon: const GlyphIcon(Glyphs.arrowBack),
            )
          : null,
      title: Text(title),
      actions: actions,
    ),
  );
}

class LibraryDisclosure extends StatelessWidget {
  const LibraryDisclosure({
    super.key,
    required this.store,
    required this.open,
    required this.builder,
  });
  final Store store;
  final bool open;
  final WidgetBuilder builder;

  @override
  Widget build(BuildContext context) {
    if (store.motion == 'off' || MediaQuery.disableAnimationsOf(context)) {
      return open ? builder(context) : const SizedBox.shrink();
    }
    return TweenAnimationBuilder<double>(
      tween: Tween(end: open ? 1 : 0),
      duration: store.motion == 'fast'
          ? const Duration(milliseconds: 120)
          : const Duration(milliseconds: 250),
      curve: Curves.easeOutCubic,
      child: Builder(builder: builder),
      builder: (context, value, child) {
        if (value == 0) return const SizedBox.shrink();
        return IgnorePointer(
          ignoring: !open,
          child: ExcludeSemantics(
            excluding: !open,
            child: ClipRect(
              child: Align(
                alignment: Alignment.topCenter,
                heightFactor: value,
                child: child,
              ),
            ),
          ),
        );
      },
    );
  }
}

class Dashboard extends StatelessWidget {
  const Dashboard({super.key, required this.store, required this.show});
  final Store store;
  final ValueChanged<int> show;
  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      _Top(
        Navigator.canPop(context) ? '媒体库' : 'DouFusion',
        back:Navigator.canPop(context),
        actions: [
          prism.TextButton(
            onPressed: () => submitLink(context),
            child: const Text('解析链接'),
          ),
          ValueListenableBuilder(
            valueListenable: store.totals,
            builder: (c, row, _) {
              final failed = number(row, 'failed'),
                  active = number(row, 'active');
              return Stack(
                children: [
                  _round(
                    c,
                    '下载队列',
                    const GlyphIcon(AppGlyphs.cloudDownload),
                    () => pushLibraryPage<void>(
                      c,
                      DownloadQueuePage(store: store, failed: failed > 0),
                    ),
                  ),
                  if (failed + active > 0)
                    Positioned(
                      top: 0,
                      right: 0,
                      child: IgnorePointer(
                        child: DecoratedBox(
                          decoration: BoxDecoration(
                            color: failed > 0 ? _ink(c).error : _ink(c).primary,
                            shape: BoxShape.circle,
                          ),
                          child: Padding(
                            padding: const EdgeInsets.all(4),
                            child: Text(
                              '${failed > 0 ? failed : active}',
                              style: TextStyle(
                                fontSize: 11,
                                color: failed > 0
                                    ? _ink(c).onError
                                    : _ink(c).onPrimary,
                              ),
                            ),
                          ),
                        ),
                      ),
                    ),
                ],
              );
            },
          ),
        ],
      ),
      Expanded(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 110),
          children: [
            GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () => pushLibraryPage<void>(
                context,
                WorkPage(store: store, searchMode: true),
              ),
              child: ExcludeFocus(
                child: IgnorePointer(
                  child: _search(context, store, '搜索作品、博主或标签', (_) {}),
                ),
              ),
            ),
            const SizedBox(height: 8),
            ValueListenableBuilder(
              valueListenable: store.totals,
              builder: (c, data, _) => _panel(
                c,
                Row(
                  children: [
                    for (final (k, name, i) in [
                      ('works', '作品', 1),
                      ('creators', '博主', 2),
                      ('bytes', '存储占用', 0),
                    ]) ...[
                      if (i != 1)
                        SizedBox(
                          height: 32,
                          width: 1,
                          child: ColoredBox(
                            color: _ink(c).onSurface.withValues(alpha: .13),
                          ),
                        ),
                      Expanded(
                        child: _touch(
                          Padding(
                            padding: const EdgeInsets.symmetric(
                              vertical: 10,
                              horizontal: 4,
                            ),
                            child: Column(
                              children: [
                                FittedBox(
                                  fit: BoxFit.scaleDown,
                                  child: Text(
                                    data.isEmpty
                                        ? '—'
                                        : i == 0
                                        ? fileSize(number(data, k))
                                        : '${number(data, k)}',
                                    style: prism.AppTextStyle.title3.of(c).copyWith(fontSize:21,fontWeight:FontWeight.w600),
                                  ),
                                ),
                                Text(
                                  name,
                                  style: prism.AppTextStyle.footnote
                                      .of(c)
                                      .copyWith(
                                        color: _ink(c).onSurfaceVariant,
                                      ),
                                ),
                              ],
                            ),
                          ),
                          () => i == 0 ? storage(c, data) : show(i),
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
            _heading(
              context,
              '智能分组',
              icon: AppGlyphs.layers,
              action: Row(mainAxisSize:MainAxisSize.min,children:[_jump('编辑',()=>_editHome(context,store)),_jump('全部', () => _center(context, store))]),
            ),
            _HomeGroups(store),
            _TaskSummary231(store),
            _heading(context, '最近下载', action: _jump('全部资源', () => show(1))),
            Recent(store: store),
            _heading(context, '最近下载的博主', action: _jump('全部', () => show(2))),
            _PeopleStrip(store),
            _heading(context, '收藏夹', action: _jump('全部收藏', () => show(3))),
            ValueListenableBuilder(
              valueListenable: store.collections,
              builder: (c, rows, _) => Wrap(
                spacing: 8,
                children: [
                  for (final r in rows.take(5))
                    prism.Chip(
                      label: label(r, 'name'),
                      onPressed: () => openCollection(c, store, r),
                    ),
                ],
              ),
            ),
          ],
        ),
      ),
    ],
  );
  void storage(BuildContext c, RowData data) => prism.showSheet<void>(
    context: c,
    builder: (s) => ListView(
      padding: const EdgeInsets.all(18),
      children: [
        _heading(s, '媒体占用 · ${fileSize(number(data, "bytes"))}'),
        for (final (key, title, count, size) in const [
          ('video', '视频', 'videos', 'videoBytes'),
          ('photosOnly', '静态作品', 'photoWorks', 'photoBytes'),
          ('motion', '实况与混合', 'lives', 'motionBytes'),
          ('image', '单图', 'images', ''),
          ('album', '图集', 'albums', ''),
          ('comment', '评论媒体', 'comments', ''),
        ])
          LibraryRow(
            title: Text('$title · ${number(data, count)} 件'),
            trailing: size.isEmpty ? null : Text(fileSize(number(data, size))),
            onTap: () {
              Navigator.pop(s);
              pushLibraryPage<void>(
                c,
                WorkPage(store: store, initialKind: key, title: title),
              );
            },
          ),
        const Text('单图、图集及评论与上方分类可能重合，总数按作品计算。'),
      ],
    ),
  );
  Future<void> submitLink(BuildContext context) async {
    unawaited(Store.call('prepareLinkParser'));
    final watch = Stopwatch();
    final value = await askText(
      context,
      store,
      '解析作品链接',
      '粘贴抖音或 TikTok 分享链接',
      '',
      watch.start,
    );
    if (value != null && context.mounted)
      await LinkWorkPage.open(context, store, value, watch);
  }
}

class Recent extends StatefulWidget {
  const Recent({super.key, required this.store});
  final Store store;
  @override
  State<Recent> createState() => _RecentState();
}

class _RecentState extends State<Recent> {
  Future<List<RowData>>? recent;
  @override
  void initState() {
    super.initState();
    widget.store.changes.addListener(onChange);
    recent = widget.store.initialRecent;
  }

  void onChange() {
    if (widget.store.changes.value.contains('resources')) refresh();
  }

  void refresh() => setState(() {
    recent = Store.list('recent');
  });
  @override
  void dispose() {
    widget.store.changes.removeListener(onChange);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => FutureBuilder(
    future: recent,
    builder: (context, snap) {
      if (snap.hasError)
        return prism.TextButton(
          onPressed: refresh,
          child: const Text('读取失败，重试'),
        );
      if (!snap.hasData) return const prism.LinearProgressIndicator();
      final data = snap.data!;
      if (data.isEmpty)
        return const Padding(
          padding: EdgeInsets.symmetric(vertical: 20),
          child: Text('暂无已保存作品'),
        );
      final w = (MediaQuery.sizeOf(context).width - 32) / 3;
      return SizedBox(
        height: w * 1.37 + 30,
        child: ListView.separated(
          scrollDirection: Axis.horizontal,
          itemCount: data.length,
          separatorBuilder: (_, _) => const SizedBox(width: 4),
          itemBuilder: (c, i) {
            final row = data[i];
            return SizedBox(
              width: w,
              child: Column(
                children: [
                  Expanded(
                    child: _Poster(
                      row,
                      () => openLocalWork(context, widget.store, row),
                    ),
                  ),
                  const SizedBox(height: 4),
                  _one(
                    label(row, 'title', '作品'),
                    style: prism.AppTextStyle.footnote.of(c),
                  ),
                ],
              ),
            );
          },
        ),
      );
    },
  );
}

class _PeopleStrip extends StatefulWidget {
  const _PeopleStrip(this.store);
  final Store store;
  @override
  State<_PeopleStrip> createState() => _PeopleStripState();
}

class _PeopleStripState extends State<_PeopleStrip> {
  Future<List<RowData>> load() =>
      Store.list('creators', {'home': true, 'sort': 'home'});
  late Future<List<RowData>> people = load();
  @override
  void initState() {
    super.initState();
    widget.store.changes.addListener(update);
  }

  void update() {
    if (widget.store.changes.value.contains('resources'))
      setState(() {
        people = load();
      });
  }

  @override
  void dispose() {
    widget.store.changes.removeListener(update);
    super.dispose();
  }

  @override
  Widget build(BuildContext c) => FutureBuilder(
    future: people,
    builder: (c, s) {
      final rows = s.data ?? [];
      if (rows.isEmpty) return Text(s.hasError ? '博主读取失败' : '暂无已保存博主');
      final w = (MediaQuery.sizeOf(c).width - 24) / 5;
      return SizedBox(
        height: w + 26,
        child: ListView.builder(
          scrollDirection: Axis.horizontal,
          itemCount: rows.length,
          itemBuilder: (c, i) {
            final row = rows[i];
            return SizedBox(
              width: w,
              child: _touch(
                Column(
                  children: [
                    LibraryAvatar(url: _avatar(row), size: (w - 12).clamp(40,62).toDouble()),
                    const SizedBox(height: 4),
                    _one(
                      label(row, 'name', '昵称缺失'),
                      style: prism.AppTextStyle.footnote.of(c),
                    ),
                  ],
                ),
                () => _creator(c, widget.store, row),
              ),
            );
          },
        ),
      );
    },
  );
}

Uri? _avatar(RowData row) {
  final uri = Uri.tryParse(label(row, 'avatar'));
  return uri?.isScheme('https') == true ? uri : null;
}

void _creator(BuildContext c, Store store, RowData row) =>
    pushLibraryPage<void>(
      c,
      WorkPage(
        store: store,
        author: label(row, 'key'),
        title: label(row, 'name', '博主作品'),
        creator: row,
      ),
    );

ImageFrameBuilder? _onDisplay(VoidCallback? notify) {
  if(notify==null)return null;
  return (context,child,frame,sync) {
    if(frame==0) WidgetsBinding.instance.addPostFrameCallback((_){
      if(context.mounted)notify();
    });
    return child;
  };
}
// Only mounted covers depend on preview completion. The paged queries,
// sorting and scroll positions do not depend on the thumbnail bytes.
class _PreviewScope extends InheritedNotifier<ValueNotifier<int>> {
  const _PreviewScope({required super.notifier, required super.child});
}

class Art extends StatelessWidget {
  const Art(this.id, {super.key, this.coverRef, this.fit = BoxFit.cover, this.onDisplayed, this.next});
  final Widget? next;
  // Only mount another matching cover after the requested one has failed to load.
  static Art tag(RowData row) {
    final other = number(row,'alternate'), third = number(row,'nextCover');
    return Art(number(row,'cover'), next: other > 0 ? Art(other, next: third > 0 ? Art(third) : null) : null);
  }
  final VoidCallback? onDisplayed;
  final int id;
  final String? coverRef;
  final BoxFit fit;
  @override
  Widget build(BuildContext context) {
    context.dependOnInheritedWidgetOfExactType<_PreviewScope>();
    return _cover();
  }

  Widget _cover() => FutureBuilder<Uint8List?>(
    key: ValueKey((id,coverRef)),
    future: Store.thumb(id, coverRef),
    builder: (context, snap) {
      if (snap.data case final bytes?)
        return Image.memory(
          bytes,
          fit: fit,
          frameBuilder: _onDisplay(onDisplayed),
          errorBuilder: (c, error, stack) => next ?? const Center(child:GlyphIcon(AppGlyphs.resources)),
          filterQuality: FilterQuality.low,
          width: double.infinity,
          height: double.infinity,
        );
      if (snap.connectionState == ConnectionState.done && next != null) return next!;
      return ColoredBox(
        color: prism.Theme.of(context).colorScheme.surfaceContainerHighest,
        child: Center(
          child: snap.hasError
              ? LayoutBuilder(
                  builder: (context, bounds) {
                    if (bounds.maxWidth < 100 || bounds.maxHeight < 65)
                      return const GlyphIcon(AppGlyphs.resources);
                    final error = snap.error;
                    return Text(
                      error is PlatformException && error.code == 'unavailable'
                          ? '原位置不可访问\n打开作品可重新关联'
                          : '暂时无法预览',
                      textAlign: TextAlign.center,
                      style: prism.AppTextStyle.footnote.of(context),
                    );
                  },
                )
              : const GlyphIcon(AppGlyphs.resources, size: 24),
        ),
      );
    },
  );
}

bool _compactCaption(BuildContext context) =>
    MediaQuery.sizeOf(context).width < 350 ||
    MediaQuery.textScalerOf(context).scale(14) > 17;

class WorkTile extends StatelessWidget {
  const WorkTile({
    super.key,
    required this.row,
    required this.grid,
    required this.open,
    this.hold,
    this.selected = false,
    this.byPublication = false,
    this.more,
  });
  final RowData row;
  final bool grid;
  final bool selected, byPublication;
  final VoidCallback open;
  final VoidCallback? hold;
  final Widget? more;
  @override
  Widget build(BuildContext context) {
    final kind = mediaTypes[label(row, 'kind')] ?? '媒体';
    final count = number(row, 'count');
    final source = row['comment'] == true ? '评论 · ' : '';
    final hit = _map(row['match']);
    final analysis = label(row,'analysis','未分析');
    final badge = hit.isNotEmpty
        ? '${hit["tag"]} · ${_point(hit)}'
        : '$source$kind${count > 1 ? ' $count' : ''}';
    final bytes = number(row, 'size');
    final author = label(row, 'author');
    final size = bytes > 0 ? fileSize(bytes) : '';
    final when = number(row, byPublication ? 'published' : 'saved');
    final colors = prism.Theme.of(context).colorScheme;
    final sub = prism.AppTextStyle.footnote
        .of(context)
        .copyWith(color: colors.onSurfaceVariant);
    final heading = prism.AppTextStyle.subheadline.of(
      context,
      emphasized: true,
    );
    final lineHeight =
        MediaQuery.textScalerOf(context).scale(heading.fontSize ?? 15) *
        (heading.height ?? 1.35);
    final dateText = when > 0 ? date(when) : (byPublication ? '发布时间未知' : '');
    final text = Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      mainAxisSize: MainAxisSize.min,
      children: [
        SizedBox(
          height: grid ? (lineHeight * 2).ceilToDouble() + 2 : null,
          child: Text(
            label(row, 'title', '未填写作品描述'),
            maxLines: grid ? 2 : 1,
            overflow: TextOverflow.ellipsis,
            style: heading,
          ),
        ),
        const SizedBox(height: 4),
        if (grid && _compactCaption(context)) ...[
          Text(
            byPublication ? dateText : author,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: sub,
          ),
          if (size.isNotEmpty)
            Text(
              size,
              style: prism.AppTextStyle.caption2
                  .of(context)
                  .copyWith(color: colors.onSurfaceVariant),
              textAlign: TextAlign.end,
            ),
        ] else if (grid)
          Row(
            children: [
              Expanded(
                child: Text(
                  byPublication ? dateText : author,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: sub,
                ),
              ),
              if (size.isNotEmpty) ...[
                const SizedBox(width: 5),
                Text(
                  size,
                  style: prism.AppTextStyle.caption2
                      .of(context)
                      .copyWith(color: colors.onSurfaceVariant),
                ),
              ],
            ],
          )
        else ...[
          if (author.isNotEmpty)
            Text(
              author,
              style: sub,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          const SizedBox(height: 2),
          Wrap(
            spacing: 8,
            runSpacing: 2,
            children: [
              for (final item in [badge, size, dateText,analysis])
                if (item.isNotEmpty) Text(item, style: sub),
            ],
          ),
        ],
      ],
    );
    final art = hit.isNotEmpty
        ? _frame(hit)
        : Art(number(row, 'id'), coverRef: row['coverRef'] as String?);
    final actionIcon = selected
        ? prism.Surface(
            color: colors.surfaceContainerHighest,
            shape: prism.AppShape.circle,
            child: const Padding(
              padding: EdgeInsets.all(7),
              child: GlyphIcon(Glyphs.check, size: 18),
            ),
          )
        : more;
    return GestureDetector(
      onLongPress: hold,
      child: prism.Card(
        isSelected: selected,
        onPressed: open,
        padding: EdgeInsets.zero,
        child: grid
            ? ClipPath(
                clipper: ShapeBorderClipper(shape: prism.AppShape.lg),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Expanded(
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          art,
                          Positioned(
                            left: 8,
                            right: 8,
                            bottom: 8,
                            child: Align(
                              alignment: Alignment.centerLeft,
                              child: prism.Surface(
                                shape: prism.AppShape.full,
                                color: colors.surfaceContainerHighest,
                                child: Padding(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 8,
                                    vertical: 3,
                                  ),
                                  child: Row(mainAxisSize:MainAxisSize.min,children:[Flexible(child: Text(badge,
                                    style: prism.AppTextStyle.caption2.of(
                                      context,
                                      emphasized: true,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  )), Flexible(child:_one(" · $analysis",style:prism.AppTextStyle.caption2.of(context)))]),
                                ),
                              ),
                            ),
                          ),
                          if (actionIcon != null)
                            Positioned(top: 4, right: 4, child: actionIcon),
                        ],
                      ),
                    ),
                    Padding(padding: const EdgeInsets.all(10), child: text),
                  ],
                ),
              )
            : prism.ListRow(
                horizontalTitleGap: 12,
                minVerticalPadding: 11,
                leading: SizedBox.square(
                  dimension: 60,
                  child: LibraryClip(child: art),
                ),
                title: text,
                trailing: actionIcon,
              ),
      ),
    );
  }
}

Future<String?> askText(
  BuildContext context,
  Store store,
  String title,
  String hint, [
  String initial = '',
  VoidCallback? onConfirm,
]) async {
  var value = initial;
  void confirm(String input) {
    final text = input.trim();
    if (text.isEmpty) return;
    onConfirm?.call();
    Navigator.pop(context, text);
  }

  return modal<String>(
    context,
    store: store,
    title: title,
    content: LibraryPromptField(
      initialValue: initial,
      autofocus: true,
      hint: hint,
      onChanged: (input) => value = input,
      onSubmitted: confirm,
    ),
    actions: [
      dialogAction(context, '取消'),
      prism.FilledButton(
        onPressed: () => confirm(value),
        child: const Text('确定'),
      ),
    ],
  );
}

class PageFeed extends ChangeNotifier {
  PageFeed(
    this.store,
    this.endpoint,
    this.nearEnd,
    this.invalidates, {
    this.filter,
  }) {
    store.changes.addListener(onChange);
    scroll.addListener(onScroll);
    reload();
  }

  final Store store;
  final String endpoint;
  final double nearEnd;
  final bool Function(Set<String>) invalidates;
  final RowData Function()? filter;
  final scroll = ScrollController();
  final search = TextEditingController();
  Timer? debounce;
  final List<RowData> rows = [];
  bool busy = false;
  bool ended = false;
  bool disposed = false;
  bool failed = false;
  bool _retryVisible=false;
  int generation = 0;
  RowData params = {};
  bool needsReset = false;
  bool visible = true;
  bool dirty = false;

  final _stale=<int>{};
  final _durationPages = <int>{};
  void onChange() {
    final event = store.changes.value;
    if (!invalidates(event)) {
      if (endpoint == 'works' &&
          (event.contains('preview_frames') || event.contains('preview_ready'))) {
        if (event.any((e) => e.startsWith('preview:')) && !event.contains('preview_ready')) {
          for (var i = 0; i < rows.length; i++) {
            if (event.contains("preview:${rows[i]['id']}") && rows[i]['kind']=='video' &&
                number(rows[i], 'duration') == 0) _durationPages.add(i-i%40);
          }
        } else {
          for (var i = 0; i < rows.length; i += 40) {
            _durationPages.add(i);
          }
        }
        if (visible && _durationPages.isNotEmpty) notifyListeners();
      }
      return;
    }
    if (visible) {
      invalidate();
    } else {
      dirty = true;
    }
  }

  void setVisible(bool value) {
    visible = value;
    if (!visible || !dirty) return;
    dirty = false;
    invalidate();
  }

  // Never collapse a long list to the first page for a background annotation.
  // Re-read only pages built by the viewport, including its small cache extent.
  void invalidate(){
    if(rows.length<=40 || needsReset){
      reload(preserve:true);
      return;
    }
    ++generation;
    _retryVisible=failed=busy=false;
    for(int i=0;i<rows.length;i+=40){_stale.add(i);}
    notifyListeners();
  }

  // Covers can finish after the feed and the tags. Fetch only missing
  // durations for a mounted page without invalidating the media query.
  Future<void> _durations(int start) async {
    final token = generation;
    final page = rows.skip(start).take(40).where(
      (row) => row['kind'] == 'video' && number(row, 'duration') == 0,
    ).toList();
    if (page.isEmpty) return;
    try {
      final updates = await Store.list('previewDurations', {
        'ids': [for (final row in page) number(row, 'id')],
      });
      if (disposed || token != generation || updates.isEmpty) return;
      final durations = {for (final row in updates) row['root']: row['ms']};
      for (final row in page) {
        if (durations.containsKey(row['id'])) row['duration'] = durations[row['id']];
      }
      notifyListeners();
    } on PlatformException catch (error) {
      debugPrint('预览时长读取失败 ${error.code}');
    }
  }

  void shown(int index){
    final start=index-index%40;
    if (_durationPages.remove(start) && !_stale.contains(start)) {
      unawaited(_durations(start));
    }
    if(_stale.isEmpty)return;
    if(!_stale.remove(start))return;
    final token=generation;
    scheduleMicrotask(() async{
      if(disposed||token!=generation||start>=rows.length)return;
      try{
        final page=await Store.list(endpoint,{...params,'offset':start});
        if(disposed||token!=generation||start>=rows.length)return;
        final tail=start+40>=rows.length;
        if(tail||page.length<40){
          rows.replaceRange(start,rows.length,page);
          _stale.removeWhere((i)=>i>=rows.length);
          ended=page.length<40;
        }else{
          rows.setRange(start,start+40,page);
        }
      }on PlatformException{
        if(disposed||token!=generation)return;
        _retryVisible=failed=true;
      }
      notifyListeners();
    });
  }

  void resetView() {
    reload(preserve: true);
    if (scroll.hasClients && scroll.offset != 0) scroll.jumpTo(0);
  }

  void onScroll() {
    if (!failed&&scroll.position.extentAfter < nearEnd) unawaited(more());
  }

  void onSearch(String _) {
    debounce?.cancel();
    debounce = Timer(const Duration(milliseconds: 220), resetView);
  }

  void reload({bool preserve = false}) {
    debounce?.cancel();
    ++generation;
    _stale.clear();
    _durationPages.clear();
    _retryVisible=false;
    params = {...?filter?.call(), 'q': search.text.trim()};
    needsReset = true;
    ended = false;
    busy = false;
    failed = false;
    if (!preserve) rows.clear();
    unawaited(more());
  }

  Future<void> more() async {
    if (busy || ended || disposed) return;
    final token = generation;
    final current = params;
    final reset = needsReset;
    final offset = reset ? 0 : rows.length;
    final before = store.previews.value;
    busy = true;
    failed = false;
    notifyListeners();
    try {
      final result = await Store.list(endpoint, {...current, 'offset': offset});
      if (disposed || generation != token) return;
      if (!reset && offset!=rows.length) return;
      if (reset) rows.clear();
      needsReset = false;
      rows.addAll(result);
      if (endpoint == 'works' && before != store.previews.value) {
        _durationPages.add(offset);
      }
      ended = result.length < 40;
    } on PlatformException {
      if (disposed || generation != token) return;
      failed = true;
    } finally {
      if (!disposed && generation == token) {
        busy = false;
        notifyListeners();
      }
    }
  }

  @override
  void dispose() {
    disposed = true;
    store.changes.removeListener(onChange);
    debounce?.cancel();
    scroll.dispose();
    search.dispose();
    super.dispose();
  }
}

/// One viewport per feed. Filters can scroll away on a small screen, and
/// only the result slivers are invalidated when the next page arrives.
class _LibraryFeed extends StatelessWidget {
  const _LibraryFeed({
    required this.feed,
    required this.empty,
    required this.tile,
    this.controls = const [],
    this.grid = false,
    this.dense = false,
    this.wall = false,
    this.docked = false,
  });
  final PageFeed feed;
  final String empty;
  final IndexedWidgetBuilder tile;
  final List<Widget> controls;
  final bool grid, docked, dense, wall;

  @override
  Widget build(BuildContext context) {
    final scale = MediaQuery.textScalerOf(context).scale(14) / 14;
    Widget visibleTile(BuildContext c,int i){feed.shown(i);return tile(c,i);}
    return Expanded(
      child: CustomScrollView(
        controller: feed.scroll,
        slivers: [
          if (controls.isNotEmpty)
            SliverToBoxAdapter(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: controls,
              ),
            ),
          ListenableBuilder(
            listenable: feed,
            builder: (context, _) {
              final missing = feed.rows.isEmpty;
              Widget footer() => feed.busy
                  ? const prism.ActivityIndicator()
                  : feed.failed
                  ? prism.TextButton(
                      onPressed: missing||feed._retryVisible ? feed.invalidate : feed.more,
                      child: Text(missing ? '读取失败，重试' : '加载失败，重试'),
                    )
                  : Text(
                      empty,
                      textAlign: TextAlign.center,
                      style: prism.AppTextStyle.subheadline
                          .of(context)
                          .copyWith(
                            color: prism.Theme.of(context)
                                .colorScheme
                                .onSurfaceVariant,
                          ),
                    );
              if (missing)
                return SliverFillRemaining(
                  hasScrollBody: false,
                  child: Center(child: footer()),
                );
              return SliverMainAxisGroup(
                slivers: [
                  SliverPadding(
                    padding: dense
                        ? const EdgeInsets.fromLTRB(5, 4, 5, 0)
                        : const EdgeInsets.fromLTRB(12, 4, 12, 0),
                    sliver: dense
                        ? SliverGrid.builder(
                            gridDelegate:
                                const SliverGridDelegateWithFixedCrossAxisCount(
                                  crossAxisCount: 3,
                                  childAspectRatio: .8,
                                  mainAxisSpacing: 4,
                                  crossAxisSpacing: 4,
                                ),
                            itemCount: feed.rows.length,
                            itemBuilder: visibleTile,
                          )
                        : grid
                        ? SliverGrid.builder(
                            gridDelegate:
                                SliverGridDelegateWithMaxCrossAxisExtent(
                                  maxCrossAxisExtent: 230,
                                  childAspectRatio: wall ? .80 : _compactCaption(context)
                                      ? (scale > 1.4 ? 0.49 : 0.60)
                                      : 0.735,
                                  crossAxisSpacing: 10,
                                  mainAxisSpacing: 10,
                                ),
                            itemCount: feed.rows.length,
                            itemBuilder: visibleTile,
                          )
                        : SliverPrismList(
                            gap: 8,
                            itemCount: feed.rows.length,
                            itemBuilder: visibleTile,
                          ),
                  ),
                  if (feed.busy || feed.failed)
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.only(top: 12),
                        child: Center(child: footer()),
                      ),
                    ),
                  SliverToBoxAdapter(
                    child: SizedBox(height: docked ? prism.NavigationDock.insetOf(context)+24 : 28),
                  ),
                ],
              );
            },
          ),
        ],
      ),
    );
  }
}

class _OrderMenu extends StatelessWidget {
  const _OrderMenu(this.store, this.options, this.value, this.onSelected);
  final Store store;
  final Map<String, String> options;
  final String value;
  final ValueChanged<String> onSelected;
  @override
  Widget build(BuildContext context) => MenuButton(
    store: store,
    label: options[value],
    items: [
      for (final entry in options.entries)
        prism.PopupMenuItem(
          label: entry.value,
          checked: value == entry.key,
          onPressed: () {
            if (value != entry.key) onSelected(entry.key);
          },
        ),
    ],
  );
}

Widget _section(String title, {Glyph? glyph, Widget? action}) =>
    prism.InfoHeader(
      info: prism.Info(label: title, glyph: glyph),
      padding: EdgeInsets.fromLTRB(
        4,
        action == null ? 18 : 20,
        0,
        action == null ? 8 : 12,
      ),
      actions: [if (action != null) action],
    );

class WorkPage extends StatefulWidget {
  const WorkPage({
    super.key,
    required this.store,
    this.author = '',
    this.initialKind = '',
    this.select = false,
    this.searchMode = false,
    this.initialRule = const {},this.shortcut=const {},
    this.orderIds,
    this.nested = false,
    this.collection = 0,
    this.title = '资源',
    this.creator,
  });
  final Store store;
  final String author, title, initialKind;
  final bool searchMode, nested, select;
  final RowData initialRule,shortcut;
  final List<int>? orderIds;
  final int collection;
  final RowData? creator;
  @override
  State<WorkPage> createState() => _WorkPageState();
}

class _WorkPageState extends State<WorkPage> {
  bool searching = false;
  late RowData visual = widget.initialRule;
  late bool multi = widget.select;
  bool get standalone =>
      widget.nested ||
      widget.searchMode ||
      widget.initialRule.isNotEmpty ||
      widget.collection != 0 ||
      widget.author.isNotEmpty ||
      widget.initialKind.isNotEmpty;
  final chosen = <int, String>{};
  late String kind = widget.initialKind;
  static const orders = {
    'saved': '最近下载',
    'oldest': '最早下载',
    'published': '最近发布',
    'publishedOldest': '最早发布',
    'size': '体积从大到小',
    'smallest': '体积从小到大',
  };
  late String sort = label(widget.shortcut,'sort',store.order('workOrder', orders));

  int days = 0;

  void refilter(VoidCallback update) {
    setState(update);
    feed.resetView();
  }

  void chooseKind(String next) {
    if (kind != next) refilter(() => kind = next);
  }

  late String author = widget.author;
  late String layout = label(widget.shortcut,'layout',label(store.appearance, 'workLayout', 'dense'));
  bool get grid => layout != 'list';
  RowData get scope => {
    if (widget.orderIds != null) 'orderIds': widget.orderIds,
    'kind': kind,
    'author': author,
    'collection': widget.collection,
    'days': days,
    'q': feed.search.text.trim(),
  };
  Future<void> group() async {
    final rule = await _center(
      context,
      store,
      scope: scope,
      initial: visual,
      pick: true,
    );
    if (!mounted || rule == null) return;
    if (rule.isEmpty) {
      feed.search.clear();
      searching = false;
      resetFilters(clearKind: true);
    } else {
      refilter(() => visual = rule);
    }
  }

  Store get store => widget.store;
  late final feed = PageFeed(
    store,
    'works',
    500,
    (tables) =>
        tables.contains('resources') ||
        (tables.any(_groupTables.contains) &&
            (visual.isNotEmpty || searching || days > 0)) ||
        (widget.collection != 0 && tables.contains('library_memberships')),
    filter: () => {
      'kind': kind,
      'author': author,
      'collection': widget.collection,
      if (widget.orderIds != null) 'orderIds': widget.orderIds,
      if (visual.isNotEmpty) 'rule': visual,
      'days': days,
      'sort': sort,
    },
  );

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    feed.setVisible(TickerMode.valuesOf(context).enabled);
  }

  @override
  void dispose() {
    feed.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      _Top(
        chosen.isEmpty ? widget.title : '已选 ${chosen.length} 项',
        back: standalone,
        actions: [
          _round(
            context,
            layout == 'dense'
                ? '双列布局'
                : grid
                ? '列表布局'
                : '三列布局',
            GlyphIcon(
              layout == 'dense'
                  ? AppGlyphs.dashboard
                  : grid
                  ? AppGlyphs.layers
                  : AppGlyphs.resources,
            ),
            () {
              setState(
                () => layout = switch (layout) {
                  'dense' => 'grid',
                  'grid' => 'list',
                  _ => 'dense',
                },
              );
              store.rememberView('workLayout', layout);
              if (feed.scroll.hasClients) feed.scroll.jumpTo(0);
            },
          ),
          _round(
            context,
            multi ? '取消多选' : '多选',
            GlyphIcon(multi ? Glyphs.close : Glyphs.check),
            () => setState(() {
              multi = !multi;
              chosen.clear();
            }),
          ),
        ],
      ),
      LibraryDisclosure(
        store: store,
        open: chosen.isNotEmpty,
        builder: (context) => Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12),
                child:_glassBar(context,store,_tools231([
                    _tool231('打标签',()=>_edit231(context,store,chosen.keys.toList())),
                    _tool231('教 AI',()async{
                      final msg=await _ai('enroll',{'ids':chosen.keys.toList(),'value':false});
                      if(!context.mounted)return;
                      if(msg!='已加入'){await _report(context,store,msg);return;}
                      await pushLibraryPage<void>(context,_Training23(store));
                    }),
                    _tool231('分析',()=>pushLibraryPage<void>(context,_Plan231(store,ids:chosen.keys.toList()))),
                    _tool231('更多',()async{
                      final op=await modal<String>(context,store:store,title:'已选 ${chosen.length} 件',content:Column(mainAxisSize:MainAxisSize.min,children:[
                        for(final k in ['加入收藏夹','分享','删除','智能整理','试运行规则'])LibraryRow(title:Text(k),onTap:()=>Navigator.of(context).pop(k))
                      ]));
                      if(!context.mounted||op==null)return;
                      final ids=chosen.keys.toList();
                      if(op=='加入收藏夹')await addTo(context,store,ids);
                      if(op=='分享')await action(context,'share',{'ids':ids});
                      if(op=='智能整理')_inspect(context,store,ids);
                       if(op=='试运行规则')await pushLibraryPage<void>(context,RulePage241(store,ids:ids,filter:{...feed.filter!(),'q':feed.search.text.trim()}));
                      if(op=='删除'&&await remove(context,store,chosen)&&mounted)setState(chosen.clear);
                    }),
                  ])),
        ),
      ),
      _LibraryFeed(
        feed: feed,
        grid: grid,
        dense: layout == "dense",
        tile: tile,
        empty: '暂无符合条件的资源',
        docked: !standalone,
        controls: [
          if (widget.creator case final creator?)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
              child: prism.Card(
                child: LibraryRow(
                  title: Text(
                    '${number(creator, 'works')} 件作品 · ${fileSize(number(creator, 'bytes'))}',
                  ),
                  subtitle: Text(
                    '视频 ${number(creator, 'videos')} · 静态图 ${number(creator, 'images')} · '
                    '图集 ${number(creator, 'albums')} · 实况 ${number(creator, 'lives')}\n'
                    '${date(number(creator, 'first'))} — ${date(number(creator, 'last'))}',
                  ),
                  onTap: () =>
                      action(context, 'authorLink', {'key': creator['key']}),
                  trailing: const GlyphIcon(AppGlyphs.openExternal),
                ),
              ),
            ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 13),
            child: _search(
              context,
              store,
              '搜索作品、博主或标签',
              (v) {
                if(searching!=v.trim().isNotEmpty)setState(()=>searching=v.trim().isNotEmpty);
                feed.onSearch(v);
              },
              controller: feed.search,
              focus: widget.searchMode,
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(13, 6, 13, 5),
            child: _segment(
              context,
              store,
              primaryKinds,
              parentKind(kind),
              chooseKind,
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 1, 12, 6),
            child: Row(
              spacing: 6,
              children: [
                Expanded(
                  flex: 5,
                  child: _primary(
                    context,
                    Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 6),
                      child: FittedBox(
                        fit: BoxFit.scaleDown,
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            GlyphIcon(
                              AppGlyphs.layers,
                              color: _ink(context).onPrimary,
                              size: 20,
                            ),
                            const SizedBox(width: 5),
                            Text(visual.isEmpty ? '智能分组' : '已选分组'),
                            GlyphIcon(
                              Glyphs.chevronForward,
                              color: _ink(context).onPrimary,
                              size: 13,
                            ),
                          ],
                        ),
                      ),
                    ),
                    group,
                  ),
                ),
                Expanded(
                  flex: 3,
                  child: FittedBox(
                    fit: BoxFit.scaleDown,
                    child: _OrderMenu(store, orders, sort, (value) {
                      store.rememberView('workOrder', value);
                      refilter(() => sort = value);
                    }),
                  ),
                ),
                Expanded(
                  flex: 2,
                  child: _touch(
                    _panel(
                      context,
                      Center(
                        child: Padding(
                          padding: const EdgeInsets.symmetric(vertical: 10),
                          child: FittedBox(
                            fit: BoxFit.scaleDown,
                            child: Text(
                              hasFilters ? '筛选 $filterCount' : '筛选',
                              style: prism.AppTextStyle.subheadline.of(
                                context,
                                emphasized: true,
                              ),
                            ),
                          ),
                        ),
                      ),
                      shape: prism.AppShape.full,
                    ),
                    filterSheet,
                  ),
                ),
              ],
            ),
          ),
          if(searching||label(visual,'q').isNotEmpty||_strings(visual['all']).length==1)
            _strip231([
              if(searching||label(visual,'q').isNotEmpty)_jump('解析组合条件',()=>query250(context,store,searching?feed.search.text:label(visual,'q'))),
              if(_strings(visual['all']).length==1)
                _jump('找漏标',()=>find250(context,store,tag:_strings(visual['all']).single)),
            ]),
          if (visual.isNotEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16),
              child: Row(
                children: [
                  Expanded(child: _one(_summary(visual))),
                  prism.TextButton(
                    onPressed: () => refilter(() => visual = {}),
                    child: const Text('移除分组'),
                  ),
                ],
              ),
            ),
        ],
      ),
    ],
  );
  void filterSheet() => _sheet(context, store, filters);
  Widget filters(BuildContext sheet) => ListView(
    key: const ValueKey('media-filters'),
    padding: const EdgeInsets.all(16),
    children: [
      _heading(
        sheet,
        '筛选',
        action: prism.TextButton(
          onPressed: () {
            Navigator.pop(sheet);
            resetFilters();
          },
          child: const Text('清空'),
        ),
      ),
      Wrap(
        spacing: 6,
        runSpacing: 6,
        children: [
          for (final e in fineKinds.entries)
            prism.Chip(
              label: e.value,
              selected: e.key == kind,
              onPressed: () {
                Navigator.pop(sheet);
                chooseKind(e.key == kind ? '' : e.key);
              },
            ),
        ],
      ),
      if (widget.author.isEmpty)
        LibraryRow(
          title: Text(author.isEmpty ? '全部博主' : '已选择博主'),
          onTap: () {
            Navigator.pop(sheet);
            pickAuthor();
          },
          trailing: const GlyphIcon(Glyphs.chevronForward),
        ),
      _section('下载日期 · 本地自然日'),
      Wrap(
        spacing: 5,
        children: [
          for (final d in [0, 7, 30, 90])
            prism.Chip(
              label: d == 0 ? '全部日期' : '近 $d 天',
              selected: days == d,
              onPressed: () {
                Navigator.pop(sheet);
                refilter(() => days = d);
              },
            ),
        ],
      ),
    ],
  );
  Widget tile(BuildContext context, int i) {
    final row = feed.rows[i], id = number(row, 'id');
    // A manual work-level tag has no frame anchor. Lead with playback in
    // tag results without inventing an evidence time or losing local detail.
    final wholeVideo = label(row,'kind') == 'video' &&
        ['all','any'].any((k) => visual[k] is List && (visual[k] as List).isNotEmpty);
    final direct = row['match'] != null || wholeVideo;
    void open() {
      if (multi || chosen.isNotEmpty) return toggle(row);
      if (direct) {
        final match = row['match'] == null ? <String,dynamic>{'item':id,'whole':true} : _map(row['match']);
        _playHit(context, store, match, fallback: row);
        return;
      }
      openLocalWork(context, store, row);
    }

    final more = MenuButton(
      overMedia: grid,
      store: store,
      items: [
        prism.PopupMenuItem(
          label: '画面与标签',
          onPressed: () => _inspect(context, store, [id]),
        ),
        if (direct)
          prism.PopupMenuItem(
            label: '作品详情',
            onPressed: () => openLocalWork(context, store, row),
          ),
        prism.PopupMenuItem(
          label: '收藏或取消收藏',
          glyph: AppGlyphs.star,
          onPressed: () => favorite(id),
        ),
        prism.PopupMenuItem(
          label: '加入收藏夹或标签',
          glyph: AppGlyphs.listAdd,
          onPressed: () => addTo(context, store, [id]),
        ),
        if (widget.collection > 0)
          prism.PopupMenuItem(
            label: '从当前收藏夹移除',
            onPressed: () => action(context, 'membership', {
              'id': widget.collection,
              'ids': [id],
              'add': false,
            }),
          ),
        prism.PopupMenuItem(
          label: '打开原作品',
          glyph: AppGlyphs.openExternal,
          onPressed: () async {
            if (await Store.call('original', {'id': id}) == false &&
                context.mounted) {
              await modal(
                context,
                store: store,
                title: '原作品链接不可用',
                message: '当前记录未保存可识别的作品编号。',
              );
            }
          },
        ),
        prism.PopupMenuItem(
          label: '分享文件',
          onPressed: () => action(context, 'share', {
            'ids': [id],
          }),
        ),
        prism.PopupMenuItem(
          label: '删除',
          danger: true,
          onPressed: () => remove(context, store, {id: label(row, 'revision')}),
        ),
        prism.PopupMenuItem(label: '多选', onPressed: () => toggle(row)),
      ],
    );
    if (layout == 'dense')
      return KeyedSubtree(
        key: ValueKey(id),
        child: Stack(
          fit: StackFit.expand,
          children: [
            _Poster(
              row,
              open,
              selected: chosen.containsKey(id),
              hold: multi ? () => toggle(row) : null,
              menu: store.effects('menu') && !multi ? more.items : null,
            ),
            if (!store.effects('menu') && !multi)
              Positioned(top: 0, right: 0, child: more),
          ],
        ),
      );
    return WorkTile(
      key: ValueKey(id),
      row: row,
      grid: grid,
      byPublication: sort.startsWith('published'),
      selected: chosen.containsKey(id),
      open: open,
      hold: () => toggle(row),
      more: more,
    );
  }

  void toggle(RowData row) => setState(() {
    multi = true;
    final id = number(row, 'id');
    if (chosen.remove(id) == null) chosen[id] = label(row, 'revision');
  });
  int get filterCount =>
      (visual.isEmpty ? 0 : 1) +
      (fineKinds.containsKey(kind) ? 1 : 0) +
      (days > 0 ? 1 : 0) +
      (author != widget.author ? 1 : 0);
  bool get hasFilters => filterCount > 0;
  void resetFilters({bool clearKind = false}) => refilter(() {
    visual = {};
    if (clearKind || fineKinds.containsKey(kind)) kind = widget.initialKind;
    author = widget.author;
    days = 0;
  });
  Future<void> pickAuthor() async {
    final key = await pushLibraryPage<String>(
      context,
      CreatorPage(store: store, picker: true),
      picker: true,
    );
    if (key == null || !mounted) return;
    if (author != key) refilter(() => author = key);
  }

  Future<void> favorite(int id) async {
    final list =
        await Store.channel.invokeListMethod<int>('memberships', {'id': id}) ??
        [];
    if (mounted)
      await action(context, 'membership', {
        'id': 1,
        'ids': [id],
        'add': !list.contains(1),
      });
  }
}

class MenuButton extends StatelessWidget {
  const MenuButton({
    super.key,
    required this.store,
    required this.items,
    this.label,
    this.overMedia = false,
  });
  final bool overMedia;
  final Store store;
  final List<prism.PopupMenuItem> items;
  final String? label;
  @override
  Widget build(BuildContext context) {
    if (store.effects('menu') && store.motion == 'full') {
      return prism.PopupAnchor(
        bare: true,
        targetBuilder: (open) => label == null
            ? LibraryMoreButton(open: open, overMedia: overMedia)
            : prism.Chip(label: label!, opensMenu: true, onPressed: open),
        popupBuilder: (context) => prism.PopupMenu(items: items),
      );
    }
    return LibraryPlainMenu(
      overMedia: overMedia,
      label: label,
      items: items,
      fast: store.effects('menu') && store.motion == 'fast',
    );
  }
}

Future<void> addTo(BuildContext context, Store store, List<int> ids) async {
  final collections = store.collections.value;
  final target = await modal<int>(
    context,
    store: store,
    title: '加入收藏夹或标签',
    content: SizedBox(
      width: 500,
      height: 240,
      child: ListView(
        children: [
          for (final row in collections)
            LibraryRow(
              title: Text(label(row, 'name')),
              leading: GlyphIcon(
                row['tag'] == true ? AppGlyphs.star : AppGlyphs.profiles,
              ),
              onTap: () => Navigator.pop(context, number(row, 'id')),
            ),
        ],
      ),
    ),
  );
  if (target != null && context.mounted)
    await action(context, 'membership', {
      'id': target,
      'ids': ids,
      'add': true,
    });
}

Future<bool> remove(
  BuildContext context,
  Store store,
  Map<int, String> selection,
) async {
  // Keep the exact versions selected before either confirmation is shown.
  final ids = selection.keys.toList(growable: false);
  final revisions = selection.values.toList(growable: false);
  final choice = await modal<bool>(
    context,
    store: store,
    title: '删除 ${ids.length} 项作品',
    message: '只删记录会保留相册文件、下载文件和应用内副本。可在设置的「查看已保留原件」中继续查看副本。',
    actions: [
      dialogAction(context, '取消'),
      dialogAction(context, '只删记录', false),
      dialogAction(context, '连同文件删除', true),
    ],
  );
  if (choice == null || !context.mounted) return false;
  if (choice) {
    final confirmed = await _confirmCopy(
      context,
      store,
      '确认删除记录和文件？',
      '将删除选中记录关联的本地文件和应用内副本，可能包括唯一可读的原件。此操作无法撤销。',
      '确认删除',
    );
    if (!confirmed || !context.mounted) return false;
  }
  try {
    await Store.call('delete', {
      'ids': ids,
      'revisions': revisions,
      'files': choice,
    });
  } on PlatformException catch (error) {
    if (context.mounted)
      await modal(context, title: '删除未完成', message: error.message ?? '请重试');
    return false;
  }
  return true;
}

class CreatorPage extends StatefulWidget {
  const CreatorPage({
    super.key,
    required this.store,
    this.picker = false,
    this.group = "",
    this.manage = false,
  });
  final String group;
  final bool manage;
  final Store store;
  final bool picker;
  @override
  State<CreatorPage> createState() => _CreatorPageState();
}

class _CreatorPageState extends State<CreatorPage> {
  static const sorts = {
    '': '最近下载',
    'first': '最近加入',
    'earliest': '最早加入',
    'works': '作品最多',
    'bytes': '占用最大',
    'name': '博主昵称',
  };
  static const filters = {'': '全部博主', 'favorite': '已收藏', 'pinned': '已置顶'};
  late String sort = widget.store.order('creatorOrder', sorts);
  String filter = '';
  late bool stacks =
      !widget.picker && widget.store.appearance['creatorLayout'] != 'detail';
  void sortBy(String v) {
    if (v == sort) return;
    widget.store.rememberView('creatorOrder', v);
    applyFilter(() => sort = v);
  }

  void sortPanel() => prism.showSheet<void>(
    context: context,
    builder: (c) => ListView(
      padding: const EdgeInsets.all(16),
      children: [
        for (final e in sorts.entries)
          LibraryRow(
            title: Text(e.value),
            trailing: e.key == sort ? const GlyphIcon(Glyphs.check) : null,
            onTap: () {
              Navigator.pop(c);
              sortBy(e.key);
            },
          ),
      ],
    ),
  );

  void applyFilter(VoidCallback change) {
    setState(change);
    feed.resetView();
  }

  late final feed = PageFeed(
    widget.store,
    'creators',
    360,
    (tables) =>
        tables.contains('resources') ||
        tables.contains('library_creator_state') ||
        tables.contains('creatorGroups'),
    filter: () => {
      'sort': sort,
      'filter': filter,
      'covers': stacks,
      'creatorGroup': widget.group,
    },
  );

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    feed.setVisible(TickerMode.valuesOf(context).enabled);
  }

  @override
  void dispose() {
    feed.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      _Top(
        widget.picker
            ? '筛选博主'
            : widget.manage
            ? '管理博主分类'
            : widget.group.isEmpty
            ? '博主'
            : widget.group,
        back: widget.picker || widget.manage || widget.group.isNotEmpty || Navigator.canPop(context),
        actions: [
          if (!widget.picker)
            _touch(
              Row(
                children: [
                  if (widget.group.isEmpty)
                    ValueListenableBuilder(
                      valueListenable: widget.store.totals,
                      builder: (c, row, _) => Text(
                        row.isEmpty ? '—' : '${number(row, "creators")}',
                        style: prism.AppTextStyle.headline
                            .of(c)
                            .copyWith(color: _ink(c).onSurfaceVariant),
                      ),
                    ),
                  const SizedBox(width: 8),
                  const GlyphIcon(Glyphs.sort),
                ],
              ),
              sortPanel,
            ),
        ],
      ),
      _LibraryFeed(
        feed: feed,
        tile: creatorTile,
        docked: !widget.picker && !widget.manage && widget.group.isEmpty,
        empty: filter == 'favorite'
            ? '还没有收藏的博主'
            : filter == 'pinned'
            ? '还没有置顶的博主'
            : '暂无符合条件的博主',
        controls: [
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 4, 12, 7),
            child: _search(
              context,
              widget.store,
              '搜索昵称或抖音号',
              feed.onSearch,
              controller: feed.search,
            ),
          ),
          if (widget.picker)
            dialogAction(context, '全部博主', '')
          else ...[
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12),
              child: _segment(
                context,
                widget.store,
                filters,
                filter,
                (v) => applyFilter(() => filter = v),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(14, 2, 10, 3),
              child: Row(
                children: [
                  _touch(
                    Row(
                      children: [
                        Text(
                          sorts[sort]!,
                          style: prism.AppTextStyle.subheadline.of(
                            context,
                            emphasized: true,
                          ),
                        ),
                        const GlyphIcon(Glyphs.chevronDown, size: 15),
                      ],
                    ),
                    sortPanel,
                  ),
                  const Spacer(),
                  prism.IconButton(
                    tooltip: '切换博主布局',
                    icon: GlyphIcon(
                      stacks ? AppGlyphs.dashboard : AppGlyphs.layers,
                    ),
                    onPressed: () {
                      widget.store.rememberView(
                        'creatorLayout',
                        stacks ? 'detail' : 'stack',
                      );
                      applyFilter(() => stacks = !stacks);
                    },
                  ),
                ],
              ),
            ),
          ],
        ],
      ),
    ],
  );
  Widget creatorTile(BuildContext c, int index) {
    final row = feed.rows[index], publicId = label(row, 'publicId');
    final small = MediaQuery.sizeOf(c).width < 390 || _compactCaption(c);
    final covers = (row['covers'] as List? ?? [])
        .take(small ? 1 : 3)
        .cast<int>()
        .toList();
    final glyphStyle = prism.AppTextStyle.footnote
        .of(c)
        .copyWith(color: _ink(c).onSurfaceVariant);
    final menu = creatorMenu(c, row);
    final card = _panel(
      c,
      _touch(
        Padding(
          padding: const EdgeInsets.all(10),
          child: Row(
            children: [
              LibraryAvatar(
                url: _avatar(row),
                size: stacks ? (small ? 58 : 76) : 52,
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Row(
                      children: [
                        Flexible(
                          child: _one(
                            label(row, 'name', '昵称缺失'),
                            style: prism.AppTextStyle.headline
                                .of(c)
                                .copyWith(fontWeight: FontWeight.w700),
                          ),
                        ),
                        if (row['pinned'] == true)
                          const GlyphIcon(Glyphs.pin, size: 14),
                        if (row['favorite'] == true)
                          const GlyphIcon(
                            AppGlyphs.star,
                            color: Color(0xffed9300),
                            size: 16,
                          ),
                      ],
                    ),
                    if (publicId.isNotEmpty) ...[
                      const SizedBox(height: 3),
                      _one(
                        stacks ? '@$publicId' : '抖音号 $publicId',
                        style: glyphStyle,
                      ),
                    ],
                    const SizedBox(height: 3),
                    _one('${number(row, "works")} 件作品', style: glyphStyle),
                    if (!stacks)
                      Text(
                        '${fileSize(number(row, "bytes"))} · ${date(number(row, sort == "first" || sort == "earliest" ? "first" : "last"))}',
                        style: glyphStyle,
                      ),
                  ],
                ),
              ),
              if (stacks && covers.isNotEmpty)
                SizedBox(
                  height: 80,
                  width: 67 + 46.0 * (covers.length - 1),
                  child: Stack(
                    children: [
                      for (int i = covers.length - 1; i >= 0; i--)
                        Positioned(
                          right: 4 + (covers.length - 1 - i) * 46.0,
                          top: 2 + i * 2.0,
                          child: Transform.rotate(
                            angle: covers.length == 1 ? 0 : (i - 1) * .08,
                            child: DecoratedBox(
                              decoration: ShapeDecoration(
                                shape: prism.AppShape.sm,
                                color: _ink(c).surface,
                              ),
                              child: Padding(
                                padding: const EdgeInsets.all(1),
                                child: SizedBox(
                                  width: 61 - i * 2.0,
                                  height: 76 - i * 2.0,
                                  child: LibraryClip(
                                    child: Art(
                                      covers[i],
                                      key: ValueKey(covers[i]),
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ),
              if (!widget.picker && (!stacks || !widget.store.effects('menu')))
                MenuButton(store: widget.store, items: menu),
            ],
          ),
        ),
        () {
          if (widget.picker) {
            Navigator.pop(c, label(row, 'key'));
            return;
          }
          if (widget.manage) {
            _editCreator(c, widget.store, row);
            return;
          }
          _creator(c, widget.store, row);
        },
      ),
    );
    return widget.picker || !widget.store.effects('menu')
        ? card
        : prism.ContextMenuRegion(
            key: ValueKey(row['key']),
            menuBuilder: (_) => menu,
            child: card,
          );
  }

  List<prism.PopupMenuItem> creatorMenu(BuildContext context, RowData row) => [
    prism.PopupMenuItem(
      label: '博主分类与标签',
      onPressed: () => _editCreator(context, widget.store, row),
    ),
    prism.PopupMenuItem(
      label: row['favorite'] == true ? '取消收藏博主' : '收藏博主',
      onPressed: () => update(
        context,
        row,
        !(row['favorite'] == true),
        row['pinned'] == true,
      ),
    ),
    prism.PopupMenuItem(
      label: row['pinned'] == true ? '取消置顶' : '置顶博主',
      onPressed: () => update(
        context,
        row,
        row['favorite'] == true,
        !(row['pinned'] == true),
      ),
    ),
    prism.PopupMenuItem(
      label: '打开博主主页',
      onPressed: () => action(context, 'authorLink', {'key': row['key']}),
    ),
  ];
  void update(BuildContext context, RowData row, bool favorite, bool pinned) =>
      unawaited(
        action(context, 'creatorState', {
          'key': row['key'],
          'favorite': favorite,
          'pinned': pinned,
        }),
      );
}

Future<T?> pushLibraryPage<T>(
  BuildContext context,
  Widget page, {
  bool picker = false,
}) => Navigator.of(context).push(
  prism.CardPageRoute<T>(
    builder: (context) => prism.Surface(
      color: picker
          ? prism.SurfaceLevel.page.colorOf(prism.Theme.of(context).colorScheme)
          : null,
      child: SafeArea(child: page),
    ),
  ),
);

void openCollection(BuildContext context, Store store, RowData row) {
  pushLibraryPage<void>(
    context,
    WorkPage(
      store: store,
      collection: number(row, 'id'),
      title: label(row, 'name'),
    ),
  );
}

class CollectionsPage extends StatelessWidget {
  const CollectionsPage({super.key, required this.store});
  final Store store;
  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      Header(
        '收藏',back:Navigator.canPop(context),
        actions: [
          MenuButton(
            store: store,
            label: '新建',
            items: [
              prism.PopupMenuItem(
                label: '收藏夹',
                onPressed: () => create(context, false),
              ),
              prism.PopupMenuItem(
                label: '标签',
                onPressed: () => create(context, true),
              ),
            ],
          ),
        ],
      ),
      Expanded(
        child: ValueListenableBuilder(
          valueListenable: store.collections,
          builder: (context, rows, _) {
            final pinned = <RowData>[],
                folders = <RowData>[],
                tags = <RowData>[];
            for (final row in rows) {
              (number(row, 'id') == 1
                      ? pinned
                      : row['tag'] == true
                      ? tags
                      : folders)
                  .add(row);
            }
            Widget group(List<RowData> items) => SliverPrismReorderableList(
              key: ValueKey(items == tags ? 'tags' : 'folders'),
              itemCount: items.length,
              itemBuilder: (context, i) =>
                  entry(context, items[i], i, items.length > 1),
              onReorderItem: (from, to) {
                if (from == to) return;
                final moved = items.removeAt(from);
                items.insert(to, moved);
                final next = [...pinned, ...folders, ...tags];
                store.collections.value = next;
                unawaited(saveOrder(context, next));
              },
            );
            return CustomScrollView(
              slivers: [
                SliverPadding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 110),
                  sliver: SliverMainAxisGroup(
                    slivers: [
                      SliverToBoxAdapter(child: _section('收藏夹')),
                      for (final row in pinned)
                        SliverToBoxAdapter(
                          child: entry(context, row, 0, false),
                        ),
                      if (folders.isNotEmpty) group(folders),
                      if (tags.isNotEmpty) ...[
                        SliverToBoxAdapter(child: _section('标签')),
                        group(tags),
                      ],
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

  Future<void> saveOrder(BuildContext context, List<RowData> next) async {
    try {
      await Store.call('reorder', {
        'ids': next.map((e) => number(e, 'id')).toList(),
      });
    } on PlatformException catch (error) {
      if (!store.closed && identical(store.collections.value, next))
        await store.refreshCollections();
      if (context.mounted)
        await modal<void>(
          context,
          store: store,
          title: '排序未保存',
          message: error.message ?? '请重试',
        );
    }
  }

  Widget entry(BuildContext context, RowData row, int i, bool reorderable) {
    final id = number(row, 'id');
    final updated = number(row, 'updated');
    final covers = (row['covers'] as List? ?? const []).cast<int>();

    return Padding(
      key: ValueKey(id),
      padding: const EdgeInsets.only(bottom: 8),
      child: prism.Card(
        child: LibraryRow(
          leading: SizedBox.square(
            dimension: 50,
            child: LibraryClip(
              child: covers.isEmpty
                  ? GlyphIcon(
                      row['tag'] == true ? AppGlyphs.star : AppGlyphs.profiles,
                    )
                  : covers.length == 1
                  ? Art(covers.first)
                  : Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        for (var i = 0; i < covers.length; i += 2)
                          Expanded(
                            child: Row(
                              children: [
                                for (final id in covers.skip(i).take(2))
                                  Expanded(child: Art(id)),
                              ],
                            ),
                          ),
                      ],
                    ),
            ),
          ),

          title: Text(
            label(row, 'name'),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: prism.AppTextStyle.callout.of(context, emphasized: true),
          ),
          subtitle: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                "${number(row, 'works')} 件作品",
                style: prism.AppTextStyle.footnote.of(context),
              ),
              if (updated > 0)
                FittedBox(
                  fit: BoxFit.scaleDown,
                  alignment: Alignment.centerLeft,
                  child: Text(
                    date(updated),
                    style: prism.AppTextStyle.caption1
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
          onTap: () => openCollection(context, store, row),
          trailing: id == 1
              ? null
              : Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (reorderable)
                      Flexible(
                        child: ReorderableDragStartListener(
                          index: i,
                          child: Semantics(
                            label: '拖动排序',
                            child: const SizedBox.square(
                              dimension: 42,
                              child: Center(
                                child: GlyphIcon(Glyphs.dragHandle, size: 19),
                              ),
                            ),
                          ),
                        ),
                      ),
                    MenuButton(
                      store: store,
                      items: [
                        prism.PopupMenuItem(
                          label: '重命名',
                          onPressed: () => rename(context, row),
                        ),
                        prism.PopupMenuItem(
                          label: '删除',
                          danger: true,
                          onPressed: () => delete(context, row),
                        ),
                      ],
                    ),
                  ],
                ),
        ),
      ),
    );
  }

  Future<void> create(BuildContext context, bool tag) async {
    final text = await askText(context, store, tag ? '新建标签' : '新建收藏夹', '名称');
    if (text != null && context.mounted)
      await action(context, 'createCollection', {'name': text, 'tag': tag});
  }

  Future<void> rename(BuildContext context, RowData row) async {
    final text = await askText(context, store, '重命名', '名称', label(row, 'name'));
    if (text != null && context.mounted)
      await action(context, 'renameCollection', {
        'id': row['id'],
        'name': text,
      });
  }

  Future<void> delete(BuildContext context, RowData row) async {
    final ok = await modal<bool>(
      context,
      store: store,
      title: '删除「${label(row, 'name')}」',
      message: '仅移除这里的收藏关系。',
      actions: [dialogAction(context, '取消'), dialogAction(context, '删除', true)],
    );
    if (ok == true && context.mounted)
      await action(context, 'deleteCollection', {'id': row['id']});
  }
}

class SettingsPage extends StatefulWidget {
  const SettingsPage({super.key, required this.store});
  final Store store;
  @override
  State<SettingsPage> createState() => _SettingsPageState();
}

class _SettingsPageState extends State<SettingsPage> {
  Store get store => widget.store;
  bool advanced = false;
  int? memoryBytes;

  Future<void> readMemory() async {
    try {
      final bytes = await Store.call('runtimeMemory') as int?;
      if (mounted && bytes != null) setState(() => memoryBytes = bytes);
    } on PlatformException catch (error) {
      if (mounted) {
        await modal(context, title: '无法读取运行内存', message: error.message);
      }
    }
  }

  static const switches = {
    'dock': '液态玻璃导航栏',
    'lens': '导航透镜形变',
    'press': '弹性按压',
    'page': '页面切换',
    'dialog': '玻璃弹窗',
    'menu': '弹性菜单',
    'switch': '弹性开关',
    'haptic': '触觉反馈',
  };
  static const appearanceChoices = {
    'quality': (
      '液态玻璃',
      [('off', '关闭'), ('standard', '标准'), ('ultra', 'Ultra')],
    ),
    'motion': ('动画', [('off', '关闭'), ('fast', '快速'), ('full', '完整弹性')]),
  };

  bool aiOpen = false;
  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !aiOpen || !TickerMode.valuesOf(context).enabled,
    onPopInvokedWithResult: (popped, _) {
      if (!popped && mounted && TickerMode.valuesOf(context).enabled)
        setState(() => aiOpen = false);
    },
    child: Stack(
      fit: StackFit.expand,
      children: [
        Offstage(
          offstage: aiOpen,
          child: ListenableBuilder(
            listenable: store,
            builder: (context, _) => settings(context),
          ),
        ),
        if (aiOpen) AiPage(store, onBack: () => setState(() => aiOpen = false)),
      ],
    ),
  );
  Widget settings(BuildContext context) => LibraryPage(
    children: [
      Header('设置',back:Navigator.canPop(context)),
      Expanded(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 110),
          children: [
            _section('智能整理'),
            prism.Card(
              padding: EdgeInsets.zero,
              child: LibraryRow(
                leading: const GlyphIcon(AppGlyphs.layers),
                title: const Text('AI 智能分析'),
                subtitle: const Text('画面标签、分组和用量预算'),
                trailing: const GlyphIcon(Glyphs.chevronForward),
                onTap: () => setState(() => aiOpen = true),
              ),
            ),
            const SizedBox(height: 8),
            prism.Card(
              padding: EdgeInsets.zero,
              child: LibraryRow(
                leading: const GlyphIcon(AppGlyphs.photos),
                title: const Text('预览与隐私'),
                subtitle: const Text('永久图库、原件保留和应用锁'),
                trailing: const GlyphIcon(Glyphs.chevronForward),
                onTap: () =>
                    pushLibraryPage<void>(context, PreviewSettings(store)),
              ),
            ),
            _section('下载与存储'),
            prism.Card(
              padding: EdgeInsets.zero,
              child: Column(
                children: [
                  LibraryRow(
                    title: const Text('下载与抖音接入设置'),
                    trailing: const GlyphIcon(Glyphs.chevronForward),
                    onTap: () => pushLibraryPage<void>(
                      context,
                      DownloadSettingsPage(store: store),
                    ),
                  ),

                  const prism.Divider(),
                  LibraryRow(
                    title: const Text('下载队列'),
                    trailing: const GlyphIcon(Glyphs.chevronForward),
                    onTap: () => pushLibraryPage<void>(
                      context,
                      DownloadQueuePage(store: store),
                    ),
                  ),
                ],
              ),
            ),
            _section('外观与动效'),
            prism.Card(child:LibraryRow(title:const Text('字体与密度'),trailing:Text('${label(store.appearance,"density","标准")} · ${label(store.appearance,"typeSize","100")}%'),onTap:()=>pushLibraryPage<void>(context,_Readability(store)))),
            prism.Card(
              padding: EdgeInsets.zero,
              child: LibraryRow(
                title: const Text('主题色'),
                trailing: Text(label(store.appearance, 'accent', '默认')),
                onTap: () => pushLibraryPage<void>(context, _Palette(store)),
              ),
            ),
            const SizedBox(height: 8),
            prism.Card(
              padding: EdgeInsets.zero,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 16, 16, 10),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        for (final MapEntry(key: key, value: (title, segments))
                            in appearanceChoices.entries) ...[
                          if (key == 'motion') const SizedBox(height: 18),
                          Text(
                            title,
                            style: prism.AppTextStyle.callout.of(
                              context,
                              emphasized: true,
                            ),
                          ),
                          const SizedBox(height: 8),
                          _glassBar(
                            context,
                            store,
                            prism.SegmentedControl<String>(
                              size: prism.TonalButtonSize.bar,
                              stretches: true,
                              segments:
                                  key == 'motion' && _compactCaption(context)
                                  ? const [
                                      ('off', '关闭'),
                                      ('fast', '快速'),
                                      ('full', '弹性'),
                                    ]
                                  : segments,
                              value: label(
                                store.appearance,
                                key,
                                Store.defaults[key] as String,
                              ),
                              onChanged: (value) => store.set(key, value),
                            ),
                          ),
                        ],
                      ],
                    ),
                  ),
                  LibraryRow(
                    title: const Text('高级外观设置'),
                    onTap: () => setState(() => advanced = !advanced),
                    trailing: Text(advanced ? '收起' : '展开'),
                  ),
                  LibraryDisclosure(
                    store: store,
                    open: advanced,
                    builder: (context) => Column(
                      children: [
                        for (final entry in switches.entries)
                          LibraryRow(
                            title: Text(entry.value),
                            trailing:
                                store.effects('switch') &&
                                    store.motion == 'full'
                                ? prism.Switch(
                                    value: store.yes(entry.key),
                                    onChanged: (value) =>
                                        store.set(entry.key, value),
                                    semanticLabel: entry.value,
                                  )
                                : LibraryStaticSwitch(
                                    value: store.yes(entry.key),
                                    onChanged: (value) =>
                                        store.set(entry.key, value),
                                  ),
                          ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
            _section('诊断'),
            prism.Card(
              padding: EdgeInsets.zero,
              child: LibraryRow(
                title: const Text('应用运行内存（PSS）'),
                subtitle: const Text('当前进程，点击测量'),
                trailing: Text(
                  memoryBytes == null ? '测量' : fileSize(memoryBytes!),
                ),
                onTap: readMemory,
              ),
            ),
          ],
        ),
      ),
    ],
  );
}
