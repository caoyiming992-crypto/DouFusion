import 'dart:async';
import 'dart:collection';

import 'package:flutter/foundation.dart' show mapEquals;
import 'package:flutter/widgets.dart';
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

typedef RowData = Map<String, Object?>;
const tabNames = ['首页', '资源', '博主', '收藏', '设置'];
const tabIcons = [
  AppGlyphs.dashboard,
  AppGlyphs.resources,
  AppGlyphs.account,
  AppGlyphs.star,
  AppGlyphs.settings,
];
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
const primaryKinds = {'': '全部', 'video': '视频', 'still': '静态图', 'motion': '实况'};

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
  final totals = ValueNotifier<RowData>({});
  final collections = ValueNotifier<List<RowData>>([]);
  late final Future<List<RowData>> initialRecent;
  bool closed = false;

  late final AppLifecycleListener _lifecycle;

  Store() {
    _lifecycle = AppLifecycleListener(
      onPause: () {
        thumbCache.clear();
        PaintingBinding.instance.imageCache.clear();
      },
    );
    channel.setMethodCallHandler((event) async {
      if (event.method != 'changed' || closed) return null;
      final tables = (event.arguments as List).cast<String>().toSet();
      final resourcesChanged = tables.contains('resources');
      if (resourcesChanged) thumbCache.clear();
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
    initialRecent = loadHome();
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
    _lifecycle.dispose();
    channel.setMethodCallHandler(null);
    changes.dispose();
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
      theme: MediaQuery.platformBrightnessOf(context) == Brightness.dark
          ? darkTheme
          : lightTheme,
      builder: (context, child) => prism.ViewScope(
        size: MediaQuery.sizeOf(context),
        isMobile: true,
        child: PrismHaptics(
          enabled: store.yes('haptic'),
          child: store.motion == 'off'
              ? MediaQuery(
                  data: MediaQuery.of(context)
                      .copyWith(disableAnimations: true),
                  child: child!,
                )
              : child!,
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
    0 => Dashboard(store: store, show: select),
    1 => WorkPage(store: store),
    2 => CreatorPage(store: store),
    3 => CollectionsPage(store: store),
    _ => SettingsPage(store: store),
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
      const Header('DouFusion'),
      Expanded(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 98),
          children: [
            ValueListenableBuilder(
              valueListenable: store.totals,
              builder: (context, data, _) => prism.Card(
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          metric(context, data, 'works', '作品'),
                          metric(context, data, 'creators', '博主'),
                          metric(context, data, 'bytes', '媒体占用'),
                        ],
                      ),
                      const SizedBox(height: 12),
                      const prism.Divider(),
                      for (final (key, title, count, size, glyph) in const [
                        (
                          'video',
                          '视频',
                          'videos',
                          'videoBytes',
                          AppGlyphs.camera,
                        ),
                        (
                          'photosOnly',
                          '静态作品',
                          'photoWorks',
                          'photoBytes',
                          AppGlyphs.photos,
                        ),
                        (
                          'motion',
                          '实况与混合',
                          'lives',
                          'motionBytes',
                          AppGlyphs.motion,
                        ),
                      ])
                        prism.PressSurface(
                          shape: prism.AppShape.sm,
                          fill: const Color(0x00000000),
                          minimum: const BoxConstraints(minHeight: 44),
                          onPressed: () => pushLibraryPage<void>(
                            context,
                            WorkPage(
                              store: store,
                              initialKind: key,
                              title: '媒体分类',
                            ),
                          ),
                          child: Row(
                            children: [
                              GlyphIcon(
                                glyph,
                                size: 21,
                                color: prism.Theme.of(context)
                                    .colorScheme
                                    .primary,
                              ),
                              const SizedBox(width: 10),
                              Expanded(
                                flex: 5,
                                child: FittedBox(
                                  alignment: Alignment.centerLeft,
                                  fit: BoxFit.scaleDown,
                                  child: Text(
                                    title,
                                    style: prism.AppTextStyle.subheadline.of(
                                      context,
                                    ),
                                  ),
                                ),
                              ),
                              Expanded(
                                flex: 3,
                                child: Text(
                                  data.isEmpty
                                      ? '—'
                                      : '${number(data, count)} 件',
                                  textAlign: TextAlign.end,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: prism.AppTextStyle.footnote
                                      .of(context)
                                      .copyWith(
                                        color: prism.Theme.of(context)
                                            .colorScheme
                                            .onSurfaceVariant,
                                      ),
                                ),
                              ),
                              const SizedBox(width: 12),
                              Expanded(
                                flex: 5,
                                child: Align(
                                  alignment: Alignment.centerRight,
                                  child: FittedBox(
                                    fit: BoxFit.scaleDown,
                                    child: Text(
                                      data.isEmpty
                                          ? '—'
                                          : fileSize(number(data, size)),
                                      style: prism.AppTextStyle.subheadline.of(
                                        context,
                                        emphasized: true,
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                              const SizedBox(width: 6),
                              const GlyphIcon(Glyphs.chevronForward, size: 14),
                            ],
                          ),
                        ),
                      if (data.isNotEmpty) ...[
                        const prism.Divider(),
                        const SizedBox(height: 10),
                        Wrap(
                          spacing: 16,
                          runSpacing: 6,
                          children: [
                            for (final entry in const {
                              'images': '单图',
                              'albums': '图集',
                              'comments': '评论媒体',
                            }.entries)
                              Text(
                                '${entry.value} ${number(data, entry.key)}',
                                style: prism.AppTextStyle.footnote
                                    .of(context)
                                    .copyWith(
                                      color: prism.Theme.of(context)
                                          .colorScheme
                                          .onSurfaceVariant,
                                    ),
                              ),
                          ],
                        ),
                      ],
                    ],
                  ),
                ),
              ),
            ),
            const SizedBox(height: 12),
            if (store.effects('press') && store.motion == 'full')
              Align(
                alignment: Alignment.center,
                child: prism.GooSurface(
                  color: prism.Theme.of(context)
                      .colorScheme
                      .surfaceContainerHighest,
                  glass: store.glass == null
                      ? null
                      : prism.LiquidGlassStyle.pill(
                          prism.Theme.of(context).colorScheme,
                        ),
                  child: prism.TonalButtonGroup(
                    children: [
                      prism.FilledButton(
                        onPressed: () => pushLibraryPage<void>(
                          context,
                          DownloadQueuePage(store: store),
                        ),
                        child: const Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            GlyphIcon(AppGlyphs.cloudDownload, size: 19),
                            SizedBox(width: 6),
                            Text('下载队列'),
                          ],
                        ),
                      ),
                      prism.FilledButton(
                        onPressed: () => submitLink(context),
                        child: const Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            GlyphIcon(AppGlyphs.link, size: 19),
                            SizedBox(width: 6),
                            Text('解析链接'),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              )
            else
              Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  command(
                    store,
                    '下载队列',
                    AppGlyphs.cloudDownload,
                    () => pushLibraryPage<void>(
                      context,
                      DownloadQueuePage(store: store),
                    ),
                  ),
                  command(
                    store,
                    '解析链接',
                    AppGlyphs.link,
                    () => submitLink(context),
                  ),
                ],
              ),
            ValueListenableBuilder(
              valueListenable: store.totals,
              builder: (context, data, _) {
                final active = number(data, 'active'),
                    failed = number(data, 'failed');
                if (active == 0 && failed == 0) return const SizedBox.shrink();
                return Center(
                  child: prism.TextButton(
                    onPressed: () => pushLibraryPage<void>(
                      context,
                      DownloadQueuePage(store: store),
                    ),
                    child: Text(
                      [
                        if (active > 0) '下载中 $active',
                        if (failed > 0) '失败 $failed',
                      ].join(' · '),
                    ),
                  ),
                );
              },
            ),
            _section(
              '最近下载',
              action: prism.TextButton(
                onPressed: () => show(1),
                child: const Text('全部资源'),
              ),
            ),
            Recent(store: store),
            _section(
              '收藏夹',
              action: prism.TextButton(
                onPressed: () => show(3),
                child: const Text('全部收藏'),
              ),
            ),
            ValueListenableBuilder(
              valueListenable: store.collections,
              builder: (context, data, _) => Wrap(
                spacing: 8,
                runSpacing: 8,
                children: [
                  for (final row in data.take(5))
                    prism.Chip(
                      label: label(row, 'name'),
                      onPressed: () => openCollection(context, store, row),
                    ),
                  if (data.isEmpty)
                    prism.TextButton(
                      onPressed: () => show(3),
                      child: const Text('管理收藏'),
                    ),
                ],
              ),
            ),
          ],
        ),
      ),
    ],
  );
  Widget metric(BuildContext context, RowData row, String key, String title) =>
      Expanded(
        flex: key == 'bytes' ? 3 : 2,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            FittedBox(
              fit: BoxFit.scaleDown,
              child: Text(
                row.isEmpty
                    ? '—'
                    : key == 'bytes'
                    ? fileSize(number(row, key))
                    : '${number(row, key)}',
                style: prism.AppTextStyle.title2.of(context, emphasized: true),
              ),
            ),
            const SizedBox(height: 3),
            Text(
              title,
              style: prism.AppTextStyle.footnote
                  .of(context)
                  .copyWith(
                    color: prism.Theme.of(context).colorScheme.onSurfaceVariant,
                  ),
            ),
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

  void refresh() => setState(() => recent = Store.list('recent'));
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
      return Column(
        spacing: 8,
        children: [
          for (final row in data)
            WorkTile(
              key: ValueKey(row['id']),
              row: row,
              grid: false,
              open: () => openLocalWork(context, widget.store, row),
            ),
        ],
      );
    },
  );
}

