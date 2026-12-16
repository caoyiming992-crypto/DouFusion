import 'package:flutter/widgets.dart';

/// Application preference for the interaction feedback already present in Prism.
class PrismHaptics extends InheritedWidget {
  const PrismHaptics({super.key, required this.enabled, required super.child});
  final bool enabled;

  static bool allows(BuildContext context) =>
      context.getInheritedWidgetOfExactType<PrismHaptics>()?.enabled ?? true;

  @override
  bool updateShouldNotify(PrismHaptics oldWidget) => enabled != oldWidget.enabled;
}
