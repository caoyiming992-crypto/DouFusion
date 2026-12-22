import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/widgets.dart';
import 'package:flutter/services.dart' show MethodChannel;
import 'package:prism_ui/icons/glyph_icon.dart';
import 'package:prism_ui/icons/glyphs.dart';
import 'package:prism_ui/prism_ui.dart' as prism;

import 'app_glyphs.dart';

final libraryBarIdle = Listenable.merge(const []);
final libraryBarNotLoading = ValueNotifier(false);

class LibraryPage extends StatelessWidget {
  const LibraryPage({super.key, required this.children});
  final List<Widget> children;

  @override
  Widget build(BuildContext context) => prism.SurfaceScope(
    level: prism.SurfaceLevel.page,
    child: prism.PrismScaffold(
      bar: children.first as PreferredSizeWidget,
      headerBuilder: (_) => const SizedBox.shrink(),
      backgroundColor: prism.SurfaceLevel.page.colorOf(
        prism.Theme.of(context).colorScheme,
      ),
      body: Column(children: children.sublist(1)),
    ),
  );
}

class RowSpacing extends InheritedWidget {
  const RowSpacing({super.key, required this.extra, required super.child});
  final double extra;
  @override
  bool updateShouldNotify(RowSpacing oldWidget) => oldWidget.extra != extra;
}

class LibraryRow extends StatelessWidget {
  const LibraryRow({
    super.key,
    this.leading,
    required this.title,
    this.subtitle,
    this.trailing,
    this.onTap,
  });
  final Widget? leading, subtitle, trailing;
  final Widget title;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final inset =
        context.dependOnInheritedWidgetOfExactType<RowSpacing>()?.extra ?? 0;
    final body = Padding(
      padding: EdgeInsets.symmetric(vertical: inset),
      child: prism.ListRow(
        leading: leading,
        title: DefaultTextStyle.merge(
          style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w500),
          child: title,
        ),
        subtitle: subtitle == null
            ? null
            : DefaultTextStyle.merge(
                style: const TextStyle(fontSize: 12),
                child: subtitle!,
              ),
        trailing: trailing,
      ),
    );
    return onTap == null
        ? body
        : prism.PressSurface(
            fill: const Color(0x00000000),
            shape: prism.AppShape.lg,
            onPressed: onTap,
            child: body,
          );
  }
}

class LibraryClip extends StatelessWidget {
  const LibraryClip({super.key, required this.child});
  final Widget child;

  @override
  Widget build(BuildContext context) => ClipPath(
    clipper: ShapeBorderClipper(shape: prism.AppShape.sm),
    child: child,
  );
}

class LibraryAvatar extends StatelessWidget {
  const LibraryAvatar({super.key, this.url, this.size = 50});
  final double size;
  final Uri? url;

  @override
  Widget build(BuildContext context) {
    final colors = prism.Theme.of(context).colorScheme;
    const placeholder = Center(child: GlyphIcon(AppGlyphs.account));
    return SizedBox.square(
      dimension: size,
      child: prism.Surface(
        shape: prism.AppShape.circle,
        clipBehavior: Clip.antiAlias,
        color: colors.surfaceContainerHighest,
        child: url == null
            ? placeholder
            : ValueListenableBuilder<bool>(
                valueListenable: _avatars.visible,
                builder: (_, visible, _) => visible
                    ? FutureBuilder<Uint8List?>(
                        future: _avatars.load(url!),
                        builder: (_, snapshot) {
                          final bytes = snapshot.data;
                          return bytes == null
                              ? placeholder
                              : Image.memory(
                                  bytes,
                                  cacheWidth: 96,
                                  fit: BoxFit.cover,
                                  errorBuilder: (_, _, _) => placeholder,
                                );
                        },
                      )
                    : placeholder,
              ),
      ),
    );
  }
}

final _avatars = _ForegroundAvatars();

class _ForegroundAvatars {
  final visible = ValueNotifier(
    WidgetsBinding.instance.lifecycleState == AppLifecycleState.resumed,
  );
  final _bytes = <Uri, Future<Uint8List?>>{};
  HttpClient? _client;

  _ForegroundAvatars() {
    AppLifecycleListener(
      onStateChange: (state) {
        final active = state == AppLifecycleState.resumed;
        if (!active) {
          _client?.close(force: true);
          _client = null;
          _bytes.clear();
        }
        visible.value = active;
      },
    );
  }

  Future<Uint8List?> load(Uri url) {
    if (!visible.value) return Future.value(null);
    final cached = _bytes[url];
    if (cached != null) return cached;
    if (_bytes.length >= 32) _bytes.remove(_bytes.keys.first);
    return _bytes[url] = _fetch(url);
  }