class Art extends StatelessWidget {
  const Art(this.id, {super.key, this.coverRef, this.fit = BoxFit.cover});
  final int id;
  final String? coverRef;
  final BoxFit fit;
  @override
  Widget build(BuildContext context) => FutureBuilder<Uint8List?>(
    future: Store.thumb(id, coverRef),
    builder: (context, snap) {
      if (snap.data case final bytes?)
        return Image.memory(
          bytes,
          fit: fit,
          filterQuality: FilterQuality.low,
          width: double.infinity,
          height: double.infinity,
        );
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
    final badge = '$source$kind${count > 1 ? ' $count' : ''}';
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
              for (final item in [badge, size, dateText])
                if (item.isNotEmpty) Text(item, style: sub),
            ],
          ),
        ],
      ],
    );
    final art = Art(number(row, 'id'), coverRef: row['coverRef'] as String?);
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
                                  child: Text(
                                    badge,
                                    style: prism.AppTextStyle.caption2.of(
                                      context,
                                      emphasized: true,
                                    ),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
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
  int generation = 0;
  RowData params = {};
  bool needsReset = false;
  bool visible = true;
  bool dirty = false;

  void onChange() {
    if (!invalidates(store.changes.value)) return;
    if (visible) {
      reload(preserve: true);
    } else {
      dirty = true;
    }
  }

  void setVisible(bool value) {
    visible = value;
    if (!visible || !dirty) return;
    dirty = false;
    reload(preserve: true);
  }

  void resetView() {
    reload(preserve: true);
    if (scroll.hasClients && scroll.offset != 0) scroll.jumpTo(0);
  }

  void onScroll() {
    if (scroll.position.extentAfter < nearEnd) unawaited(more());
  }

  void onSearch(String _) {
    debounce?.cancel();
    debounce = Timer(const Duration(milliseconds: 220), resetView);
  }

  void reload({bool preserve = false}) {
    debounce?.cancel();
    ++generation;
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
    busy = true;
    failed = false;
    notifyListeners();
    try {
      final result = await Store.list(endpoint, {...current, 'offset': offset});
      if (disposed || generation != token) return;
      if (reset) rows.clear();
      needsReset = false;
      rows.addAll(result);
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
    this.docked = false,
  });
  final PageFeed feed;
  final String empty;
  final IndexedWidgetBuilder tile;
  final List<Widget> controls;
  final bool grid, docked;

  @override
  Widget build(BuildContext context) {
    final scale = MediaQuery.textScalerOf(context).scale(14) / 14;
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
                      onPressed: missing ? feed.reload : feed.more,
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
                    padding: const EdgeInsets.fromLTRB(16, 4, 16, 0),
                    sliver: grid
                        ? SliverGrid.builder(
                            gridDelegate:
                                SliverGridDelegateWithMaxCrossAxisExtent(
                                  maxCrossAxisExtent: 230,
                                  childAspectRatio: _compactCaption(context)
                                      ? (scale > 1.4 ? 0.49 : 0.60)
                                      : 0.735,
                                  crossAxisSpacing: 10,
                                  mainAxisSpacing: 10,
                                ),
                            itemCount: feed.rows.length,
                            itemBuilder: tile,
                          )
                        : SliverPrismList(
                            gap: 8,
                            itemCount: feed.rows.length,
                            itemBuilder: tile,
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
                    child: SizedBox(height: docked ? 108 : 28),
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
    this.collection = 0,
    this.title = '资源',
    this.creator,
  });
  final Store store;
  final String author, title, initialKind;
  final int collection;
  final RowData? creator;
  @override
  State<WorkPage> createState() => _WorkPageState();
}

