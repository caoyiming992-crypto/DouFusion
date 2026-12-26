import 'package:flutter/widgets.dart';
import 'package:prism_ui/button.dart';
import 'package:prism_ui/card_surface.dart';
import 'package:prism_ui/context.dart';
import 'package:prism_ui/measure.dart';
import 'package:prism_ui/metrics.dart';
import 'package:prism_ui/press_surface.dart';
import 'package:prism_ui/shape.dart';
import 'package:prism_ui/surface.dart';
import 'package:prism_ui/text_style.dart';
import 'package:prism_ui/typography.dart';

const _slideDuration = Duration(milliseconds: 250);
const _slideCurve = Curves.easeOutCubic;

class SegmentedControl<T> extends StatelessWidget {
  const SegmentedControl({
    super.key,
    required this.segments,
    required this.value,
    required this.onChanged,
    this.size,
    this.stretches = false,
  }) : assert(!stretches || size != null, 'only a sized control stretches');

  static const double _inset = 4;
  static const double _sizedInset = 2;
  static int _labelInsetOf(TonalButtonSize size) =>
      size == TonalButtonSize.compact ? 10 : 14;

  final List<(T, String)> segments;
  final T value;
  final ValueChanged<T> onChanged;

  /// Stands as tall as this button size, each segment as wide as its label.
  final TonalButtonSize? size;

  /// Shares the width it is given equally among the segments at [size]'s
  /// height, where a sized control fits each segment to its label.
  final bool stretches;

  @override
  Widget build(BuildContext context) => stretches && segments.length > 1
      ? _Scrub<T>(this)
      : _bar(context, null);

  Widget _bar(BuildContext context, double? position) {
    final colorScheme = context.colorScheme;
    final count = segments.length;
    final index = position?.round() ?? segments.indexWhere((segment) => segment.$1 == value);
    final selected = index >= 0 ? segments[index].$1 : value;
    final size = this.size;
    final labelStyle = size == TonalButtonSize.compact
        ? AppTextStyle.footnote
        : AppTextStyle.subheadline;
    TextStyle styleOf({required bool emphasized}) {
      final style = labelStyle.of(context, emphasized: emphasized);
      return size == null ? style : style.toTabular;
    }

    final inset = size == null ? _inset : _sizedInset;
    List<int>? widths;
    if (size != null && !stretches) {
      final measure = MeasureScope.of(context);
      final style = styleOf(emphasized: true);
      widths = [
        for (final (_, label) in segments)
          measure.computeTextSize(Text(label, style: style)).width.ceil() +
              2 * _labelInsetOf(size),
      ];
    }
    Widget segment(T option, String label) => PressSurface(
      fill: const Color(0x00000000),
      shape: AppShape.full,
      look: option == selected ? PressLook.none : PressLook.ink,
      ringStandsOff: option == selected,
      selected: option == selected,
      childFills: true,
      // A null onPressed would unfocus the selected segment.
      onPressed: option == selected ? () {} : () => onChanged(option),
      child: Center(
        child: AnimatedDefaultTextStyle(
          duration: context.motionDuration(_slideDuration),
          style: styleOf(emphasized: option == selected).copyWith(
            color: option == selected
                ? colorScheme.onPrimary
                : colorScheme.onSurfaceVariant,
          ),
          child: Text(label, maxLines: 1, overflow: TextOverflow.ellipsis),
        ),
      ),
    );
    final thumb = DecoratedBox(
      decoration: ShapeDecoration(
        color: colorScheme.primary,
        shape: AppShape.full,
      ),
    );
    final shares = widths ?? List.filled(count, 1);
    final whole = shares.fold(0, (sum, share) => sum + share);
    return Container(
      width: widths == null ? null : whole + 2 * inset,
      height: size?.button ?? viewSwitcherHeight,
      padding: EdgeInsets.all(inset),
      decoration: ShapeDecoration(
        color: context.raisedSurfaceLevel.colorOf(colorScheme),
        shape: AppShape.full,
      ),
      child: Stack(
        children: [
          if (index >= 0)
            TweenAnimationBuilder<Rect?>(
              tween: RectTween(
                end: Rect.fromLTWH(
                  (position ?? shares.take(index).fold<int>(0, (sum, share) => sum + share)) / whole,
                  0,
                  shares[index] / whole,
                  1,
                ),
              ),
              duration: position == null ? context.motionDuration(_slideDuration) : Duration.zero,
              curve: _slideCurve,
              builder: (context, span, child) => Align(
                alignment: AlignmentDirectional(
                  span!.width < 1 ? 2 * span.left / (1 - span.width) - 1 : 0,
                  0,
                ),
                child: FractionallySizedBox(
                  widthFactor: span.width,
                  heightFactor: 1,
                  child: child,
                ),
              ),
              child: thumb,
            ),
          Row(
            children: [
              for (final (index, (option, label)) in segments.indexed)
                Expanded(flex: shares[index], child: segment(option, label)),
            ],
          ),
        ],
      ),
    );
  }
}

// DouFusion only extends equal-width controls. No owner writes while dragging.
// Keep Prism's existing drawing and use its normal tween for the final snap.
class _Scrub<T> extends StatefulWidget {
  const _Scrub(this.bar);
  final SegmentedControl<T> bar;

  @override
  State<_Scrub<T>> createState() => _ScrubState<T>();
}

class _ScrubState<T> extends State<_Scrub<T>> {
  double? position;

  void move(double x) {
    final width = context.size!.width;
    const pad = SegmentedControl._sizedInset;
    if (width <= pad * 2) return;
    final count = widget.bar.segments.length;
    final start = Directionality.of(context) == TextDirection.rtl ? width - x : x;
    final next = ((start - pad) * count / (width - pad * 2) - .5)
        .clamp(0, count - 1).toDouble();
    if (position != next) setState(() => position = next);
  }

  @override
  void didUpdateWidget(_Scrub<T> oldWidget) {
    super.didUpdateWidget(oldWidget);
    final was = oldWidget.bar;
    final now = widget.bar;
    if (now.value != was.value || now.segments.length != was.segments.length) {
      position = null;
    }
  }

  void release(bool choose) {
    final stop = position?.round();
    if (stop == null) return;
    setState(() => position = null);
    final bar = widget.bar;
    final value = bar.segments[stop].$1;
    if (choose && value != bar.value) bar.onChanged(value);
  }

  @override
  Widget build(BuildContext context) => GestureDetector(
    behavior: HitTestBehavior.opaque,
    excludeFromSemantics: true,
    onHorizontalDragStart: (e) => move(e.localPosition.dx),
    onHorizontalDragUpdate: (e) => move(e.localPosition.dx),
    onHorizontalDragEnd: (_) => release(true),
    onHorizontalDragCancel: () => release(false),
    // A recognised drag reports end even on an OS pointer cancellation.
    child: Listener(
      onPointerCancel: (_) => release(false),
      child: widget.bar._bar(context, position),
    ),
  );
}