  Future<Uint8List?> _fetch(Uri url) async {
    const channel = MethodChannel('doufusion/media-library');
    try {
      final local = await channel.invokeMethod<Uint8List>('avatar', {
        'url': url.toString(),
      });
      if (local != null) return local;
    } on Exception {
      /* A missing local preview can still be fetched while visible. */
    }
    if (!visible.value) return null;
    final client = _client ??= (HttpClient()
      ..connectionTimeout = const Duration(seconds: 8));
    try {
      final response = await client
          .getUrl(url)
          .then((request) => request.close());
      const maxBytes = 2 * 1024 * 1024;
      final data = BytesBuilder(copy: false);
      await for (final chunk in response.timeout(const Duration(seconds: 10))) {
        if (!visible.value ||
            _client != client ||
            response.statusCode != 200 ||
            data.length + chunk.length > maxBytes)
          return null;
        data.add(chunk);
      }
      if (_client != client || data.isEmpty) return null;
      final result = data.takeBytes();
      try {
        await channel.invokeMethod<void>('avatar', {
          'url': url.toString(),
          'bytes': result,
        });
      } on Exception {
        /* Best-effort persistence. */
      }
      return result;
    } on Exception {
      return null;
    }
  }
}

class LibraryPromptField extends StatefulWidget {
  const LibraryPromptField({
    super.key,
    required this.initialValue,
    required this.hint,
    required this.onChanged,
    required this.onSubmitted,
    this.autofocus = false,
  });
  final String initialValue, hint;
  final ValueChanged<String> onChanged, onSubmitted;
  final bool autofocus;
  @override
  State<LibraryPromptField> createState() => _LibraryPromptFieldState();
}

class _LibraryPromptFieldState extends State<LibraryPromptField> {
  late final controller = TextEditingController(text: widget.initialValue);
  @override
  void dispose() {
    controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => prism.TextField(
    controller: controller,
    autofocus: widget.autofocus,
    decoration: prism.InputDecoration(
      hintText: widget.hint,
      border: prism.AppShape.input,
    ),
    onChanged: widget.onChanged,
    onSubmitted: widget.onSubmitted,
  );
}

class LibraryStaticSwitch extends StatelessWidget {
  const LibraryStaticSwitch({
    super.key,
    required this.value,
    required this.onChanged,
  });
  final bool value;
  final ValueChanged<bool> onChanged;
  @override
  Widget build(BuildContext context) {
    final colors = prism.Theme.of(context).colorScheme;
    return Semantics(
      toggled: value,
      child: prism.PressRegion(
        onTap: () => onChanged(!value),
        shape: prism.AppShape.full,
        child: prism.Surface(
          shape: prism.AppShape.full,
          color: value
              ? colors.primaryContainer
              : colors.surfaceContainerHighest,
          child: SizedBox(
            width: prism.Switch.trackWidth,
            height: prism.Switch.trackHeight,
            child: Align(
              alignment: value ? Alignment.centerRight : Alignment.centerLeft,
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 4),
                child: prism.Surface(
                  shape: prism.AppShape.circle,
                  color: value ? colors.primary : colors.onSurfaceVariant,
                  child: const SizedBox.square(dimension: 24),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// Keep the standard tap target. Only a glyph on a photograph needs its own backing.
class LibraryMoreButton extends StatelessWidget {
  const LibraryMoreButton({
    super.key,
    required this.open,
    required this.overMedia,
  });
  final VoidCallback open;
  final bool overMedia;

  @override
  Widget build(BuildContext context) {
    final colors = prism.Theme.of(context).colorScheme;
    final glyph = GlyphIcon(
      AppGlyphs.more,
      size: 20,
      color: colors.onSurfaceVariant,
    );
    return prism.IconButton(
      onPressed: open,
      tooltip: '更多操作',
      padding: EdgeInsets.zero,
      icon: overMedia
          ? prism.Surface(
              shape: prism.AppShape.circle,
              color: colors.surfaceContainerHighest,
              child: SizedBox.square(
                dimension: 30,
                child: Center(child: glyph),
              ),
            )
          : glyph,
    );
  }
}

class LibraryPlainMenu extends StatelessWidget {
  const LibraryPlainMenu({
    super.key,
    required this.items,
    this.label,
    this.fast = false,
    this.overMedia = false,
  });
  final bool fast, overMedia;
  final List<prism.PopupMenuItem> items;
  final String? label;

  @override
  Widget build(BuildContext context) {
    void open() => showGeneralDialog<void>(
      context: context,
      barrierLabel: '关闭菜单',
      barrierDismissible: true,
      barrierColor: prism.Theme.of(context).colorScheme.alertScrim,
      transitionDuration: fast
          ? const Duration(milliseconds: 120)
          : Duration.zero,
      transitionBuilder: (_, animation, _, child) =>
          fast ? FadeTransition(opacity: animation, child: child) : child,
      pageBuilder: (dialogContext, _, _) => Center(
        child: SizedBox(
          width: 280,
          child: prism.Card(
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  for (final item in items)
                    LibraryRow(
                      title: Text(item.label),
                      trailing: item.checked == true
                          ? const GlyphIcon(Glyphs.check)
                          : null,
                      leading: item.glyph == null
                          ? null
                          : GlyphIcon(item.glyph!),
                      onTap: () {
                        Navigator.pop(dialogContext);
                        item.onPressed?.call();
                      },
                    ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
    return label == null
        ? LibraryMoreButton(open: open, overMedia: overMedia)
        : prism.Chip(label: label!, opensMenu: true, onPressed: open);
  }
}
