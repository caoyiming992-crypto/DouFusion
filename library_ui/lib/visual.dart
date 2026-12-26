part of 'main.dart';

const _clear = Color(0x00000000);
prism.ColorScheme _ink(BuildContext c) => prism.Theme.of(c).colorScheme;
Widget _one(String text, {TextStyle? style}) =>
    Text(text, maxLines: 1, overflow: TextOverflow.ellipsis, style: style);
Widget _panel(
  BuildContext c,
  Widget child, {
  Color? tint,
  EdgeInsetsGeometry padding = EdgeInsets.zero,
  OutlinedBorder shape = prism.AppShape.lg,
}) {
  final colors = _ink(c);
  return DecoratedBox(
    decoration: ShapeDecoration(
      shape: shape.copyWith(
        side: BorderSide(color: colors.onSurface.withValues(alpha: .07)),
      ),
      color: Color.alphaBlend(
        (tint ?? _clear).withValues(alpha: tint == null ? 0 : .10),
        colors.surfaceContainerLowest.withValues(alpha: .80),
      ),
    ),
    child: Padding(padding: padding, child: child),
  );
}

Widget _touch(
  Widget child,
  VoidCallback tap, {
  OutlinedBorder shape = prism.AppShape.lg,
}) => prism.PressSurface(
  shape: shape,
  fill: _clear,
  minimum: const BoxConstraints(minHeight: 48, minWidth: 48),
  onPressed: tap,
  child: child,
);
Widget _round(BuildContext c, String hint, Widget child, VoidCallback tap) =>
    Semantics(
      button: true,
      label: hint,
      child: _touch(
        Center(
          widthFactor: 1,
          child: _panel(
            c,
            SizedBox.square(dimension: 39, child: Center(child: child)),
            shape: prism.AppShape.circle,
          ),
        ),
        tap,
        shape: prism.AppShape.circle,
      ),
    );

class _Top extends StatelessWidget implements PreferredSizeWidget {
  const _Top(
    this.title, {
    this.back = false,
    this.actions = const [],
    this.onBack,
  });
  final String title;
  final bool back;
  final VoidCallback? onBack;
  final List<Widget> actions;
  @override
  Size get preferredSize => const Size.fromHeight(58);
  @override
  Widget build(BuildContext c) => SizedBox(
    height: 58,
    child: Padding(
      padding: EdgeInsets.only(left: back ? 10 : 16, right: 10),
      child: Row(
        children: [
          if (back) ...[
            _round(
              c,
              '返回',
              const GlyphIcon(Glyphs.chevronBack),
              onBack ?? () => Navigator.maybePop(c),
            ),
            const SizedBox(width: 7),
          ],
          Expanded(
            child: Align(
              alignment: Alignment.centerLeft,
              child: FittedBox(
                fit: BoxFit.scaleDown,
                child: Text(
                  title,
                  style: prism.AppTextStyle.title1
                      .of(c, emphasized: true)
                      .copyWith(
                        fontSize: title == 'DouFusion' ? 24 : 22,
                        letterSpacing: -.6,
                        fontWeight: title == 'DouFusion'
                            ? FontWeight.w700
                            : FontWeight.w600,
                      ),
                ),
              ),
            ),
          ),
          ...actions,
        ],
      ),
    ),
  );
}

Widget _heading(BuildContext c, String text, {Widget? action, Glyph? icon}) =>
    Padding(
      padding: const EdgeInsets.fromLTRB(4, 4, 0, 0),
      child: ConstrainedBox(
        constraints: const BoxConstraints(minHeight: 48),
        child: Row(
          children: [
            if (icon != null) ...[
              GlyphIcon(icon, size: 22, color: _ink(c).primary),
              const SizedBox(width: 6),
            ],
            Expanded(
              child: Text(
                text,
                style: prism.AppTextStyle.title3
                    .of(c, emphasized: true)
                    .copyWith(fontWeight: FontWeight.w600, fontSize: 17),
              ),
            ),
            ?action,
          ],
        ),
      ),
    );
