import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

/// Issues #159 / #160 drift guard for the iOS native layer.
///
/// The channel is mocked in every Dart test and `flutter analyze` cannot see
/// Swift, so parse the source as text (same technique as
/// paused_seek_position_test.dart). On-device verification is still required.
void main() {
  final src =
      File('ios/zmedia_player/Sources/zmedia_player/MediaPlayerManager.swift')
          .readAsStringSync();

  String bodyAfter(String signature, {String? within}) {
    final from = within == null ? 0 : src.indexOf(within);
    expect(from, greaterThanOrEqualTo(0), reason: 'missing $within');
    final start = src.indexOf(signature, from);
    expect(start, greaterThanOrEqualTo(0), reason: 'missing $signature');
    final open = src.indexOf('{', start);
    var depth = 0;
    var i = open;
    for (; i < src.length; i++) {
      if (src[i] == '{') depth++;
      if (src[i] == '}' && --depth == 0) break;
    }
    return src.substring(open, i + 1);
  }

  group('#159 play() is never a silent no-op', () {
    test('instance play() reports a missing AVPlayer and the manager throws',
        () {
      expect(src, contains('func play() -> Bool'));
      final manager = bodyAfter('func play(playerId: String) throws');
      expect(manager, contains('guard playerInstance.play() else'));
      expect(manager, contains('MediaPlayerError.playerNotFound'));
    });

    test('play() arms a verification that re-issues then reports an error', () {
      final play = bodyAfter('func play() -> Bool');
      expect(play, contains('playIntentActive = true'));
      expect(play, contains('schedulePlayVerification('));
      final verify = bodyAfter('private func schedulePlayVerification(');
      expect(verify, contains('applyPlayRequest(to: player)'));
      expect(verify, contains('notifyError('));
    });

    test('every intent-ending call clears the intent', () {
      for (final sig in [
        'func pause()',
        'func stop()',
        'func dispose()',
        'func loadMediaItem(mediaItem: [String: Any]',
      ]) {
        expect(bodyAfter(sig, within: 'class MediaPlayerInstance'),
            contains('endPlayIntent()'),
            reason: sig);
      }
    });

    test('a seek completion re-applies a pending play', () {
      final seek = bodyAfter('private func performSeek(');
      expect(seek, contains('isPlayRequestStranded('));
      expect(seek, contains('applyPlayRequest(to: player)'));
    });

    test('item readyToPlay reports a waiting player as buffering, not playing',
        () {
      final ready = bodyAfter('private func handlePlayerItemStatusChange(');
      expect(ready, contains('timeControlStatus == .playing'));
      expect(ready,
          contains('timeControlStatus == .waitingToPlayAtSpecifiedRate'));
    });
  });

  group('#160 audio session work is skipped and off the main thread', () {
    test('coordinator skips an unchanged session and uses a serial queue', () {
      final apply = bodyAfter('private func apply()');
      expect(apply, contains('sessionQueue.async'));
      expect(apply, contains('self.currentPolicy()'));
      expect(apply, contains('audioSession.categoryOptions == options'));
      expect(apply, contains('already active'));
      expect(src, contains('DispatchQueue(\n        label:'));
      expect(
          src,
          isNot(contains(
              'DispatchQueue.main.async { [weak self] in\n            guard let self = self else { return }\n            let audioSession')));
    });

    test('the applied state is reset when the OS revokes the session', () {
      expect(
          src, contains('AVAudioSession.mediaServicesWereResetNotification'));
      expect(bodyAfter('@objc private func sessionWasRevokedByOS'),
          contains('appliedPolicy = .inactive'));
    });
  });
}
