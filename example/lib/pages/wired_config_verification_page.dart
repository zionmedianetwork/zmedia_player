import 'dart:async';
import 'dart:io' show Platform;

import 'package:flutter/foundation.dart' show kIsWeb;
import 'package:flutter/material.dart';
import 'package:zmedia_player/zmedia_player.dart';

import '../data/sample_media.dart';
import '../widgets/player_scaffold.dart';

/// Which fixture (or user-supplied stream) the page is currently loaded
/// with. See [WiredConfigVerificationPage]'s "Custom" paragraph for
/// [_StreamSource.custom].
enum _StreamSource { liveHls, vodMp4, custom }

/// On-device verification harness for four previously-inert config
/// parameters that a recent branch wired up. Nothing else in the example
/// app exercises any of these, so without this page every one of them would
/// be unverifiable on a physical device (see the "Two other features in
/// this repo shipped broken" warning in `secure_output_page.dart` — this
/// page exists for the same reason, for a different set of features):
///
/// 1. **Live seek gating** ([HlsConfig.enableDvr] / [DashConfig.enableDvr]).
///    [MediaPlayer.isLive] / [MediaPlayer.dvrEnabled] / [MediaPlayer.isSeekable]
///    are read live, and a "Try Seek" button calls [MediaPlayer.seekTo]
///    directly and displays the outcome (success, or the thrown exception's
///    type + message) so the headline fix — live-without-DVR seeking is
///    rejected, live-with-DVR and VOD are unaffected — is visible on screen,
///    not just in a debug log.
/// 2. **[HlsConfig.liveLatency]** — settable and reloadable; position /
///    duration / bufferedPosition are shown as the best available join-time
///    proxy, and `PlaybackState.liveEdgeOffset` / `.isAtLiveEdge` /
///    `.positionBasis` (issue #88) are rendered directly as their own rows
///    ([_PositionReadout]) so the Android fix for issue #109 — reject a
///    `getCurrentLiveOffset()` value larger than the live window, fall back
///    to the bounded computation — and the still-open manifest defect behind
///    issue #110 are both visible on a real device, not just in `adb
///    logcat` (see the section's own disclaimer for how to read the three
///    cases: a rejected/bounded offset, a healthy live edge, and VOD's
///    `null`/`absolute`, and the Android/iOS divergence in whether the
///    configured offset is *maintained* after the initial join — it is on
///    iOS only; on Android `liveLatency` is a join target and nothing
///    holds it afterwards, issue #110).
/// 3. **[NotificationConfig.customActions] / .priority / .dismissible**
///    (Android only — see those fields' dartdocs for why iOS cannot honour
///    them). The notification is posted automatically the first time
///    playback starts (see [_maybeAutoShowNotification]) — it used to only
///    appear after an explicit "Show Notification" tap, which made device
///    testing confusing (a missing notification looked identical to a
///    broken one). "Show / Update now" / "Dismiss" remain as manual
///    overrides. Two distinct custom actions are configured; tapping one in
///    the system notification is routed back via
///    [NotificationService.actionEventStream] and logged on screen.
/// 4. **[PipConfig.actions]** (Android only — see that field's dartdoc for
///    why AVKit has no equivalent). Tapping a custom PiP action button is
///    routed back via [MediaPlayer.pipActionStream] and logged on screen.
///
/// Uses [SampleMedia.hlsLiveStream] (Unified Streaming's public demo
/// channel) as the live fixture — verified genuinely live (not merely
/// "200 with no ENDLIST", which a dead/404 variant can satisfy trivially)
/// via the 4-step procedure documented on that constant, most recently
/// re-confirmed by hand: master 200, child 200 with real `#EXTINF` segment
/// lines, no `#EXT-X-ENDLIST`, and `#EXT-X-MEDIA-SEQUENCE` advancing on a
/// re-fetch ~15s later.
///
/// The Source control (top of section 1) also has a **Custom** option, so a
/// stream this app cannot itself host — e.g. the specific manifest behind an
/// #109-shaped defect report, whose unix-time anchor disagrees with its own
/// segment timeline — can be pointed at this harness without a rebuild. It
/// takes a raw URL, [MediaItem.isLive], an explicit [MediaItem.streamingFormat]
/// override (`auto`/`hls`/`dash`/`progressive` — see that field's dartdoc:
/// leaving this as `auto` on a CDN-rewritten or extension-less URL can
/// silently resolve to [StreamingFormat.progressive], under which neither
/// `HlsConfig` nor `DashConfig` ever applies, so `enableDvr`/`liveLatency`
/// above would look broken when they are simply not being consulted at all),
/// and one optional HTTP header/value pair for a signed-cookie or
/// token-gated origin. Applying it reloads through the same
/// [_reloadWithCurrentSettings] path the built-in sources use, so it honours
/// whatever `enableDvr`/`liveLatency` are currently set to; unlike the two
/// built-ins, an empty URL is rejected inline rather than attempting a load.
class WiredConfigVerificationPage extends StatefulWidget {
  const WiredConfigVerificationPage({super.key});

  @override
  State<WiredConfigVerificationPage> createState() =>
      _WiredConfigVerificationPageState();
}