Widget _jump(String title, VoidCallback tap) => prism.TextButton(
  onPressed: tap,
  child: Row(
    mainAxisSize: MainAxisSize.min,
    children: [Text(title), const GlyphIcon(Glyphs.chevronForward, size: 14)],
  ),
);
Widget _search(
  BuildContext c,
  Store s,
  String hint,
  ValueChanged<String> change, {
  TextEditingController? controller,
  bool focus = false,
}) => _glassBar(
  c,
  s,
  prism.SearchField(
    autofocus: focus,
    controller: controller,
    onChanged: change,
    hintText: hint,
    height: 40,
    fill: _ink(c).surfaceContainerLowest.withValues(alpha: .50),
  ),
);
Widget _segment<T extends Object>(
  BuildContext c,
  Store s,
  Map<T, String> choices,
  T value,
  ValueChanged<T> set,
) => RepaintBoundary(
  child: _glassBar(
    c,
    s,
    prism.SegmentedControl<T>(
      size: prism.TonalButtonSize.bar,
      stretches: true,
      segments: [for (final e in choices.entries) (e.key, e.value)],
      value: value,
      onChanged: set,
    ),
  ),
);
Widget _primary(BuildContext c, Widget child, VoidCallback tap) {
  final colors = _ink(c);
  return prism.PressSurface(
    shape: prism.AppShape.full,
    fill: colors.primary,
    foreground: colors.onPrimary,
    minimum: const BoxConstraints(minHeight: 48),
    onPressed: tap,
    child: DefaultTextStyle(
      style: prism.AppTextStyle.subheadline
          .of(c, emphasized: true)
          .copyWith(color: colors.onPrimary),
      child: child,
    ),
  );
}

String _length(int ms) =>
    '${(ms ~/ 60000).toString().padLeft(2, '0')}:${(ms ~/ 1000 % 60).toString().padLeft(2, '0')}';

