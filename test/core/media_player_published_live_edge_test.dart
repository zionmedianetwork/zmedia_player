// Issue #120: `PlaybackState.publishedLiveEdgeOffset`, the additive,
// explicitly nullable, signed companion to `liveEdgeOffset`.
//
// Pins the DATA CONTRACT (`publishedLiveEdgeOffset` key on the
// `onPositionChanged` payload, signed int/double milliseconds, absent when
// unknowable) and the model behaviour (copyWith/clear flag, equality,
// `isAtPublishedLiveEdgeWithin`). Native computation is not testable from Dart;
// the iOS formula is pending on-device validation (see the dartdoc).
//
// Harness matches media_player_live_edge_test.dart.

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:zmedia_player/zmedia_player.dart';

const _channel = MethodChannel('zmedia_player');

Future<void> _inject(Map<String, dynamic> arguments) async {
  const codec = StandardMethodCodec();
  final data =
      codec.encodeMethodCall(MethodCall('onPositionChanged', arguments));
  await TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .handlePlatformMessage(_channel.name, data, (ByteData? reply) {});
  await Future<void>.delayed(Duration.zero);
}

const _liveItem = MediaItem(
  id: 'live',
  title: 'Live',
  url: 'https://cdn.example.com/live.m3u8',
  isLive: true,
);