class _WiredConfigVerificationPageState
    extends State<WiredConfigVerificationPage> {
  late final MediaController _controller;
  NotificationService? _notificationService;

  StreamSubscription<PipStatus>? _pipStatusSub;
  StreamSubscription<PipActionEvent>? _pipActionSub;
  StreamSubscription<NotificationActionEvent>? _notifActionSub;

  bool _isLoading = false;
  String? _error;

  // --- Section 1/2: live seek gating + liveLatency -------------------------
  _StreamSource _source = _StreamSource.liveHls;
  bool _dvrEnabled = false;
  Duration? _liveLatency; // null = off
  String? _seekOutcome;
  bool _reloading = false;

  // --- Custom stream source (any stream, without a rebuild) -----------------
  final _customUrlController = TextEditingController();
  final _customHeaderNameController = TextEditingController();
  final _customHeaderValueController = TextEditingController();
  bool _customIsLive = true;
  // null = "auto" -- let MediaItem.resolvedStreamingFormat infer from the URL.
  StreamingFormat? _customStreamingFormat;
  String? _customUrlError;

  // --- Section 3: notifications (Android only) ------------------------------
  bool _notifShowing = false;
  // null == "unset", NotificationConfig.priority's own default (falls back
  // to IMPORTANCE_LOW/PRIORITY_LOW natively -- see that field's dartdoc).
  // Starting here, rather than at NotificationPriority.max, demonstrates the
  // field without immediately posting a maximum-priority heads-up
  // notification for a demo page whose "Show / Update" button is expected
  // to be tapped repeatedly.
  NotificationPriority? _notifPriority;
  bool _notifDismissible = true;
  final List<String> _notifActionEvents = [];

  // --- Section 4: PiP custom actions (Android only) -------------------------
  bool _pipAvailable = false;
  PipStatus _pipStatus = const PipStatus(
    state: PipState.unavailable,
    isSupported: false,
    isActive: false,
  );
  final List<String> _pipActionEvents = [];

  bool get _isAndroid => !kIsWeb && Platform.isAndroid;

  static const _pipConfig = PipConfig(
    enabled: true,
    aspectRatio: 16 / 9,
    actions: [
      PipAction(id: 'pip_demo_like', title: 'Like'),
      PipAction(id: 'pip_demo_skip30', title: '+30s'),
    ],
    showPlaybackControls: true,
  );

  MediaItem get _liveItem => SampleMedia.hlsLiveStream;
  // Full ~10-minute progressive MP4 — its URL path ends in neither `.m3u8`
  // nor `.mpd` and it declares no `MediaItem.streamingFormat`, so it resolves
  // to StreamingFormat.progressive and neither HlsConfig nor DashConfig ever
  // applies to it. This is the regression check: toggling `enableDvr` must
  // have zero effect here.
  MediaItem get _vodItem => SampleMedia.forBiggerFun;

  /// Built from the Custom source fields, or `null` when the URL field is
  /// blank -- the caller (`_reloadWithCurrentSettings`) treats `null` as "do
  /// not attempt a load".
  MediaItem? get _customItem {
    final url = _customUrlController.text.trim();
    if (url.isEmpty) return null;
    final headerName = _customHeaderNameController.text.trim();
    final headerValue = _customHeaderValueController.text.trim();
    return MediaItem(
      id: 'custom_verification_stream',
      title: 'Custom stream',
      url: url,
      isLive: _customIsLive,
      streamingFormat: _customStreamingFormat,
      httpHeaders: headerName.isEmpty ? null : {headerName: headerValue},
    );
  }

  MediaItem? get _currentSourceItem {
    switch (_source) {
      case _StreamSource.liveHls:
        return _liveItem;
      case _StreamSource.vodMp4:
        return _vodItem;
      case _StreamSource.custom:
        return _customItem;
    }
  }

  @override
  void initState() {
    super.initState();
    _controller = MediaController.create(
      playerId: 'wired_config_verification_demo',
      config: MediaConfig(
        respectSafeArea: true,
        pipConfig: _pipConfig,
        hlsConfig: HlsConfig(enableDvr: _dvrEnabled, liveLatency: _liveLatency),
      ),
    );
    _controller.addListener(_onControllerChanged);
    _initAndLoad();
  }

  void _onControllerChanged() {
    if (!mounted) return;
    setState(() {});
    _maybeAutoShowNotification();
  }

  /// Posts the notification the first time playback actually starts,
  /// instead of requiring the user to find and tap "Show Notification"
  /// first. On a device, a notification that never appears looks
  /// identical to a broken one, and this page exists specifically to make
  /// wired behaviour visible without a hidden manual step -- see the class
  /// dartdoc. "Show Notification" / "Dismiss Notification" remain below as
  /// manual overrides (e.g. to re-show after a manual dismiss, or to force
  /// an update while paused).
  bool _autoShowInFlight = false;
  void _maybeAutoShowNotification() {
    if (_notifShowing || _autoShowInFlight) return;
    if (_notificationService == null) return;
    if (_controller.state.state != PlayerState.playing) return;
    _autoShowInFlight = true;
    _showNotification().whenComplete(() => _autoShowInFlight = false);
  }

  Future<void> _initAndLoad() async {
    setState(() {
      _isLoading = true;
      _error = null;
    });
    try {
      await _controller.initialize();

      _pipStatusSub = _controller.player.pipStatusStream.listen((status) {
        if (mounted) setState(() => _pipStatus = status);
      });
      _pipActionSub = _controller.player.pipActionStream.listen((event) {
        if (mounted) {
          setState(() {
            _pipActionEvents.insert(0, event.actionId);
            if (_pipActionEvents.length > 10) _pipActionEvents.removeLast();
          });
        }
      });

      // The default source is _StreamSource.liveHls, never .custom, so this
      // is never null on the initial load.
      await _controller.load(_currentSourceItem!);

      _pipAvailable = await _controller.checkPipAvailability();

      await _setUpNotificationService();
      // Covers the case where autoPlay already reached PlayerState.playing
      // before _notificationService existed to catch the transition via
      // _onControllerChanged -- without this, a fast/cached load could
      // start playing and settle before there was ever a listener able to
      // notice.
      _maybeAutoShowNotification();
    } catch (e) {
      if (mounted) setState(() => _error = e.toString());
    } finally {
      if (mounted) setState(() => _isLoading = false);
    }
  }

  // ---------------------------------------------------------------------
  // Section 1/2: live seek gating + liveLatency
  // ---------------------------------------------------------------------

  /// Rebuilds [MediaConfig.hlsConfig]/[MediaConfig.dashConfig] from
  /// [_dvrEnabled]/[_liveLatency] and reloads the current source.
  /// `enableDvr`/`liveLatency` are only read by `MediaPlayer.load()` (see
  /// `_applyStreamingConfigForLoad`), so changing either without a reload
  /// would have no observable effect — this is the exact mechanism the task
  /// calls out as easy to get wrong. Both configs carry the same values
  /// (not just `hlsConfig`) because the Custom source's
  /// [MediaItem.streamingFormat] can resolve to either — see
  /// [MediaItem.resolvedStreamingFormat] and the class dartdoc: whichever one
  /// applies now gets the current settings, without the tester having to
  /// know in advance which format the pasted-in URL will resolve to.
  ///
  /// For the Custom source, [_currentSourceItem] is `null` when the URL
  /// field is blank -- in that case this surfaces [_customUrlError] inline
  /// and returns without calling [MediaController.load] at all.
  Future<void> _reloadWithCurrentSettings() async {
    final item = _currentSourceItem;
    if (item == null) {
      setState(() => _customUrlError = 'Enter a stream URL before loading.');
      return;
    }
    setState(() {
      _reloading = true;
      _seekOutcome = null;
      _customUrlError = null;
    });
    try {
      await _controller.updateConfig(
        _controller.config.copyWith(
          hlsConfig: HlsConfig(
            enableDvr: _dvrEnabled,
            liveLatency: _liveLatency,
          ),
          dashConfig: DashConfig(
            enableDvr: _dvrEnabled,
            liveLatency: _liveLatency,
          ),
        ),
      );
      await _controller.load(item);
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Reload failed: $e')),
        );
      }
    } finally {
      if (mounted) setState(() => _reloading = false);
    }
  }

  Future<void> _trySeek() async {
    final player = _controller.player;
    final target = _controller.position + const Duration(seconds: 30);
    setState(() => _seekOutcome = 'Seeking to $target ...');
    try {
      await player.seekTo(target);
      if (mounted) {
        setState(() => _seekOutcome = 'SUCCESS: seekTo($target) completed');
      }
    } catch (e) {
      if (mounted) {
        setState(() => _seekOutcome = 'REJECTED: ${e.runtimeType} -- $e');
      }
    }
  }

  // ---------------------------------------------------------------------
  // Section 3: notifications
  // ---------------------------------------------------------------------

  NotificationConfig _buildNotificationConfig() {
    return NotificationConfig(
      enabled: true,
      channelId: 'zmedia_wired_config_demo',
      channelName: 'Wired Config Demo',
      channelDescription: 'C-verification: customActions/priority/dismissible',
      showPlayPause: true,
      showNext: false,
      showPrevious: false,
      customActions: const [
        NotificationAction(id: 'wired_demo_like', title: 'Like'),
        NotificationAction(id: 'wired_demo_bookmark', title: 'Bookmark'),
      ],
      priority: _notifPriority,
      dismissible: _notifDismissible,
    );
  }

  /// Builds the service once. The config it is constructed with reaches native
  /// at [NotificationService.initialize] time; every later change goes through
  /// [_applyNotificationConfig].
  Future<void> _setUpNotificationService() async {
    await _notifActionSub?.cancel();
    _notificationService?.dispose();

    final service = NotificationService(_buildNotificationConfig());
    await service.initialize(_controller.playerId,
        mediaPlayer: _controller.player);
    _notifActionSub = service.actionEventStream.listen((event) {
      if (mounted) {
        setState(() {
          final label = event.position != null
              ? '${event.action} (${event.position})'
              : event.action;
          _notifActionEvents.insert(0, label);
          if (_notifActionEvents.length > 10) _notifActionEvents.removeLast();
        });
      }
    });

    _notificationService = service;
    _notifShowing = false;
    if (mounted) setState(() {});
  }

  /// [NotificationConfig] is immutable and is only handed to native by
  /// [NotificationService.initialize] -- `show()` renders from whatever config
  /// native already holds -- so a runtime change has to go through
  /// [NotificationService.updateConfig], which re-sends it and re-renders a
  /// notification that is already showing.
  ///
  /// Caveat specific to `priority`: it also drives the Android
  /// `NotificationChannel` importance, and the OS ignores importance changes to
  /// an already-created channel. Re-sending the config re-applies
  /// `NotificationCompat.setPriority`, but the channel importance the user sees
  /// only changes for a channel Android has not created yet (new `channelId`,
  /// fresh install, or notification settings reset). `dismissible` and
  /// `customActions` are read on every post and do change immediately.
  Future<void> _applyNotificationConfig() async {
    final service = _notificationService;
    if (service == null) return;
    await service.updateConfig(
      _buildNotificationConfig(),
      playerId: _controller.playerId,
    );
    if (mounted) setState(() {});
  }

  Future<void> _showNotification() async {
    final item = _controller.currentItem;
    final service = _notificationService;
    if (item == null || service == null) return;
    try {
      await service.show(
        mediaItem: item,
        state: _controller.state,
        playerId: _controller.playerId,
      );
      if (mounted) setState(() => _notifShowing = true);
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Show notification failed: $e')),
        );
      }
    }
  }

  Future<void> _dismissNotification() async {
    final service = _notificationService;
    if (service == null) return;
    try {
      await service.dismiss(_controller.playerId);
      if (mounted) setState(() => _notifShowing = false);
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Dismiss failed: $e')),
        );
      }
    }
  }

  // ---------------------------------------------------------------------
  // Section 4: PiP
  // ---------------------------------------------------------------------

  Future<void> _enterPip() async {
    try {
      await _controller.enterPictureInPicture();
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Failed to enter PiP: $e')),
        );
      }
    }
  }

  Future<void> _exitPip() async {
    try {
      await _controller.exitPictureInPicture();
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Failed to exit PiP: $e')),
        );
      }
    }
  }

  @override
  void dispose() {
    _controller.removeListener(_onControllerChanged);
    _pipStatusSub?.cancel();
    _pipActionSub?.cancel();
    _notifActionSub?.cancel();
    _notificationService?.dispose();
    _customUrlController.dispose();
    _customHeaderNameController.dispose();
    _customHeaderValueController.dispose();
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return PlayerScaffold(
      title: 'Wired Config Verification',
      controller: _controller,
      body: _isLoading
          ? const Center(child: CircularProgressIndicator())
          : _error != null
              ? _buildError()
              : _buildBody(),
    );
  }

  Widget _buildError() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('Error: $_error', style: const TextStyle(color: Colors.redAccent)),
        FilledButton(onPressed: _initAndLoad, child: const Text('Retry')),
      ],
    );
  }

  Widget _buildBody() {
    final player = _controller.player;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const SectionHeader('1. Live Seek Gating (headline fix)'),
        _buildSourceAndDvrControls(),
        const SizedBox(height: 12),
        _SeekabilityCard(
          isLive: player.isLive,
          dvrEnabled: player.dvrEnabled,
          isSeekable: player.isSeekable,
          currentItemTitle: _controller.currentItem?.title ?? '(none)',
        ),
        const SizedBox(height: 12),
        FilledButton.icon(
          key: const Key('try_seek_button'),
          icon: const Icon(Icons.fast_forward),
          label: const Text('Try Seek (+30s)'),
          onPressed: _reloading ? null : _trySeek,
        ),
        if (_seekOutcome != null) ...[
          const SizedBox(height: 8),
          _OutcomeBanner(text: _seekOutcome!),
        ],
        const SizedBox(height: 12),
        const _LiveSeekInstructions(),
        const SizedBox(height: 24),
        const SectionHeader('2. Live Latency (HlsConfig.liveLatency)'),
        _buildLiveLatencyControls(),
        const SizedBox(height: 12),
        _PositionReadout(state: _controller.state),
        const SizedBox(height: 8),
        const _LiveLatencyDisclaimer(),
        const SizedBox(height: 24),
        const SectionHeader(
            '3. Notifications — customActions/priority/dismissible'),
        if (!_isAndroid)
          const _AndroidOnlyNote(
              feature: 'NotificationConfig.customActions/priority/dismissible'),
        const SizedBox(height: 8),
        _buildNotificationControls(),
        const SizedBox(height: 12),
        if (_notifActionEvents.isNotEmpty)
          _EventLog(
              title: 'Received notification actions',
              events: _notifActionEvents),
        const SizedBox(height: 24),
        const SectionHeader('4. Picture-in-Picture — PipConfig.actions'),
        if (!_isAndroid) const _AndroidOnlyNote(feature: 'PipConfig.actions'),
        const SizedBox(height: 8),
        _buildPipControls(),
        const SizedBox(height: 12),
        if (_pipActionEvents.isNotEmpty)
          _EventLog(title: 'Received PiP actions', events: _pipActionEvents),
      ],
    );
  }

  Widget _buildSourceAndDvrControls() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('Source', style: Theme.of(context).textTheme.labelLarge),
        const SizedBox(height: 4),
        SegmentedButton<_StreamSource>(
          showSelectedIcon: false,
          segments: const [
            ButtonSegment(
                value: _StreamSource.liveHls, label: Text('Live HLS')),
            ButtonSegment(value: _StreamSource.vodMp4, label: Text('VOD MP4')),
            ButtonSegment(value: _StreamSource.custom, label: Text('Custom')),
          ],
          selected: {_source},
          onSelectionChanged: _reloading
              ? null
              : (selected) {
                  final next = selected.first;
                  setState(() {
                    _source = next;
                    _customUrlError = null;
                  });
                  // Selecting the built-in sources reloads immediately, same
                  // as before. Selecting Custom only reveals its fields --
                  // there is nothing to load until a URL is entered and
                  // "Load custom stream" is tapped explicitly (see
                  // _reloadWithCurrentSettings's null-item guard).
                  if (next != _StreamSource.custom) {
                    _reloadWithCurrentSettings();
                  }
                },
        ),
        if (_source == _StreamSource.custom) ...[
          const SizedBox(height: 12),
          _buildCustomSourceControls(),
        ],
        const SizedBox(height: 12),
        SwitchListTile(
          key: const Key('dvr_toggle'),
          contentPadding: EdgeInsets.zero,
          title: const Text('HlsConfig.enableDvr'),
          subtitle: const Text(
            'Rebuilds MediaConfig and reloads on every change (enableDvr is '
            'only read during load()).',
          ),
          value: _dvrEnabled,
          onChanged: _reloading
              ? null
              : (v) {
                  setState(() => _dvrEnabled = v);
                  _reloadWithCurrentSettings();
                },
        ),
        if (_reloading) ...[
          const SizedBox(height: 4),
          const LinearProgressIndicator(),
        ],
      ],
    );
  }

  /// Fields for the Custom source (see the class dartdoc). Only mounted
  /// while [_source] is [_StreamSource.custom], so it costs nothing on the
  /// two built-in sources.
  Widget _buildCustomSourceControls() {
    final resolvedFormat = _customItem?.resolvedStreamingFormat;
    // Card (not a plain colored Container) deliberately: it supplies its own
    // Material ancestor, which SwitchListTile below needs to paint its ink
    // response -- a colored Container with no intervening Material trips
    // Flutter's "ListTile background color or ink splashes may be
    // invisible" debug assertion.
    return Card(
      key: const Key('custom_source_controls'),
      margin: EdgeInsets.zero,
      color: Theme.of(context)
          .colorScheme
          .secondaryContainer
          .withValues(alpha: 0.25),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Stream URL', style: Theme.of(context).textTheme.labelLarge),
            const SizedBox(height: 4),
            TextField(
              key: const Key('custom_url_field'),
              controller: _customUrlController,
              enabled: !_reloading,
              decoration: InputDecoration(
                isDense: true,
                border: const OutlineInputBorder(),
                hintText: 'https://example.com/manifest.m3u8',
                errorText: _customUrlError,
              ),
              onTapOutside: (_) =>
                  FocusManager.instance.primaryFocus?.unfocus(),
              // Refreshes the "Resolved" row below as the URL is typed.
              onChanged: (_) => setState(() {}),
            ),
            const SizedBox(height: 8),
            SwitchListTile(
              key: const Key('custom_is_live_toggle'),
              contentPadding: EdgeInsets.zero,
              title: const Text('MediaItem.isLive'),
              value: _customIsLive,
              onChanged:
                  _reloading ? null : (v) => setState(() => _customIsLive = v),
            ),
            const SizedBox(height: 4),
            Text('MediaItem.streamingFormat',
                style: Theme.of(context).textTheme.labelLarge),
            const SizedBox(height: 4),
            SegmentedButton<StreamingFormat?>(
              key: const Key('custom_format_selector'),
              showSelectedIcon: false,
              segments: const [
                ButtonSegment(value: null, label: Text('auto')),
                ButtonSegment(value: StreamingFormat.hls, label: Text('hls')),
                ButtonSegment(value: StreamingFormat.dash, label: Text('dash')),
                ButtonSegment(
                    value: StreamingFormat.progressive,
                    label: Text('progressive')),
              ],
              selected: {_customStreamingFormat},
              onSelectionChanged: _reloading
                  ? null
                  : (selected) =>
                      setState(() => _customStreamingFormat = selected.first),
            ),
            const SizedBox(height: 4),
            KeyedSubtree(
              key: const Key('custom_resolved_format_row'),
              child: InfoRow(
                label: 'Resolved',
                value: resolvedFormat?.name ?? '(enter a URL above)',
              ),
            ),
            const SizedBox(height: 8),
            Text('Optional HTTP header (blank = none)',
                style: Theme.of(context).textTheme.labelLarge),
            const SizedBox(height: 4),
            Row(
              children: [
                Expanded(
                  child: TextField(
                    key: const Key('custom_header_name_field'),
                    controller: _customHeaderNameController,
                    enabled: !_reloading,
                    decoration: const InputDecoration(
                      isDense: true,
                      border: OutlineInputBorder(),
                      hintText: 'Header name',
                    ),
                    onTapOutside: (_) =>
                        FocusManager.instance.primaryFocus?.unfocus(),
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: TextField(
                    key: const Key('custom_header_value_field'),
                    controller: _customHeaderValueController,
                    enabled: !_reloading,
                    decoration: const InputDecoration(
                      isDense: true,
                      border: OutlineInputBorder(),
                      hintText: 'Value',
                    ),
                    onTapOutside: (_) =>
                        FocusManager.instance.primaryFocus?.unfocus(),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 12),
            FilledButton.icon(
              key: const Key('load_custom_stream_button'),
              icon: const Icon(Icons.cloud_download),
              label: const Text('Load custom stream'),
              onPressed: _reloading ? null : _reloadWithCurrentSettings,
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildLiveLatencyControls() {
    return SegmentedButton<Duration?>(
      showSelectedIcon: false,
      segments: const [
        ButtonSegment(value: null, label: Text('off')),
        ButtonSegment(value: Duration(seconds: 3), label: Text('3s')),
        ButtonSegment(value: Duration(seconds: 8), label: Text('8s')),
      ],
      selected: {_liveLatency},
      onSelectionChanged: _reloading
          ? null
          : (selected) {
              setState(() => _liveLatency = selected.first);
              _reloadWithCurrentSettings();
            },
    );
  }

  Widget _buildNotificationControls() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        InfoRow(
          label: 'Posted',
          value: _notifShowing
              ? 'Yes (auto-posted once playback starts)'
              : 'No -- will post automatically once playback starts',
        ),
        const SizedBox(height: 8),
        Text('Priority', style: Theme.of(context).textTheme.labelLarge),
        const SizedBox(height: 4),
        SegmentedButton<NotificationPriority?>(
          showSelectedIcon: false,
          segments: const [
            ButtonSegment(value: null, label: Text('unset (low)')),
            ButtonSegment(
                value: NotificationPriority.defaultPriority,
                label: Text('default')),
            ButtonSegment(
                value: NotificationPriority.high, label: Text('high')),
            ButtonSegment(value: NotificationPriority.max, label: Text('max')),
          ],
          selected: {_notifPriority},
          onSelectionChanged: (selected) {
            setState(() => _notifPriority = selected.first);
            _applyNotificationConfig();
          },
        ),
        const SizedBox(height: 8),
        SwitchListTile(
          key: const Key('dismissible_toggle'),
          contentPadding: EdgeInsets.zero,
          title: const Text('NotificationConfig.dismissible'),
          value: _notifDismissible,
          onChanged: (v) {
            setState(() => _notifDismissible = v);
            _applyNotificationConfig();
          },
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          children: [
            FilledButton.icon(
              icon: const Icon(Icons.notifications_active),
              label: const Text('Show / Update now'),
              onPressed: _showNotification,
            ),
            OutlinedButton.icon(
              icon: const Icon(Icons.notifications_off),
              label: const Text('Dismiss'),
              onPressed: _notifShowing ? _dismissNotification : null,
            ),
          ],
        ),
      ],
    );
  }

  Widget _buildPipControls() {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        InfoRow(label: 'Available', value: _pipAvailable ? 'Yes' : 'No'),
        InfoRow(label: 'Active', value: _pipStatus.isActive ? 'Yes' : 'No'),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          children: [
            FilledButton.icon(
              icon: const Icon(Icons.picture_in_picture),
              label: const Text('Enter PiP'),
              onPressed:
                  (_pipAvailable && !_pipStatus.isActive) ? _enterPip : null,
            ),
            OutlinedButton.icon(
              icon: const Icon(Icons.fullscreen),
              label: const Text('Exit PiP'),
              onPressed: _pipStatus.isActive ? _exitPip : null,
            ),
          ],
        ),
      ],
    );
  }
}