class _Poster extends StatelessWidget {
  const _Poster(
    this.row,
    this.tap, {
    this.hold,
    this.selected = false,
    this.menu,
    this.wall = false,
  });
  final RowData row;
  final VoidCallback tap;
  final VoidCallback? hold;
  final bool selected,wall;
  final List<prism.PopupMenuItem>? menu;
  @override
  Widget build(BuildContext c) {
    final k = label(row, 'kind'),
        n = number(row, 'count'),
        ms = number(row, 'duration');
    final icon = switch (k) {
      'live' || 'mixed' || 'liveAlbum' => AppGlyphs.motion,
      'video' => AppGlyphs.videoBadge,
      _ => AppGlyphs.photos,
    };
    final caption = k == 'video' && ms > 0
        ? _length(ms)
        : n > 1
        ? '$n'
        : k == 'unknown'
        ? '未知'
        : '';
    final match = _map(row['match']);
    Widget pill(String value, Glyph glyph) => DecoratedBox(
      decoration: const ShapeDecoration(
        color: Color(0x99000000),
        shape: prism.AppShape.full,
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 3),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            GlyphIcon(glyph, size: 15, color: const Color(0xffffffff)),
            if (value.isNotEmpty) ...[
              const SizedBox(width: 3),
              Flexible(
                child: _one(
                  value,
                  style: const TextStyle(
                    color: Color(0xffffffff),
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
    final title = label(row, 'title', '作品');
    final words = _strings(row['labels']).toList();
    final lead = words.isEmpty ? title : words.take(2).join(' · ')+(words.length>2 ? ' +${words.length-2}' : '');
    final details=[label(row,'author'),label(row,'analysis')].where((v)=>v.isNotEmpty).join(' · ');
    final card = Semantics(
      label: '$title · ${mediaTypes[k] ?? "媒体"} $caption',
      button: true,
      selected: selected,
      child: GestureDetector(
        onTap: tap,
        onLongPress: hold,
        child: LibraryClip(
          child: Stack(
            fit: StackFit.expand,
            children: [
              Art(number(row, 'id'), coverRef: row['coverRef'] as String?),
              if(wall)Align(alignment:Alignment.bottomCenter,child:Container(
                width:double.infinity,
                decoration:const BoxDecoration(gradient:LinearGradient(
                  begin:Alignment.topCenter,end:Alignment.bottomCenter,colors:[_clear,Color(0xB6000000)])),
                padding:const EdgeInsets.fromLTRB(10,30,9,9),
                child:Column(crossAxisAlignment:CrossAxisAlignment.start,mainAxisSize:MainAxisSize.min,children:[
                  _one(lead,style:prism.AppTextStyle.subheadline.of(c,emphasized:true).copyWith(color:const Color(0xffffffff))),
                  if(details.isNotEmpty)_caption240(c,details,lines:1,color:const Color(0xefffffff)),
                ]),
              )),
              if (selected)
                ColoredBox(
                  color: _ink(c).primary.withValues(alpha: .46),
                  child: const Center(
                    child: GlyphIcon(
                      Glyphs.check,
                      size: 36,
                      color: Color(0xffffffff),
                    ),
                  ),
                ),
              if (match.isNotEmpty)
                Positioned(
                  left: 5,
                  top: 5,
                  right: 5,
                  child: Align(
                    alignment: Alignment.topLeft,
                    child: pill(label(match, 'tag'), Glyphs.eye),
                  ),
                ),
              Positioned(
                bottom: wall?null:6,top:wall?8:null,
                right: 5,
                left: 5,
                child: Align(
                  alignment: wall?Alignment.topLeft:Alignment.bottomRight,
                  child: pill(caption, icon),
                ),
              ),
            ],
          ),
        ),
      ),
    );
    return menu == null
        ? card
        : prism.ContextMenuRegion(menuBuilder: (_) => menu!, child: card);
  }
}

Color? _accent(Object? raw) {
  if (raw is! String || !RegExp(r'^#[0-9a-fA-F]{6}$').hasMatch(raw))
    return null;
  return Color(0xff000000 | int.parse(raw.substring(1), radix: 16));
}

String _hex(Color c) =>
    '#${(c.toARGB32() & 0xffffff).toRadixString(16).padLeft(6, '0').toUpperCase()}';
prism.ThemeData _theme(prism.ThemeData base, Object? raw) {
  final color = _accent(raw);
  if (color == null) return base;
  final b = base.colorScheme;
  final chosen = prism.ColorScheme.fromSeed(
    seedColor: color,
    brightness: b.brightness,
    style: prism.ColorStyle.vivid,
  );
  Color ink = color;
  final bg = b.surface.computeLuminance();
  for (int i = 0; i < 14; i++) {
    final fg = ink.computeLuminance();
    if ((fg > bg ? (fg + .05) / (bg + .05) : (bg + .05) / (fg + .05)) >= 4.5)
      break;
    ink = Color.lerp(ink, b.onSurface, .12)!;
  }
  return prism.ThemeData(
    colorScheme: b.copyWith(
      primary: ink,
      onPrimary: ink.computeLuminance() > .179
          ? const Color(0xff000000)
          : const Color(0xffffffff),
      primaryContainer: chosen.primaryContainer,
      onPrimaryContainer: chosen.onPrimaryContainer,
    ),
  );
}

class _Palette extends StatefulWidget {
  const _Palette(this.store);
  final Store store;
  @override
  State<_Palette> createState() => _PaletteState();
}

class _PaletteState extends State<_Palette> {
  late final input = TextEditingController(
    text: label(widget.store.appearance, 'accent', '#007AFF'),
  );
  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  void set(Color color) => setState(() => input.text = _hex(color));
  @override
  Widget build(BuildContext c) {
    final value = _accent(input.text.trim());
    final base = MediaQuery.platformBrightnessOf(c) == Brightness.dark
        ? _LibraryAppState.darkTheme
        : _LibraryAppState.lightTheme;
    final paint = _theme(base, input.text.trim()).colorScheme;
    Future<void> save(String? raw) async {
      try {
        await widget.store.accent(raw);
        if (c.mounted) Navigator.pop(c);
      } on PlatformException catch (e) {
        if (c.mounted) await modal(c, title: '保存失败', message: e.message);
      }
    }

    return LibraryPage(
      children: [
        Header(
          '主题色',
          back: true,
          actions: [
            prism.TextButton(
              onPressed: () => Navigator.pop(c),
              child: const Text('取消'),
            ),
          ],
        ),
        Expanded(
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              _panel(
                c,
                Column(
                  children: [
                    _heading(c, '局部预览'),
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            '选中状态',
                            style: TextStyle(color: paint.primary),
                          ),
                        ),
                        DecoratedBox(
                          decoration: ShapeDecoration(
                            shape: prism.AppShape.full,
                            color: paint.primary,
                          ),
                          child: Padding(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 18,
                              vertical: 10,
                            ),
                            child: Text(
                              '智能分组',
                              style: TextStyle(color: paint.onPrimary),
                            ),
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
                padding: const EdgeInsets.all(16),
              ),
              _section('预设颜色'),
              Wrap(
                children: [
                  for (final code in [
                    0xff007aff,
                    0xff007969,
                    0xff5841b7,
                    0xffc73865,
                    0xffd7630a,
                    0xff596474,
                  ])
                    _touch(
                      SizedBox.square(
                        dimension: 35,
                        child: ColoredBox(color: Color(code)),
                      ),
                      () => set(Color(code)),
                      shape: prism.AppShape.circle,
                    ),
                ],
              ),
              _section('取色盘'),
              LayoutBuilder(
                builder: (c, b) {
                  void sample(Offset p) => set(
                    HSVColor.fromAHSV(
                      1,
                      (p.dx / b.maxWidth).clamp(0, .999) * 360,
                      1 - (1 - p.dy / 162).clamp(.0, 1.0) * .85,
                      1 - (p.dy / 162 - .50).clamp(0.0, .5) * 1.5,
                    ).toColor(),
                  );
                  return GestureDetector(
                    onTapDown: (e) => sample(e.localPosition),
                    onPanUpdate: (e) => sample(e.localPosition),
                    child: LibraryClip(
                      child: CustomPaint(
                        size: Size(b.maxWidth, 162),
                        painter: const _Spectrum(),
                      ),
                    ),
                  );
                },
              ),
              const SizedBox(height: 16),
              prism.TextField(
                controller: input,
                decoration: const prism.InputDecoration(hintText: '#RRGGBB'),
                onChanged: (_) => setState(() {}),
              ),
              if (value == null)
                Text(
                  '请输入 # 和六位十六进制颜色值',
                  style: TextStyle(color: _ink(c).error),
                ),
              const SizedBox(height: 18),
              prism.FilledButton(
                onPressed: value == null ? null : () => save(_hex(value)),
                child: const Text('应用'),
              ),
              prism.TextButton(
                onPressed: () => save(null),
                child: const Text('恢复默认'),
              ),
            ],
          ),
        ),
      ],
    );
  }
}

class _Spectrum extends CustomPainter {
  const _Spectrum();
  @override
  void paint(Canvas canvas, Size size) {
    for (int i = 0; i < 54; i++) {
      final y = i / 54;
      final colors = [
        for (int j = 0; j <= 12; j++)
          HSVColor.fromAHSV(
            1,
            j * 30.0,
            1 - (1 - y) * .85,
            1 - (y - .5).clamp(.0, .5) * 1.5,
          ).toColor(),
      ];
      final rect = Rect.fromLTWH(
        0,
        size.height * y,
        size.width,
        size.height / 54 + 1,
      );
      canvas.drawRect(
        rect,
        Paint()..shader = LinearGradient(colors: colors).createShader(rect),
      );
    }
  }

  @override
  bool shouldRepaint(_Spectrum oldDelegate) => false;
}

Future<T?> _sheet<T>(BuildContext context, Store store, WidgetBuilder builder) {
  if (store.motion != 'off' && !MediaQuery.disableAnimationsOf(context))
    return prism.showSheet<T>(context: context, builder: builder);
  return showGeneralDialog<T>(
    context: context,
    barrierDismissible: true,
    barrierLabel: '关闭',
    transitionDuration: Duration.zero,
    pageBuilder: (c, _, _) => SafeArea(
      child: Align(
        alignment: Alignment.bottomCenter,
        child: FractionallySizedBox(
          heightFactor: .8,
          child: _panel(c, builder(c)),
        ),
      ),
    ),
  );
}