const _vodItem = MediaItem(
  id: 'vod',
  title: 'VOD',
  url: 'https://cdn.example.com/movie.mp4',
);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(_channel, (MethodCall call) async => null);
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(_channel, null);
  });

  group('PlaybackState.publishedLiveEdgeOffset', () {
    test('defaults to null and does not affect liveEdgeOffset semantics', () {
      const state = PlaybackState(
        state: PlayerState.playing,
        liveEdgeOffset: Duration(milliseconds: 400),
      );
      expect(state.publishedLiveEdgeOffset, isNull);
      expect(
          state.isAtPublishedLiveEdgeWithin(const Duration(days: 1)), isFalse);
      expect(state.isAtLiveEdge, isTrue);
    });

    test('copyWith sets, preserves and clears the value', () {
      const base = PlaybackState(state: PlayerState.playing);
      final set =
          base.copyWith(publishedLiveEdgeOffset: const Duration(seconds: 18));
      expect(set.publishedLiveEdgeOffset, const Duration(seconds: 18));
      expect(
          set
              .copyWith(position: const Duration(seconds: 1))
              .publishedLiveEdgeOffset,
          const Duration(seconds: 18));
      expect(
          set
              .copyWith(clearPublishedLiveEdgeOffset: true)
              .publishedLiveEdgeOffset,
          isNull);
      expect(
          set
              .copyWith(
                publishedLiveEdgeOffset: const Duration(seconds: 3),
                clearPublishedLiveEdgeOffset: true,
              )
              .publishedLiveEdgeOffset,
          isNull);
    });

    test('== / hashCode / toString account for the field', () {
      const a = PlaybackState(
          state: PlayerState.playing,
          publishedLiveEdgeOffset: Duration(seconds: 18));
      const b = PlaybackState(
          state: PlayerState.playing,
          publishedLiveEdgeOffset: Duration(seconds: 18));
      const c = PlaybackState(
          state: PlayerState.playing,
          publishedLiveEdgeOffset: Duration(seconds: 45));
      expect(a, equals(b));
      expect(a.hashCode, equals(b.hashCode));
      expect(a, isNot(equals(c)));
      expect(a, isNot(equals(const PlaybackState(state: PlayerState.playing))));
      expect(a.toString(), contains('publishedLiveEdgeOffset'));
    });

    test('isAtPublishedLiveEdgeWithin: boundary, negative, null', () {
      const tolerance = Duration(seconds: 20);
      PlaybackState at(Duration? d) =>
          PlaybackState(state: PlayerState.playing, publishedLiveEdgeOffset: d);

      expect(
          at(const Duration(seconds: 19))
              .isAtPublishedLiveEdgeWithin(tolerance),
          isTrue);
      expect(at(tolerance).isAtPublishedLiveEdgeWithin(tolerance), isTrue,
          reason: 'boundary is inclusive, like isAtLiveEdgeWithin');
      expect(
          at(const Duration(seconds: 20, milliseconds: 1))
              .isAtPublishedLiveEdgeWithin(tolerance),
          isFalse);
      expect(
          at(const Duration(milliseconds: -300))
              .isAtPublishedLiveEdgeWithin(tolerance),
          isTrue,
          reason: 'a negative value is at the edge');
      expect(at(null).isAtPublishedLiveEdgeWithin(tolerance), isFalse);
    });
  });

  group('onPositionChanged parsing of publishedLiveEdgeOffset', () {
    test('present: parsed independently of liveEdgeOffset', () async {
      final player = MediaPlayer(playerId: 'ple_present');
      await player.initialize();
      await player.load(_liveItem);

      await _inject({
        'playerId': 'ple_present',
        'position': 1000,
        'positionBasis': 'liveWindow',
        'liveEdgeOffset': 400,
        'publishedLiveEdgeOffset': 18250,
      });

      expect(player.liveEdgeOffset, const Duration(milliseconds: 400));
      expect(
          player.publishedLiveEdgeOffset, const Duration(milliseconds: 18250));
      expect(
          player.currentState
              .isAtPublishedLiveEdgeWithin(const Duration(seconds: 20)),
          isTrue);

      player.dispose();
    });

    test('absent: null, and it clears a previously known value', () async {
      final player = MediaPlayer(playerId: 'ple_absent');
      await player.initialize();
      await player.load(_liveItem);

      await _inject({
        'playerId': 'ple_absent',
        'position': 1000,
        'positionBasis': 'liveWindow',
        'liveEdgeOffset': 400,
        'publishedLiveEdgeOffset': 18000,
      });
      expect(player.publishedLiveEdgeOffset, const Duration(seconds: 18));

      // Native can no longer answer (e.g. #109 guard rejected it on Android).
      await _inject({
        'playerId': 'ple_absent',
        'position': 1500,
        'positionBasis': 'liveWindow',
        'liveEdgeOffset': 500,
      });
      expect(player.publishedLiveEdgeOffset, isNull,
          reason: 'a stale value must not outlive native losing the answer');
      expect(player.liveEdgeOffset, const Duration(milliseconds: 500),
          reason: 'liveEdgeOffset is independent');

      player.dispose();
    });

    test('negative is reported as the truth, not clamped', () async {
      final player = MediaPlayer(playerId: 'ple_negative');
      await player.initialize();
      await player.load(_liveItem);

      await _inject({
        'playerId': 'ple_negative',
        'position': 1000,
        'positionBasis': 'liveWindow',
        'publishedLiveEdgeOffset': -250,
      });

      expect(
          player.publishedLiveEdgeOffset, const Duration(milliseconds: -250));

      player.dispose();
    });

    test('a double value is accepted', () async {
      final player = MediaPlayer(playerId: 'ple_double');
      await player.initialize();
      await player.load(_liveItem);

      await _inject({
        'playerId': 'ple_double',
        'position': 1000,
        'publishedLiveEdgeOffset': 2500.0,
      });

      expect(
          player.publishedLiveEdgeOffset, const Duration(milliseconds: 2500));

      player.dispose();
    });

    test('loading a new item drops the previous item\'s value', () async {
      final player = MediaPlayer(playerId: 'ple_reload');
      await player.initialize();
      await player.load(_liveItem);
      await _inject({
        'playerId': 'ple_reload',
        'position': 1000,
        'publishedLiveEdgeOffset': 18000,
      });
      expect(player.publishedLiveEdgeOffset, isNotNull);

      await player.load(_vodItem);
      expect(player.publishedLiveEdgeOffset, isNull);

      player.dispose();
    });

    test('exposed on MediaController', () async {
      final controller = MediaController.create(playerId: 'ple_controller');
      await controller.load(_liveItem);
      expect(controller.publishedLiveEdgeOffset, isNull);

      await _inject({
        'playerId': 'ple_controller',
        'position': 1000,
        'publishedLiveEdgeOffset': 21000,
      });
      expect(controller.publishedLiveEdgeOffset, const Duration(seconds: 21));

      controller.dispose();
    });
  });
}