class _SeekabilityCard extends StatelessWidget {
  final bool isLive;
  final bool dvrEnabled;
  final bool isSeekable;
  final String currentItemTitle;

  const _SeekabilityCard({
    required this.isLive,
    required this.dvrEnabled,
    required this.isSeekable,
    required this.currentItemTitle,
  });

  @override
  Widget build(BuildContext context) {
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            InfoRow(label: 'Item', value: currentItemTitle),
            KeyedSubtree(
              key: const Key('isLive_row'),
              child: InfoRow(label: 'isLive', value: isLive.toString()),
            ),
            KeyedSubtree(
              key: const Key('dvrEnabled_row'),
              child: InfoRow(label: 'dvrEnabled', value: dvrEnabled.toString()),
            ),
            KeyedSubtree(
              key: const Key('isSeekable_row'),
              child: InfoRow(label: 'isSeekable', value: isSeekable.toString()),
            ),
          ],
        ),
      ),
    );
  }
}

class _OutcomeBanner extends StatelessWidget {
  final String text;
  const _OutcomeBanner({required this.text});

  @override
  Widget build(BuildContext context) {
    final isRejected = text.startsWith('REJECTED');
    final isSuccess = text.startsWith('SUCCESS');
    final color = isRejected
        ? Colors.orange.shade900
        : isSuccess
            ? Colors.green.shade900
            : Theme.of(context).colorScheme.secondaryContainer;
    return Container(
      key: const Key('seek_outcome_banner'),
      width: double.infinity,
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.3),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(text, style: Theme.of(context).textTheme.bodySmall),
    );
  }
}

