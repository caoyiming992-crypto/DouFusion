import 'package:flutter_test/flutter_test.dart';
import 'package:library_ui/main.dart';

void main() {
  final now = DateTime(2026, 1, 1);
  final words = <String, Object?>{
    'words': [
      for (final t in ['长裙', '裙', '舞蹈', '靴子', '围巾']) {'tag': t},
      {'tag': '停用', 'disabled': true},
    ],
    'aliases': {'跳舞': '舞蹈'},
  };
  test('最长匹配、别名、跨年日期、媒体和同画面', () {
    final q = parseQuery250('最近一周的长裙和跳舞同画面视频，不含围巾', words, now);
    expect(q['all'], ['长裙', '舞蹈']);
    expect(q['no'], ['围巾']);
    expect(q['same'], true);
    expect(q['kind'], 'video');
    expect(q['since'], DateTime(2025, 12, 26).millisecondsSinceEpoch);
    expect(q['unknown'], isEmpty);
  });
  test('或不放宽前面的必选，停用与未知不生成新标签', () {
    final q = parseQuery250('舞蹈且长裙或靴子，停用，未知', words, now);
    expect(q['all'], ['舞蹈']);
    expect(q['any'], ['长裙', '靴子']);
    expect(q['unknown'], ['停用', '未知']);
  });

  test('三个备选词不吞掉必选词，空格不取消排除', () {
    final q = parseQuery250('舞蹈且长裙或靴子或围巾，不含 裙', words, now);
    expect(q['all'], ['舞蹈']);
    expect(q['any'], ['长裙', '靴子', '围巾']);
    expect(q['no'], ['裙']);
    expect(q['unknown'], isEmpty);
  });
  test('跨图、跨帧和同镜头分别保留匹配范围', () {
    expect(parseQuery250('跳舞同镜头靴子', words, now)['same'], true);
    expect(parseQuery250('跳舞跨帧靴子', words, now)['same'], false);
  });
}