class _WorkPageState extends State<WorkPage> {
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
  late String sort = store.order('workOrder', orders);
  bool filtersOpen = false;
  int days = 0;

  void refilter(VoidCallback update) {
    setState(update);
    feed.resetView();
  }

  void chooseKind(String next) {
    if (kind != next) refilter(() => kind = next);
  }

  late String author = widget.author;
  int since = 0;
  late bool grid = store.appearance['workLayout'] != 'list';
  Store get store => widget.store;
  late final feed = PageFeed(
    store,
    'works',
    500,
    (tables) =>
        tables.contains('resources') ||
        (widget.collection != 0 && tables.contains('library_memberships')),
    filter: () => {
      'kind': kind,
      'author': author,
      'collection': widget.collection,
      'since': since,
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
      Header(
        chosen.isEmpty ? widget.title : '已选 ${chosen.length} 项',
        back:
            widget.collection != 0 ||
            widget.author.isNotEmpty ||
            widget.initialKind.isNotEmpty,
        actions: [
          if (chosen.isNotEmpty)
            prism.IconButton(
              tooltip: '取消多选',
              onPressed: () => setState(chosen.clear),
              icon: const GlyphIcon(AppGlyphs.close),
            ),
          prism.IconButton(
            key: const ValueKey('work-layout'),
            tooltip: grid ? '列表布局' : '网格布局',
            onPressed: () {
              setState(() => grid = !grid);
              store.rememberView('workLayout', grid ? 'grid' : 'list');
              if (feed.scroll.hasClients) feed.scroll.jumpTo(0);
            },
            icon: GlyphIcon(grid ? AppGlyphs.layers : AppGlyphs.dashboard),
          ),
        ],
      ),
      LibraryDisclosure(
        store: store,
        open: chosen.isNotEmpty,
        builder: (context) => Padding(
          padding: const EdgeInsets.symmetric(horizontal: 12),
          child: Wrap(
            spacing: 4,
            children: [
              prism.TextButton(
                onPressed: () => addTo(context, store, chosen.keys.toList()),
                child: const Text('加入收藏夹'),
              ),
              prism.TextButton(
                onPressed: () =>
                    action(context, 'share', {'ids': chosen.keys.toList()}),
                child: const Text('分享'),
              ),
              prism.TextButton(
                onPressed: () => remove(context, store, chosen).then((removed) {
                  if (mounted && removed) setState(chosen.clear);
                }),
                child: const Text('删除'),
              ),
            ],
          ),
        ),
      ),
      _LibraryFeed(
        feed: feed,
        grid: grid,
        tile: tile,
        empty: '暂无符合条件的资源',
        docked:
            widget.collection == 0 &&
            widget.author.isEmpty &&
            widget.initialKind.isEmpty,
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
            padding: const EdgeInsets.symmetric(horizontal: 16),
            child: prism.SearchField(
              controller: feed.search,
              onChanged: feed.onSearch,
              hintText: '搜索作品或博主',
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 10, 16, 6),
            child: RepaintBoundary(
              child: prism.SegmentedControl<String>(
                size: prism.TonalButtonSize.bar,
                stretches: true,
                segments: [
                  for (final entry in primaryKinds.entries)
                    (entry.key, entry.value),
                ],
                value: parentKind(kind),
                onChanged: chooseKind,
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 0, 16, 6),
            child: Wrap(
              spacing: 8,
              runSpacing: 6,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                _OrderMenu(store, orders, sort, (value) {
                  store.rememberView('workOrder', value);
                  refilter(() => sort = value);
                }),
                prism.Chip(
                  label: filterLabel,
                  selected: filtersOpen,
                  opensMenu: !filtersOpen,
                  onPressed: () => setState(() => filtersOpen = !filtersOpen),
                ),
                if (hasFilters)
                  prism.TextButton(
                    onPressed: resetFilters,
                    child: const Text('重置'),
                  ),
              ],
            ),
          ),
          LibraryDisclosure(
            key: const ValueKey('media-filters'),
            store: store,
            open: filtersOpen,
            builder: (context) => SizedBox(
              width: double.infinity,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 2, 16, 10),
                child: Wrap(
                  spacing: 8,
                  runSpacing: 6,
                  children: [
                    MenuButton(
                      store: store,
                      label: fineKinds[kind] ?? '细分类型',
                      items: [
                        for (final entry in fineKinds.entries)
                          prism.PopupMenuItem(
                            label: entry.value,
                            checked: kind == entry.key,
                            onPressed: () => chooseKind(entry.key),
                          ),
                      ],
                    ),
                    if (widget.author.isEmpty)
                      prism.Chip(
                        label: author.isEmpty ? '全部博主' : '已选博主',
                        opensMenu: true,
                        onPressed: pickAuthor,
                      ),
                    MenuButton(
                      store: store,
                      label: days == 0 ? '全部日期' : '近 $days 天',
                      items: [
                        for (final d in const [0, 7, 30])
                          prism.PopupMenuItem(
                            label: d == 0 ? '全部日期' : '最近 $d 天',
                            checked: days == d,
                            onPressed: () => selectSince(d),
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    ],
  );
  Widget tile(BuildContext context, int i) {
    final row = feed.rows[i], id = number(row, 'id');
    return WorkTile(
      key: ValueKey(id),
      row: row,
      grid: grid,
      byPublication: sort == 'published' || sort == 'publishedOldest',
      selected: chosen.containsKey(id),
      open: () =>
          chosen.isEmpty ? openLocalWork(context, store, row) : toggle(row),
      hold: () => toggle(row),
      more: MenuButton(
        overMedia: grid,
        store: store,
        items: [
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
            onPressed: () =>
                remove(context, store, {id: label(row, 'revision')}),
          ),
        ],
      ),
    );
  }

  void toggle(RowData row) => setState(() {
    final id = number(row, 'id');
    if (chosen.remove(id) == null) chosen[id] = label(row, 'revision');
  });
  int get filterCount =>
      (fineKinds.containsKey(kind) ? 1 : 0) +
      (days > 0 ? 1 : 0) +
      (author != widget.author ? 1 : 0);
  bool get hasFilters => filterCount > 0;
  String get filterLabel {
    if (!hasFilters) return '筛选';
    if (filterCount > 1 || filtersOpen) return '筛选 · $filterCount';
    return fineKinds[kind] ?? (days > 0 ? '近 $days 天' : '已选博主');
  }

  void resetFilters() => refilter(() {
    if (fineKinds.containsKey(kind)) kind = '';
    author = widget.author;
    days = since = 0;
  });
  void selectSince(int value) {
    if (days == value) return;
    refilter(() {
      days = value;
      since = value == 0
          ? 0
          : DateTime.now()
                .subtract(Duration(days: value))
                .millisecondsSinceEpoch;
    });
  }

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
  const CreatorPage({super.key, required this.store, this.picker = false});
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
        tables.contains('library_creator_state'),
    filter: () => {'sort': sort, 'filter': filter},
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
      Header(widget.picker ? '筛选博主' : '博主', back: widget.picker),
      _LibraryFeed(
        feed: feed,
        tile: creatorTile,
        docked: !widget.picker,
        empty: filter == 'favorite'
            ? '还没有收藏的博主'
            : filter == 'pinned'
            ? '还没有置顶的博主'
            : '暂无符合条件的博主',
        controls: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16),
            child: prism.SearchField(
              controller: feed.search,
              hintText: '博主昵称或抖音号',
              onChanged: feed.onSearch,
            ),
          ),
          if (widget.picker) dialogAction(context, '全部博主', ''),
          if (!widget.picker)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 0),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  RepaintBoundary(
                    child: prism.SegmentedControl<String>(
                      size: prism.TonalButtonSize.bar,
                      stretches: true,
                      segments: [
                        for (final entry in filters.entries)
                          (entry.key, entry.value),
                      ],
                      value: filter,
                      onChanged: (value) {
                        if (value != filter) applyFilter(() => filter = value);
                      },
                    ),
                  ),
                  const SizedBox(height: 6),
                  Padding(
                    padding: const EdgeInsets.only(bottom: 6),
                    child: _OrderMenu(widget.store, sorts, sort, (value) {
                      widget.store.rememberView('creatorOrder', value);
                      applyFilter(() => sort = value);
                    }),
                  ),
                ],
              ),
            ),
        ],
      ),
    ],
  );

  Widget creatorTile(BuildContext context, int index) {
    final row = feed.rows[index];
    final avatar = Uri.tryParse(label(row, 'avatar'));
    final publicId = label(row, 'publicId');
    final compact = _compactCaption(context);
    final badges = <Widget>[
      if (row['pinned'] == true) ...[
        Semantics(label: '置顶', child: GlyphIcon(Glyphs.pin, size: 15)),
      ],
      if (row['favorite'] == true) ...[
        Semantics(label: '已收藏', child: GlyphIcon(AppGlyphs.star, size: 15)),
      ],
    ];
    final card = prism.Card(
      child: LibraryRow(
        leading: LibraryAvatar(
          url: avatar?.isScheme('https') == true ? avatar : null,
        ),
        title: Row(
          spacing: 5,
          children: [
            Flexible(
              child: Text(
                label(row, 'name', '昵称缺失'),
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: prism.AppTextStyle.body.of(context, emphasized: true),
              ),
            ),
            if (!compact) ...badges,
          ],
        ),
        subtitle: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            if (publicId.isNotEmpty)
              Text(
                '抖音号 $publicId',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: prism.AppTextStyle.footnote.of(context),
              ),
            const SizedBox(height: 4),
            Wrap(
              spacing: 8,
              runSpacing: 1,
              children: [
                Text(
                  "${number(row, 'works')} 件作品",
                  style: prism.AppTextStyle.footnote.of(context),
                ),
                if (compact) ...badges,
                Text(
                  fileSize(number(row, 'bytes')),
                  style: prism.AppTextStyle.footnote.of(context),
                ),
              ],
            ),
            FittedBox(
              alignment: Alignment.centerLeft,
              fit: BoxFit.scaleDown,
              child: Text(
                sort == 'earliest' || sort == 'first'
                    ? '首次下载 ${date(number(row, 'first'))}'
                    : '最近下载 ${date(number(row, 'last'))}',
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
        onTap: () => widget.picker
            ? Navigator.pop(context, label(row, 'key'))
            : pushLibraryPage<void>(
                context,
                WorkPage(
                  store: widget.store,
                  author: label(row, 'key'),
                  title: label(row, 'name', '博主作品'),
                  creator: row,
                ),
              ),
        trailing: widget.picker
            ? null
            : MenuButton(store: widget.store, items: creatorMenu(context, row)),
      ),
    );
    return widget.picker || !widget.store.effects('menu')
        ? card
        : prism.ContextMenuRegion(
            key: ValueKey(row['key']),
            menuBuilder: (_) => creatorMenu(context, row),
            child: card,
          );
  }

  List<prism.PopupMenuItem> creatorMenu(BuildContext context, RowData row) => [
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
        '收藏',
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

  @override
  Widget build(BuildContext context) => LibraryPage(
    children: [
      const Header('设置'),
      Expanded(
        child: ListView(
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 110),
          children: [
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