class _LiveSeekInstructions extends StatelessWidget {
  const _LiveSeekInstructions();

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: Theme.of(context)
            .colorScheme
            .secondaryContainer
            .withValues(alpha: 0.4),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        'Also check the lock screen / notification shade (use section 3 '
        'below to show it): with DVR OFF on the live source there must be '
        'NO scrubber and no seek control there; with DVR ON, the scrubber '
        'must be present. Switching to VOD MP4 must always allow seeking '
        'regardless of the DVR toggle -- that is the key regression risk '
        'this page checks.',
        style: Theme.of(context).textTheme.bodySmall,
      ),
    );
  }
}

class _PositionReadout extends StatelessWidget {
  final PlaybackState state;
  const _PositionReadout({required this.state});

  /// Whether [PlaybackState.liveEdgeOffset] is within the currently known
  /// live/DVR window (`duration`), i.e. the exact invariant issue #109's fix
  /// restores. `null` when the question is not yet answerable: no offset
  /// reported, or duration not yet known.
  bool? get _offsetWithinWindow {
    final offset = state.liveEdgeOffset;
    if (offset == null) return null;
    if (state.duration <= Duration.zero) return null;
    return offset <= state.duration;
  }

  @override
  Widget build(BuildContext context) {
    final withinWindow = _offsetWithinWindow;
    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            InfoRow(label: 'position', value: state.position.toString()),
            InfoRow(label: 'duration', value: state.duration.toString()),
            InfoRow(
                label: 'bufferedPosition',
                value: state.bufferedPosition.toString()),
            const Divider(height: 16),
            KeyedSubtree(
              key: const Key('liveEdgeOffset_row'),
              child: InfoRow(
                label: 'liveEdgeOffset',
                value: state.liveEdgeOffset == null
                    ? 'null (VOD, or live edge not yet known)'
                    : state.liveEdgeOffset.toString(),
              ),
            ),
            KeyedSubtree(
              key: const Key('publishedLiveEdgeOffset_row'),
              child: InfoRow(
                // Issue #120. Android: Player.getCurrentLiveOffset() behind
                // the #109 guard. iOS: configured/recommended offset plus
                // the seekable-end gap, model-derived and awaiting on-device
                // validation. Compare it against liveEdgeOffset above on the
                // demo stream at liveLatency 18 s and 45 s.
                label: 'publishedLiveEdgeOffset',
                value: state.publishedLiveEdgeOffset == null
                    ? 'null (VOD, or not derivable on this platform/stream)'
                    : state.publishedLiveEdgeOffset.toString(),
              ),
            ),
            KeyedSubtree(
              key: const Key('offsetWithinWindow_row'),
              child: InfoRow(
                label: 'offset <= duration',
                value: withinWindow == null
                    ? 'n/a (no offset/duration yet)'
                    : withinWindow
                        ? 'true (issue #109 invariant holds)'
                        : 'FALSE -- issue #109 defect signature',
              ),
            ),
            KeyedSubtree(
              key: const Key('isAtLiveEdge_row'),
              child: InfoRow(
                  label: 'isAtLiveEdge', value: state.isAtLiveEdge.toString()),
            ),
            KeyedSubtree(
              key: const Key('positionBasis_row'),
              child: InfoRow(
                  label: 'positionBasis', value: state.positionBasis.name),
            ),
            const SizedBox(height: 8),
            _LiveEdgeCaseBanner(state: state, withinWindow: withinWindow),
          ],
        ),
      ),
    );
  }
}

