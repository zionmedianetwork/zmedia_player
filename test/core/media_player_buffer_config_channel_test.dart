import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:zmedia_player/zmedia_player.dart';

const _channel = MethodChannel('zmedia_player');

List<MethodCall> _capture() {
  final calls = <MethodCall>[];
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(_channel, (MethodCall call) async {
    calls.add(call);
    return null;
  });
  return calls;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(_channel, null);
  });

  group('MediaConfig.bufferConfig crosses the channel on initialize', () {
    test('sends the four native keys, in milliseconds', () async {
      final calls = _capture();
      final player = MediaPlayer(
        playerId: 'buf-1',
        config: const MediaConfig(
          bufferConfig: BufferConfig(
            minBufferDuration: Duration(milliseconds: 1000),
            maxBufferDuration: Duration(milliseconds: 50000),
            targetBufferDuration: Duration(milliseconds: 15000),
            rebufferDuration: Duration(milliseconds: 2500),
          ),
        ),
      );
      await player.initialize();

      final init = calls.firstWhere((c) => c.method == 'initialize');
      final config = init.arguments['config'] as Map;
      expect(config['bufferConfig'], {
        'minBufferMs': 1000,
        'maxBufferMs': 50000,
        'targetBufferMs': 15000,
        'rebufferMs': 2500,
      });
    });

    test('the key is omitted when bufferConfig is null', () async {
      final calls = _capture();
      final player = MediaPlayer(playerId: 'buf-2');
      await player.initialize();

      final init = calls.firstWhere((c) => c.method == 'initialize');
      expect((init.arguments['config'] as Map).containsKey('bufferConfig'),
          isFalse);
    });
  });
}
