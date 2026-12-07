import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:zmedia_player/zmedia_player.dart';

/// Issue #159 (iOS): a `play()` must never be a silent no-op.
///
/// The Swift half (a play intent, a post-play check that re-issues `play` and
/// then reports an error, re-asserting play from a seek completion, and a
/// failing `play` when there is no `AVPlayer`) cannot run here -- every Dart
/// test mocks the channel; see `test/native_contract/play_reliability_test.dart`
/// for the source-level guard. These tests prove the Dart half of the
/// contract: both ways native now reports a failed play reach the host.
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  Future<void> inject(String method, Map<String, dynamic> args) async {
    const codec = StandardMethodCodec();
    final data = codec.encodeMethodCall(MethodCall(method, args));
    await TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .handlePlatformMessage('zmedia_player', data, (_) {});
    await Future<void>.delayed(Duration.zero);
  }

  void mockChannel(Future<Object?> Function(MethodCall) handler) {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('zmedia_player'), handler);
  }

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(const MethodChannel('zmedia_player'), null);
  });

  test('a native play() failure (no AVPlayer) throws PlaybackException',
      () async {
    mockChannel((call) async {
      if (call.method == 'play') {
        throw PlatformException(
          code: 'PLAY_ERROR',
          message:
              'Player not found (it was never initialized or has been disposed)',
        );
      }
      return null;
    });
    final player = MediaPlayer(playerId: 'play-159-throws');
    await player.initialize();

    await expectLater(
      player.play(),
      throwsA(isA<PlaybackException>()
          .having((e) => e.errorCode, 'errorCode', 'PLAY_ERROR')),
    );
    await player.dispose();
  });

  test(
      'a play() native could not start surfaces as an error state, not silence',
      () async {
    mockChannel((_) async => null);
    final player = MediaPlayer(playerId: 'play-159-error');
    await player.initialize();

    await inject('onStateChanged', {
      'playerId': 'play-159-error',
      'state': 'ready',
      'isBuffering': false,
      'bufferPercentage': 0.0,
    });
    await player.play(); // channel call succeeds, as in the field report

    final errors = <MediaPlayerException>[];
    final sub = player.errorStream.listen(errors.add);

    // What iOS now sends when AVPlayer is still paused after the re-issue.
    await inject('onError', {
      'playerId': 'play-159-error',
      'error': 'Playback did not start after play()',
      'category': 'UNKNOWN',
    });

    expect(errors, hasLength(1));
    expect(player.currentState.state, PlayerState.error);
    await sub.cancel();
    await player.dispose();
  });

  test('a waiting AVPlayer is reported as buffering, then playing', () async {
    mockChannel((_) async => null);
    final player = MediaPlayer(playerId: 'play-159-waiting');
    await player.initialize();
    final states = <PlayerState>[];
    final sub = player.stateStream.listen((s) => states.add(s.state));

    await inject('onStateChanged', {
      'playerId': 'play-159-waiting',
      'state': 'buffering',
      'isBuffering': true,
      'bufferPercentage': 0.0,
    });
    await inject('onStateChanged', {
      'playerId': 'play-159-waiting',
      'state': 'playing',
      'isBuffering': false,
      'bufferPercentage': 0.0,
    });

    expect(states,
        containsAllInOrder([PlayerState.buffering, PlayerState.playing]));
    await sub.cancel();
    await player.dispose();
  });
}