/// Summarizes which of the three verification cases the current
/// [PlaybackState] represents, so a tester can tell them apart at a glance
/// (color + one line) instead of cross-referencing four separate rows:
///
/// 1. **Defective manifest (issue #109)** -- would show as `offset <=
///    duration` reading `FALSE` above; after the fix this must never be
///    reached (native now substitutes the bounded fallback before this page
///    ever sees the value), so this banner renders it as an anomaly if it
///    ever does appear.
/// 2. **Healthy live stream** -- `liveEdgeOffset` non-null, bounded, and
///    within [PlaybackState.defaultLiveEdgeTolerance] of the edge. On iOS
///    this case is essentially the only one you will ever see while
///    playing live: `liveEdgeOffset` sits under a second by construction
///    there, so this banner reads green almost continuously regardless of
///    stream health (issue #120) -- see [_LiveLatencyDisclaimer].
/// 3. **VOD** -- `liveEdgeOffset: null`, `positionBasis: absolute`.
class _LiveEdgeCaseBanner extends StatelessWidget {
  final PlaybackState state;
  final bool? withinWindow;
  const _LiveEdgeCaseBanner({required this.state, required this.withinWindow});

  @override
  Widget build(BuildContext context) {
    final (String text, Color color) = _classify();
    return Container(
      key: const Key('live_edge_case_banner'),
      width: double.infinity,
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.25),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(text, style: Theme.of(context).textTheme.bodySmall),
    );
  }

  (String, Color) _classify() {
    final offset = state.liveEdgeOffset;

    if (offset == null) {
      if (state.positionBasis == PositionBasis.liveWindow) {
        return (
          'Live window basis but no liveEdgeOffset yet -- normal for a few '
              'position updates right after a live load.',
          Colors.blueGrey,
        );
      }
      return (
        'VOD case: liveEdgeOffset is null and positionBasis is absolute. '
            'Expected for the VOD MP4 source (and briefly for a live source '
            'before the first onPositionChanged event).',
        Colors.blueGrey,
      );
    }

    if (withinWindow == false) {
      return (
        'ANOMALY: liveEdgeOffset exceeds duration -- this is the issue #109 '
            'defect signature. After the fix you should never see this row; '
            'the bounded fallback should show above instead. Report it if '
            'you do.',
        Colors.red,
      );
    }

    if (state.isAtLiveEdge) {
      return (
        'Live stream, at the live edge (within the '
            '${PlaybackState.defaultLiveEdgeTolerance.inSeconds}s tolerance). '
            'On iOS this reads true almost continuously by construction, not '
            'as evidence of a 15-30s Android-style ride behind the edge -- '
            'see the disclaimer below (issue #120).',
        Colors.green,
      );
    }

    return (
      'Live, bounded within the window but beyond the '
          '${PlaybackState.defaultLiveEdgeTolerance.inSeconds}s edge '
          'tolerance -- expected right after a DVR scrub-back or a rebuffer. '
          'Watch that it stays bounded rather than growing without bound '
          '(see the disclaimer below for the issue #110 tell).',
      Colors.orange,
    );
  }
}

