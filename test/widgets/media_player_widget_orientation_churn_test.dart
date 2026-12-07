// Regression tests for issue #161: `expandToFill: true` remounted the
// platform view on every orientation change.
//
// `MediaPlayerWidget.build()` used to wrap the player in an extra `Container`
// in landscape only. That changed the depth of the subtree holding the
// `PlatformViewLink` / `UiKitView` on every portrait/landscape flip; with no
// GlobalKey on it Flutter unmounted the native view and `_createNativeView()`
// created another one for the same playerId, which unbinds the other live
// host of that player (black video after fullscreen).
//
// Observation: `defaultTargetPlatform` is android under flutter_test, so the
// widget builds the real `PlatformViewLink`, which talks to the mocked
// `flutter/platform_views` channel. One `create` per native view ever made and
// one `dispose` per teardown are the ground truth; the State identity is
// asserted too. The device size is flipped through `tester.view`, so
// `MediaQuery.orientationOf` changes exactly as it does on a real rotation.

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:zmedia_player/zmedia_player.dart';

const _pluginChannel = MethodChannel('zmedia_player');

late List<MethodCall> _platformViewCalls;

void _installChannels() {
  _platformViewCalls = <MethodCall>[];
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(_pluginChannel, (call) async => null);
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(SystemChannels.platform_views, (call) async {
    _platformViewCalls.add(call);
    return null;
  });
}

void _resetChannels() {
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(_pluginChannel, null);
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(SystemChannels.platform_views, null);
}

int get _creates =>
    _platformViewCalls.where((c) => c.method == 'create').length;
int get _disposes =>
    _platformViewCalls.where((c) => c.method == 'dispose').length;

Future<void> _settleNativeView(WidgetTester tester) async {
  for (var i = 0; i < 8; i++) {
    await tester.pump(const Duration(milliseconds: 100));
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUpAll(() {
    _installChannels();
    MediaController.create(playerId: 'warmup-orientation-static-timer')
        .dispose();
    _resetChannels();
  });

  setUp(_installChannels);
  tearDown(_resetChannels);

  for (final withControls in [false, true]) {
    testWidgets(
        'expandToFill keeps its State and platform view across '
        'portrait -> landscape -> portrait (showControls: $withControls)',
        (tester) async {
      tester.view.devicePixelRatio = 1.0;
      tester.view.physicalSize = const Size(400, 800); // portrait
      addTearDown(tester.view.reset);

      final controller =
          MediaController.create(playerId: 'orientation-$withControls');
      await controller.initialize();
      await controller.load(MediaItem(
        id: 'a',
        title: 'A',
        url: 'https://example.com/a.m3u8',
      ));

      await tester.pumpWidget(MaterialApp(
        home: Scaffold(
          body: SizedBox.expand(
              child: MediaPlayerWidget(
            controller: controller,
            expandToFill: true,
            showControls: withControls,
          )),
        ),
      ));
      await tester.pump();
      await tester.idle();
      _platformViewCalls.clear(); // drop leftovers from a previous teardown
      await _settleNativeView(tester);

      expect(_creates, 1, reason: 'initial mount creates one native view');
      final state = tester.state(find.byType(MediaPlayerWidget));

      for (final size in const [
        Size(800, 400), // landscape
        Size(400, 800), // portrait
        Size(800, 400), // landscape again
      ]) {
        tester.view.physicalSize = size;
        await tester.pump();
        await _settleNativeView(tester);

        expect(tester.state(find.byType(MediaPlayerWidget)), same(state),
            reason: 'State must survive the rotation');
        expect(_creates, 1,
            reason: 'rotation must not create another platform view '
                '(_createNativeView must not run again)');
        expect(_disposes, 0,
            reason: 'rotation must not tear the platform view down');
      }

      await tester.pumpWidget(const SizedBox.shrink());
      await tester.pump(const Duration(milliseconds: 600));
      await tester.idle();
      controller.dispose();
      await tester.pump();
      await tester.idle();
    });
  }
}