class _LiveLatencyDisclaimer extends StatelessWidget {
  const _LiveLatencyDisclaimer();

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: Colors.orange.shade900.withValues(alpha: 0.25),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        'position/duration/bufferedPosition above are the join-time proxies '
        'for liveLatency itself; for the ongoing distance from the live '
        'edge, read the liveEdgeOffset / offset <= duration / isAtLiveEdge / '
        'positionBasis rows above instead (PlaybackState.liveEdgeOffset -- '
        'issue #88) plus the colored banner underneath them, which names '
        'which of three cases you are looking at:\n'
        '- liveEdgeOffset non-null and NOT bounded by duration (banner red, '
        '"offset <= duration" reads FALSE): the issue #109 defect signature '
        '-- must not appear after the Android fix now on main; a bounded '
        'fallback value should show instead.\n'
        '- liveEdgeOffset non-null, bounded, isAtLiveEdge true (banner '
        'green): a healthy live stream riding the edge on Android; on iOS '
        'this is also the near-permanent steady state during live playback '
        '(see the platform-divergence paragraph below), not a special sign '
        'of health there.\n'
        '- liveEdgeOffset null, positionBasis absolute (banner grey): VOD, '
        'or a live source before the first position event arrives.\n\n'
        'IMPORTANT -- liveEdgeOffset measures a different quantity on each '
        'platform and the two are not comparable (issue #120), verified on '
        'this same stream: Android reads a stable ~18s (distance from the '
        'published live edge); iOS reads consistently under 1s. That is not '
        'a bug on either side -- iOS computes seekableTimeRanges.last minus '
        'currentTime(), and AVPlayer keeps the playhead pinned to that end '
        'during live playback, so the subtraction is near-zero by '
        'construction. Consequence: isAtLiveEdge (and this banner reading '
        'green) is true almost continuously on iOS, so do not read a green '
        'banner there as "riding 15-30s behind the edge" the way it would on '
        'Android.\n\n'
        'publishedLiveEdgeOffset (issue #120) is the cross-platform '
        'companion: distance from the PUBLISHED live edge. Android: '
        'Player.getCurrentLiveOffset() after the #109 guard (null if '
        'rejected). iOS: configuredTimeOffsetFromLive (else '
        'recommendedTimeOffsetFromLive) + seekable-range end minus '
        'currentTime() -- model-derived, NOT yet validated on a device. To '
        'validate on the demo stream, load it with liveLatency 18 s and '
        'again with 45 s: a healthy reading sits near the configured '
        'liveLatency on both platforms, and the iOS debug console prints a '
        '"publishedLiveEdgeOffset diag" line every 5 s with the raw inputs. '
        'null is a valid answer; it is never a substituted value.\n\n'
        'liveLatency is a JOIN TARGET on both platforms, and is actively '
        'maintained after the join on iOS only:\n'
        '- Android (LiveConfiguration.targetOffsetMs) sets where playback '
        'joins and where a seek to the live edge lands, and then leaves the '
        'playhead alone. It is NOT maintained: ExoPlayer\'s '
        'DefaultLivePlaybackSpeedControl would drift speed toward the '
        'target, but it is switched off for every ordinary HLS/DASH stream '
        '(this package supplies no min/maxPlaybackSpeed, so Media3 forces '
        'unit speed) -- see issue #110. Separately, a manifest whose '
        'unix-time anchor disagrees with its own segment timeline defeats '
        'even the join target on Android/DASH. Tell for that case: adb '
        'logcat for a one-time MediaPlayerInstance warning naming the '
        'observed offset/window and that liveLatency will not take effect '
        'on this stream.\n'
        '- iOS 14+ (configuredTimeOffsetFromLive) DOES maintain the target: '
        'this package sets automaticallyPreservesTimeOffsetFromLive = '
        'true, so AVPlayer skips forward after a rebuffer to restore the '
        'cushion to what it was when buffering began. This cushion is NOT '
        'observable through liveEdgeOffset on iOS -- that field stays '
        'pinned near zero regardless of whether the cushion is held or '
        'eroded, because the gap it maintains lives between the seekable '
        'range\'s end and the published live edge, outside what '
        'liveEdgeOffset can see. The only signal this page (or this '
        'package\'s API) exposes for it is a visible forward jump in '
        'position/duration right after a rebuffer, watched by eye -- there '
        'is no way to opt out of the skip.\n'
        'Judge liveLatency\'s actual join-time effect by ear/eye against the '
        'real stream after reloading with each option -- this page does not '
        'assert it from a Dart-exposed field.',
        style: Theme.of(context).textTheme.bodySmall,
      ),
    );
  }
}

class _AndroidOnlyNote extends StatelessWidget {
  final String feature;
  const _AndroidOnlyNote({required this.feature});

  @override
  Widget build(BuildContext context) {
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: Colors.orange.shade900.withValues(alpha: 0.3),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(
        '$feature is Android-only by design (see its dartdoc for why iOS '
        'has no faithful equivalent). Controls below are still usable on '
        'iOS, but they will not be observably different from the '
        'framework default there -- that is expected, not broken.',
        style: Theme.of(context).textTheme.bodySmall,
      ),
    );
  }
}

class _EventLog extends StatelessWidget {
  final String title;
  final List<String> events;
  const _EventLog({required this.title, required this.events});

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(title, style: Theme.of(context).textTheme.labelLarge),
        const SizedBox(height: 4),
        ...events.map((event) => Padding(
              padding: const EdgeInsets.symmetric(vertical: 2),
              child: Row(
                children: [
                  const Icon(Icons.arrow_forward_ios, size: 12),
                  const SizedBox(width: 4),
                  Expanded(child: Text(event)),
                ],
              ),
            )),
      ],
    );
  }
}
