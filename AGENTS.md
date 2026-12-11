# AGENTS.md — ZMedia Player

Machine-oriented guide for AI agents and tools working **with** the `zmedia_player`
package (consuming its API) or **on** it (changing its source). Humans welcome too.
For the architecture narrative and contributor workflow, see [`CLAUDE.md`](CLAUDE.md).

---

## What this package is (in 5 lines)

- A Flutter **media player package** for video + audio on **Android (AndroidX Media3/ExoPlayer)** and **iOS (AVPlayer)**.
- Public API is a **single barrel**: everything in [`lib/zmedia_player.dart`](lib/zmedia_player.dart) is public; anything else is internal.
- Two entry points: **`MediaController`** (reactive `ChangeNotifier` facade — use this for UI) and **`MediaPlayer`** (lower-level, stream-first, singleton per `playerId`).
- Dart talks to native over a single `MethodChannel` named `zmedia_player`, routed per `playerId`.
- Advanced features: HLS/DASH adaptive streaming, DRM (Widevine/FairPlay/EZDRM), subtitles, PiP, casting (Chromecast/AirPlay), lock-screen notifications, certificate pinning.

**Versions:** Flutter SDK `>=3.19.0` (developed/verified on **3.44.3** / Dart **3.12**) · iOS **13.0+** · Android **minSdk 23**, **compileSdk 35**, AndroidX Media3 **1.11.0**. iOS builds with **Swift Package Manager or CocoaPods**.

**Consuming apps must not declare ExoPlayer 2 themselves.** Media3 replaced ExoPlayer 2 in v0.3.0; with both on the classpath `androidx.media3.ui.PlayerView` can fail to construct with a `ClassCastException` on `AspectRatioFrameLayout`, which presents as audio playing with no video — latent and non-deterministic, since it depends on which class dependency resolution picks. Documented in [getting-started.md](docs/api-reference/getting-started.md#exoplayer-2-on-the-classpath) (issue #108).

**Android R8 rules are minimal.** `android/consumer-rules.pro` (shipped to every app) keeps only `CastOptionsProvider`'s constructor (named by the app's manifest meta-data, instantiated by the Cast SDK via reflection) and `SourceFile,LineNumberTable`; never add blanket `-keep`/`-keepnames` rules or app-wide options there (a previous `-keepnames class * { *; }` held a host app at 5% obfuscation). The package does not strip `Log.d/v/i` any more; the app must (see [getting-started.md](docs/api-reference/getting-started.md#android-release-builds-r8--obfuscation)). If you add a reflective lookup by class-name string, add its rule there and say why.

---

## Minimal working example

```dart
import 'package:zmedia_player/zmedia_player.dart';

final controller = MediaController.create(
  config: const MediaConfig(autoPlay: true),
);

await controller.load(const MediaItem(
  id: '1',
  title: 'Sample',
  url: 'https://example.com/video.mp4',
));

// In build():
MediaPlayerWidget(controller: controller, showControls: true);

// Always:
@override void dispose() { controller.dispose(); super.dispose(); }
```

`MediaController.create({String? playerId, MediaConfig? config})` makes a controller
(and its underlying `MediaPlayer`). It calls `initialize()` for you. One controller per
player; dispose it in `State.dispose()`.

---

## Public API map

Source of truth: [`lib/zmedia_player.dart`](lib/zmedia_player.dart). Each export below maps to one purpose.

### Core (`lib/src/core/`)
| Export | Purpose |
|---|---|
| `MediaController` | Reactive `ChangeNotifier` facade over `MediaPlayer`; use for UI. `create()` factory. Serializes every operation through a per-controller FIFO queue — see the gotcha below. |
| `MediaPlayer` | Lower-level engine; singleton per `playerId`; exposes all streams. |
| `MediaConfig` | Player configuration (autoPlay, boxFit, DRM, streaming, `respectSafeArea`, `immersiveLandscape`, `secureSurface`, …). `MediaConfig.httpHeaders` is **deprecated and inert** — neither native reads `config["httpHeaders"]`; use `MediaItem.httpHeaders`. |
| `CacheConfig`, `BufferConfig` | Cache + buffering sub-configs used by `MediaConfig`. |
| `CrashReporter` | Optional crash-reporting hook (`MediaPlayer.enableCrashReporting`). |
| `MediaPlayerException` (sealed) + subclasses | Typed errors: `MediaLoadException`, `NetworkException`, `DrmException`, `PlaybackException`, `InvalidStateException`, `PlayerDisposedException`, `ConfigurationException`, `PlatformOperationException`, `ProtocolMismatchException`. Plus **deprecated** `OperationBusyException` — never thrown any more (`MediaController` queues instead of rejecting), kept only so exhaustive `switch`es over the sealed hierarchy keep compiling. |
| `MediaPlayerPool` | Bounded pool of live `MediaController`/decoder sessions; underlies `MediaFeed`'s prewarm/activate/release lifecycle for scroll feeds. |
| `LocalMediaUtils` | Builds a `file://` URL from a filesystem path for local/cached-file playback (`fileUri`). |

### Models (`lib/src/models/`)
| Export | Purpose |
|---|---|
| `MediaItem` / `MediaType` / `StreamingFormat` | A playable item (url, title, artwork, drmConfig, `httpHeaders` — the canonical, wired header path; **all** entries are sent on both platforms) / `video`\|`audio` / `hls`\|`dash`\|`progressive`. `MediaItem.streamingFormat` (nullable) states the item's format explicitly and selects which of `hlsConfig`/`dashConfig` applies; `null` falls back to `MediaItem.resolvedStreamingFormat`'s path-based URL inference (`StreamingFormat.fromUrl`). Equality is id-based only. |
| `PlaybackState` / `PlayerState` / `PositionBasis` | State snapshot (position, duration, `bufferedPosition`, speed, volume, error, plus `liveEdgeOffset`/`positionBasis` + derived `isAtLiveEdge`/`isAtLiveEdgeWithin`/`isPositionWindowRelative` and `defaultLiveEdgeTolerance` = 15s) / `idle,buffering,ready,playing,paused,completed,error` / `absolute`\|`liveWindow`. |
| `Playlist` / `PlaybackMode` / `MediaRepeatMode` | Item collection + shuffle order / `sequential`\|`shuffle` / `none`\|`single`\|`all`. **Note: the enum is `MediaRepeatMode`, not `RepeatMode`.** |
| `SubtitleTrack` / `SubtitleFormat` / `SubtitleConfig` / `SubtitleAlignment` | Subtitle track, format (`srt,webvtt,ass,ssa,ttml`), styling, alignment. |
| `QualityTrack` / `AudioTrack` | Selectable video-quality / audio-track descriptors. |
| `StreamingConfig` / `BitrateSelectionStrategy` / `HlsConfig` / `DashConfig` | Adaptive-streaming config; `HlsConfig`/`DashConfig` wire `enableDvr` (seek gating + live duration reporting), `liveLatency` (a **join target** on both platforms; *maintained* after a rebuffer on iOS only — ExoPlayer's live speed control is inert for ordinary HLS/DASH, issue #110), and inherited `maxBitrate`/`minBitrate`/`enableAdaptiveBitrate` to native (see [live-streaming.md](docs/api-reference/live-streaming.md) for the per-field, per-platform table). Exactly one of the two applies per item, chosen by `MediaItem.resolvedStreamingFormat`; they are **never** cross-applied, so an HLS-on-iOS/DASH-on-Android app must set both. `enableLiveStream` is deprecated — use `MediaItem.isLive`. |
| `DrmConfig` / `DrmScheme` / `EzdrmConfig` / `DrmSession` | DRM config + factories (`.widevine`, `.fairplay`, `.ezdrm`, `.token`); session state. `DrmConfig.minWidevineSecurityLevel` sets the floor for Android Widevine only (no effect on iOS FairPlay). |
| `BufferingConfig` / `BufferHealth` / `BufferStatus` / `BufferStatistics` | Adaptive buffering config + health/stats. |
| `NetworkStatus` / `NetworkQuality` / `ConnectionType` / `NetworkChangeEvent` | Network monitoring model. `NetworkStatus.fromPlatform` honours the platform's `quality` field when it parses, falling back to `NetworkQuality.fromBandwidth(downloadSpeed)` only when `quality` is absent or unparseable (issue #112 — see the `onNetworkStatusChanged` payload note below). |
| `QoEMetrics` / `PerformanceMetrics` / `EngagementMetrics` / `PlaybackEndReason` / `BufferEventType` | Analytics/QoE models. |
| `NotificationConfig` / `NotificationAction` / `NotificationPriority` | Lock-screen / Control Center notification config. `priority`, `dismissible`, and `customActions` are wired **Android only** — no faithful `MPRemoteCommandCenter` equivalent exists on iOS. `showSeekForward`/`showSeekBackward` are wired on **both** platforms with one contract: the control is offered iff `flag && MediaPlayer.isSeekable` (Android `ACTION_FAST_FORWARD`/`ACTION_REWIND` + a notification button; iOS `skipForwardCommand`/`skipBackwardCommand`). `seekInterval` is display-only on both — the host app performs the seek. |
| `PipConfig` / `PipAction` / `PipState` / `PipStatus` / `PipActionEvent` | Picture-in-Picture config + state. `PipConfig.actions`/`showPlaybackControls` are wired **Android only** for custom actions (`showPlaybackControls` partially affects iOS via `requiresLinearPlayback`, iOS 14+); tapping a custom action delivers a `PipActionEvent` on `MediaPlayer.pipActionStream`. |
| `CastDevice` / `CastDeviceType` / `CastState` / `CastStatus` / `CastConfig` | Casting (Chromecast/AirPlay) model — no DLNA support exists in this package. |

### Services (`lib/src/services/`)
| Export | Purpose |
|---|---|
| `NotificationService` | Lock-screen/Control Center media controls. `initialize(playerId, mediaPlayer:)` then `show()`/`dismiss()`; `actionEventStream` (`actionStream` is deprecated). The `NotificationConfig` crosses the channel **only** at `initialize()` (`show()` renders from whatever native holds) — change it afterwards with `updateConfig(config, playerId:)`, which re-sends it and re-renders a showing notification in place. Action wire values live in `NotificationActions` — `seekForward`/`seekBackward` are `'seekForward'`/`'seekBackward'`, matching what both native handlers emit. |
| `CastService` | Cast device discovery + connection. |
| `StreamingService` | Bandwidth estimation + quality recommendation. |
| `CacheService` | Downloads a media file to disk (`downloadAndCache`/`cacheMedia`/`preloadMedia`) and plays it back from there via `getCachedFileUri` — including fully offline for non-DRM content. Not a full download-manager (no background-transfer queue) and **not** offline DRM — no license can be persisted for offline playback on either platform. |
| `SubtitleService` | Parse SRT/WebVTT/ASS/SSA into tracks. |
| `BufferingService` | Buffer-health monitoring (`bufferHealthStream`). |
| `NetworkResilienceService` | Network status + reconnection/retry. |
| `AnalyticsService` | QoE metrics collection. |

### Widgets (`lib/src/widgets/`)
| Export | Purpose |
|---|---|
| `MediaPlayerWidget` | The video surface + controls overlay. Primary widget. Forwards gestures as bare callbacks (`onTap`/`onDoubleTap`/`onLongPress`) **and** position-carrying counterparts (`onTapDown`/`onDoubleTapDown`/`onLongPressStart`). The controls overlay is **always mounted and always hit-testable** (the built-in controls additionally gate themselves with `ExcludeSemantics` + `IgnorePointer` + zero opacity while hidden); the package's own full-surface tap detector is stacked **below** it. Rule: *a gesture is handled by the topmost widget in the controls overlay that claims it, and only reaches the built-in detector when no overlay widget claimed it — regardless of visibility.* `enableBuiltInGestures: false` (default `true`) drops the detector entirely so a `customControls` host owns every gesture; none of the six callbacks are then invoked. Sizes itself from `aspectRatio` (default: the video's natural ratio, 16:9 fallback) unless `expandToFill: true`, which fills the parent instead — see the sizing gotcha below. Its `controller` may be swapped in place: a swap to a different `playerId` tears the native view down and recreates it for the new player; a swap to the same `playerId` keeps the surface. |
| `MediaControls`, `MaterialMediaControls`, `CupertinoMediaControls`, `AdaptiveMediaControls` | Built-in control overlays; `Adaptive` picks Material/Cupertino per platform. All three derive visibility from `MediaController.controlsVisible` (they no longer keep a private copy), so they behave correctly when passed as `customControls` and therefore left mounted while hidden. `MediaControls` exposes `onBackgroundTap`/`onBackgroundTapDown`/`onBackgroundDoubleTap`/`onBackgroundDoubleTapDown` so `MediaPlayerWidget` can forward its own tap/double-tap callbacks — position included — into the visible overlay. |
| `CustomControlsBase` / `ControlsState` | Base class to build a fully custom overlay; implement `buildControls(context, ControlsState)`. Because the overlay stays mounted while hidden, a custom overlay owns its own visibility (`ControlsState.isVisible` / `.animation`) **and** must wrap anything that should not be tappable while invisible in `IgnorePointer` — zero opacity does not stop hit testing. |
| `FullscreenMediaPlayer`, `MaterialFullscreenPlayer`, `CupertinoFullscreenPlayer` | Fullscreen route wrappers. |
| `SubtitleView` | Renders the active subtitle cue. |
| `SettingsMenu`, `QualityMenu`, `AudioTrackMenu`, `SubtitleMenu`, `SubtitleStylingMenu`, `SpeedMenu` | Bottom-sheet settings + submenus. |
| `QualityBadge`, `TimeDisplay`, `ControlButton`, `SeekBar`, `VolumeSlider`, `LiveBadge`, `BufferHealthBadge` | Reusable control components. |
| `BufferingIndicator`, `NetworkQualityIndicator`, `ErrorOverlay` (never renders raw platform/exception text — unmatched errors show `ErrorOverlay.genericMessage`; a 403 reads as retryable; the developer "Error Code:" chip is opt-in via `showErrorCode`, default `false`; `MediaPlayerWidget`'s default error UI is fed `MediaController.error`, the typed exception, issue #135), `FeedbackOverlay`, `VolumeChangeOverlay`, `SeekFeedbackOverlay`, `PlaybackFeedbackOverlay`, `ToastNotification` | Status/feedback overlays. |
| `MediaListPlayer` | Visibility-aware player for `ListView` (auto play/pause). |
| `MediaFeed` | Scroll feed of players (TikTok/Reels-style) backed by `MediaPlayerPool`: bounded concurrent decoder sessions, a configurable prewarm window for upcoming items, activation debounce during fast flings, releasing players once they leave the live window, and an optional `autoPlayPolicy` (e.g. `conservativeAutoPlayPolicy`) to withhold autoplay on metered/poor connections. |
| `AirPlayButton` | Native iOS AirPlay route picker (iOS only). |

### Security (`lib/src/security/`)
| Export | Purpose |
|---|---|
| `CertificatePinningConfig` | TLS pinning for license/CDN endpoints; pins are `hex(SHA-256(SPKI))`; enforced natively. |
| `SecureStorage` / `PlatformSecureStorage` / `SecureStorageException` | Keychain/Keystore-backed secure storage (no plaintext fallback). |
| `InputValidator` | URL/config validation; enforces HTTPS-for-DRM. |

---

## Streams to listen to

All are broadcast streams on `MediaPlayer` (reach via `controller.player`). `MediaController`
also re-emits via `ChangeNotifier`, so for UI you can just `AnimatedBuilder(animation: controller)`.
`MediaController` additionally exposes `errorStream` (re-emits `MediaPlayer.errorStream`) and
`error` (the most recently observed typed error, cleared once state moves on) directly, so a UI
doesn't have to reach through `controller.player` just for error state.

| Stream | Emits |
|---|---|
| `stateStream` | `PlaybackState` (full snapshot) |
| `positionStream` / `durationStream` | `Duration` (throttled position / total) |
| `volumeStream` / `speedStream` | `double` |
| `qualityTracksStream` / `audioTracksStream` / `subtitleTracksStream` | `List<…Track>` (populated **after Play**) |
| `bandwidthStream` | `int` (bits/sec) |
| `bufferHealthStream` | `BufferHealth` |
| `drmSessionStream` | `DrmSession` |
| `pipStatusStream` / `castStatusStream` / `castDevicesStream` | `PipStatus` / `CastStatus` / `List<CastDevice>` |
| `pipActionStream` | `PipActionEvent` (custom `PipConfig.actions` tap — Android only) |
| `notificationActionStream` | `String` (action id) |
| `errorStream` | `MediaPlayerException` (typed — see error categories below) |
| `pauseReasonStream` | `PlayerPauseReason` — why a `paused` transition happened, when native attributes it |
| `networkStatusStream` / `networkChangeStream` | `NetworkStatus` / `NetworkChangeEvent` |

### `pauseReasonStream` — pause attribution (issue #126)

Emits only when native attaches a `pauseReason` to its `onStateChanged` event. An
unattributed pause emits **nothing** — `PlayerPauseReason.fromWireValue` returns `null` for an
absent *or* unrecognized value and never guesses, because a wrong `user` is worse than none for
a host keying "don't auto-recover" off it.

| `PlayerPauseReason` | wire value | Android | iOS |
|---|---|---|---|
| `user` | `"user"` | player-reported (`PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST`) | **host-inferred** — a flag set by this package's own `pause()` |
| `audioFocusLoss` | `"audioFocusLoss"` | player-reported (`..._AUDIO_FOCUS_LOSS`) | `AVAudioSession` interruption in progress (call/Siri/alarm) |
| `audioBecomingNoisy` | `"audioBecomingNoisy"` | player-reported (`..._AUDIO_BECOMING_NOISY` — headphones unplugged) | **never sent** |
| `remote` | `"remote"` | player-reported (`..._REMOTE` — notification/Bluetooth/Auto) | **never sent** |

The `user` asymmetry is real and deliberate: AVFoundation exposes no `reasonForPausing`, so iOS
has nothing to read and infers instead. Same class of documented cross-platform divergence as
`liveEdgeOffset` (CLAUDE.md gotcha 15). `test/native_contract/pause_reason_vocabulary_test.dart`
parses both natives as text and fails on drift in either direction.

**Breaking, as of this change:** this stream used to emit *only* `audioFocusLoss` (it was
matched against a hardcoded string, which is why `user` was declared but unreachable). Code that
treated any event here as "focus lost" must now switch on the value.

Native→Dart events (handled in `MediaPlayer._handleMethodCall`, dispatched by `playerId`):
`onStateChanged`, `onPositionChanged`, `onDurationChanged`, `onQualityTracksChanged`,
`onSubtitleTracksChanged`, `onAudioTracksChanged`, `onBandwidthChanged`, `onDrmSessionUpdate`,
`onNotificationAction`, `onPipStatusChanged`, `onPipAction`, `onCastStatusChanged`,
`onCastDevicesChanged`, `onNetworkStatusChanged`, `onScreenCaptureChanged`, `onError`.
(This list previously named `onPlaybackStateChanged`, `onVolumeChanged`, `onSpeedChanged`,
`onBufferHealthUpdate`, `onBandwidthUpdate` and `onPlatformViewError` — none of which appear
in `_handleMethodCall`'s switch. `onPlaybackStateChanged` is an ExoPlayer *listener* method on
the Kotlin side, not a channel event; the wire name is `onStateChanged`. Volume, speed and
buffer health are Dart-side state, not native events. Separately, native does emit
`onPlatformViewError`, `onNativeError` and `onNativeWarning`, but Dart has **no handler** for
any of them — they land in the `default:` "Unhandled method call" branch.)

**`onPositionChanged` payload.** `{playerId: String, position: int(ms), positionBasis: String?,
liveEdgeOffset: int(ms)?, publishedLiveEdgeOffset: int(ms, signed)?}`. `positionBasis` is `"absolute"` or `"liveWindow"` (absent or
unrecognised -> `PositionBasis.absolute`). `liveEdgeOffset` is **omitted entirely** (never a
sentinel) for VOD and whenever the platform cannot answer — a missing key clears
`PlaybackState.liveEdgeOffset` to `null`. Both ride this existing ~500ms event rather than a
new channel event. Sources: Android `Player.getCurrentLiveOffset()`, sanity-checked against
`Timeline.Window.durationMs` before being trusted (issue #109 — a manifest whose unix-time
anchor disagrees with its own segment timeline can make `getCurrentLiveOffset()` report
broadcast age instead of live-edge distance, as a real, non-`C.TIME_UNSET` number), falling
back to `Timeline.Window.durationMs - getCurrentPosition()` on `C.TIME_UNSET` **or** when the
reported value exceeds the window duration; and `Timeline.Window.isLive()`. A rejected value
also logs a one-time-per-item native warning pointing at issue #110 (same anchor defect
silently defeats `liveLatency`). iOS end-of-`AVPlayerItem.seekableTimeRanges.last` minus
`currentTime()` — bounded by construction, no equivalent check needed — with `"liveWindow"`
only when the DVR window translation applies. The live-without-DVR basis therefore differs by
platform (`liveWindow` on Android, `absolute` on iOS) **by design** — each reports the basis
its values are actually on. See
[live-streaming.md](docs/api-reference/live-streaming.md#manifest-time-anchor-defect-liveedgeoffset-and-livelatency)
for the full diagnosis.

**`liveEdgeOffset` itself measures a different quantity on each platform** (issue #120), not
just a units/timeline detail: Android reports distance from the *published* live edge
(commonly 15-30s during healthy playback); iOS's "bounded by construction" computation above
means AVPlayer keeps the playhead pinned to the seekable range's end during live playback, so
the value reads under a second there regardless of stream health. `isAtLiveEdge` is
consequently effectively always `true` on iOS, and a `liveLatency` cushion maintained on iOS
(via `automaticallyPreservesTimeOffsetFromLive` — iOS is the only platform that maintains one;
`liveLatency` is a join target only on Android, issue #110) is not observable through
`liveEdgeOffset` at all. See
[live-streaming.md](docs/api-reference/live-streaming.md#platform-divergence-this-value-measures-different-things)
for the full explanation.

**`publishedLiveEdgeOffset`** (issue #120, additive) is the cross-platform-comparable
companion to `liveEdgeOffset`, which is unchanged. Signed, **not clamped**, omitted from the
payload when unknowable (a missing key clears `PlaybackState.publishedLiveEdgeOffset` to
`null`). Android: `Player.getCurrentLiveOffset()` through the same #109 guard
(`trustedPublishedLiveOffsetMs`), `null` when rejected, with no bounded fallback. iOS:
`configuredTimeOffsetFromLive` (else `recommendedTimeOffsetFromLive`) plus
`seekableTimeRanges.last.end - currentTime()`; model-derived, **pending on-device
validation**, and not `currentDate()`/wall-clock based. Helper:
`PlaybackState.isAtPublishedLiveEdgeWithin(tolerance)` (no default-tolerance getter). Use it
for latency readouts/thresholds across platforms; keep `liveEdgeOffset` for stall watchdogs.

**`onNetworkStatusChanged` payload.** `{playerId: String, quality: String?, downloadSpeed:
int(bytes/sec)?, isMetered: bool?, connectionType: String?}`. `quality` is one of
`excellent`/`good`/`fair`/`poor`/`offline`; as of issue #112, `NetworkStatus.fromPlatform`
parses and uses it directly, falling back to `NetworkQuality.fromBandwidth(downloadSpeed)`
only when `quality` is absent or unparseable. This matters because on Android API >= 23
`downloadSpeed` derives from `NetworkCapabilities.linkDownstreamBandwidthKbps`, a hint Android
documents as possibly `0` on a live, connected network — `fromBandwidth(0)` would misreport
`NetworkQuality.offline` if `quality` were still ignored. `NetworkMonitor.kt` floors that hint
against `estimateBandwidthFromType` when non-positive on a network with real capabilities in
hand; `offlineStatus()` (the canonical no-connection map on both platforms) is unaffected.
`connectionType == "none"`, set only by `offlineStatus()`, remains the reliable reachability
signal independent of `quality`/`isAvailable`. `NetworkMonitor.swift`'s
`estimateBandwidth(from:)` had its own instance of this bug in its final fallthrough branch
(reached only for a satisfied `NWPath` whose interface matched none of the recognized types):
it used to return `(0.0, "none")`, i.e. a *connected* path emitting the same shape as a genuine
disconnection. It now returns `(1.0, "unknown")`, mirroring Android's `else -> 1000`
(`estimateBandwidthFromType`) / `else -> "unknown"` (`connectionType`) fallthrough. Unlike
Android, iOS's `downloadSpeed` is never link-derived at all — every branch of
`estimateBandwidth(from:)` is a fixed per-transport constant chosen from interface type alone
(ethernet 50, wifi 5–10, cellular 2, loopback 1000, other/unknown 1 Mbps), not a measurement.
See `docs/api-reference/events.md#onnetworkstatuschanged` and
`docs/api-reference/models.md`'s Network section.

**Error categories.** `onError` carries a `category` in its details, drawn from a vocabulary both
platforms share: `NETWORK`, `HTTP`, `DRM`, `DECODER`, `SOURCE`, `UNKNOWN`. Dart maps these onto the
sealed exception hierarchy and emits typed exceptions on `errorStream`. **The vocabulary is
guarded by a test that parses the native sources as text**
(`test/exceptions/error_category_vocabulary_test.dart`) — if you add or rename a category on one
platform, add it to `MediaErrorCategory` and to both native categorisers, or that test fails. The
same technique guards the `connectionType` vocabulary in
`test/models/network_status_vocabulary_test.dart`, the Android HTTP-header wiring in
`test/native_contract/android_http_headers_test.dart` (issue #127 — see the header note
below), the notification-artwork header wiring in
`test/native_contract/notification_artwork_headers_test.dart`, and the `pauseReason`
vocabulary in `test/native_contract/pause_reason_vocabulary_test.dart`, and the one-off
post-seek `onPositionChanged` in `test/native_contract/paused_seek_position_test.dart`
(issue #134: both natives emit exactly one position event after a seek regardless of play
state — Android from `onPositionDiscontinuity`, iOS from the seek completion; the periodic
tick stays silent while paused; `MediaPlayer.seekTo` also updates optimistically for non-live
items).

**`load()` completing != loaded (issue #125).** `MediaPlayer.load()`/`MediaController.load()`
resolving means the item was *handed to the platform*. ExoPlayer and AVPlayer accept a media item
synchronously and only then fetch the manifest, negotiate DRM and decode — a 404, dead CDN,
expired licence or unsupported codec surfaces **after** the future has already completed
successfully. Observe the outcome instead: `PlayerState.ready`/`.playing` for success (reliable on both platforms since #138: iOS emits `ready` only from `AVPlayerItem.status`),
`errorStream` + `PlayerState.error` for failure.

`PlayerState.error` is now **terminal**: it is held until the next explicit host command
(`load`/`play`/`stop`/`seekTo`/`setPlaylist`/`skipToIndex`) or until native reports real forward
progress (`playing`/`completed`). Previously the quiescent state each platform emits as a
*consequence* of the failure (`idle` on Android, `paused` on iOS — both arrive right after
`onError`) overwrote it, so a failed load ended up byte-identical to a viewer pause. Both natives
now suppress that trailing event at the source (`playerError != null` in `MediaPlayerManager.kt`;
`currentItem?.status == .failed` in `MediaPlayerManager.swift`), and Dart latches it as well so
new Dart against an older cached native build still behaves. Buffer telemetry (`isBuffering`,
`bufferPercentage`) is deliberately still passed through while latched.

`PlayerState.completed` likewise **persists** after a natural end (issue #132). The `paused`
each platform used to emit right after `completed` (Android `onIsPlayingChanged(false)`, iOS
`timeControlStatus` -> `.paused`) is suppressed natively (`STATE_ENDED` guard in
`MediaPlayerManager.kt`; `currentItemPlayedToEnd` in `MediaPlayerManager.swift`), and
`MediaPlayer._completedLatched` holds it in Dart until a host command or another native state.
Pinned by `test/native_contract/completed_persists_test.dart`.

A load that produces *no* outcome at all is caught by `MediaConfig.loadTimeout` (default 30s,
`null` disables): it reports a `NetworkException` with `isTimeout: true` on `errorStream`. The
timer is **Dart-only** — it never crosses the channel and no native code reads it — and refuses to
fire unless the player is still `buffering` **and** `position` has not advanced, so a slow-but-
progressing load is never killed.

**Protocol version.** `initialize` exchanges a protocol version in both directions; a skew raises
`ProtocolMismatchException` rather than a raw `MissingPluginException`. If you add a MethodChannel
method that older native builds will not have, consider whether the version needs incrementing —
purely additive native→Dart events do not, since an old native build simply never sends them.

**`mediaItem` payload.** Includes `streamingFormat` (`'hls'`/`'dash'`/`'progressive'`, or `null`
when the host left inference on) alongside `isLive`. Native prefers it over its own URL sniffing
when picking `hlsConfig` vs `dashConfig`, the Media3 `MediaSource` type (Android), whether to
parse the HLS manifest for quality tracks (iOS), and the cast `MediaInfo` contentType
(`CastHandler.kt`); an absent/unknown value falls back to the same path-based inference Dart uses
(`endsWith('.m3u8')`/`endsWith('.mpd')` on the URL path). `loadMediaOnCastDevice`'s reduced
`mediaItem` map carries the key too.

**Config-snapshot payloads (`load`, `setPlaylist`, `skipToIndex`).** Every Dart entry point that
makes native load a media item carries the current `MediaConfig` snapshot under a `config` key,
serialized the same way `initialize`/`updateConfig` already do:

| Method | Payload |
| --- | --- |
| `load` | `{playerId, mediaItem, config}` |
| `setPlaylist` | `{playerId, playlist, startIndex, config}` |
| `skipToIndex` | `{playerId, index, config}` |

`skipToNext`, `skipToPrevious` and playlist auto-advance on completion all route through
`skipToIndex`, so they are covered by the same key. The snapshot is sent on **every** such call,
so a rebuilt config (e.g. flipping `hlsConfig.enableDvr`) takes effect on the next load —
including a playlist-driven one — without a separate `updateConfig()` call. On the next *load*,
specifically: see the same-item guard below, where a `setPlaylist` for the item already playing
stores the new config but does not reload. Native replaces its
stored config wholesale from this before any config-dependent work runs, but deliberately does
not re-run `applyConfig()`/volume-speed-mute reapplication from these paths (that would undo an
in-progress runtime `setMuted()` call — see `MediaPlayerManager.kt`'s/`.swift`'s `loadMediaItem`
doc). `config` is optional on the native side on all three: an absent key leaves the stored
config untouched, so an older Dart caller cannot break a newer native build. Per-item
`httpHeaders`/`drmConfig` are unaffected by all of this — they live on `MediaItem`, not
`MediaConfig`. (`MediaConfig.httpHeaders` exists, is still serialized, and is **deprecated and
inert**: no native code has ever read `config["httpHeaders"]`.)

**HTTP headers reach native from `MediaItem.httpHeaders` only, and all of them do.** Android
hands the entire map to `DefaultHttpDataSource.Factory.setDefaultRequestProperties` in a
single call; iOS sets `AVURLAssetHTTPHeaderFieldsKey` in a single assignment (converting a
`Cookie` header into `AVURLAssetHTTPCookiesKey` cookies first). Android used to call
`setDefaultRequestProperties` once per entry — that method *replaces* rather than merges (it
delegates to `RequestProperties.clearAndSet`), so only the **last** header survived (issue
#127). If you touch this code, note the asymmetry with the sibling API
`HttpMediaDrmCallback.setKeyRequestProperty(key, value)`, which **is** additive and is
correctly called per entry in `DrmHandler.kt`. `test/native_contract/android_http_headers_test.dart`
parses the Kotlin source and fails if the per-entry pattern returns.

The same map now also reaches the **notification-artwork** frame extraction, which makes its
own HTTP requests against the media URL and used to make them unauthenticated (Android passed
a hardcoded `emptyMap()` to `MediaMetadataRetriever.setDataSource`; iOS built a bare
`AVURLAsset(url:)`), so artwork silently never appeared for a signed/authenticated URL.
`NotificationService.show()` sends `httpHeaders` on its `mediaItem` payload and both
`NotificationHandler`s read it; iOS builds every asset through `makeAVURLAsset`
(`AssetHTTPOptions.swift`), shared with the playback path so the `Cookie` ->
`AVURLAssetHTTPCookiesKey` conversion applies there too. Guarded by
`test/native_contract/notification_artwork_headers_test.dart`.

**`setPlaylist` and the same-item guard.** `MediaPlayer.setPlaylist()` sends the payload in the
table above (`{playerId, playlist, startIndex, config}`) on **every** call — the #79 fix changed
no payload. What it changed is what native does with it: `MediaPlayerInstance.setPlaylist` on
**both** platforms updates `currentPlaylist`/`currentIndex` unconditionally but **skips** its
`loadMediaItem` call when
`items[startIndex]` is, key for key, the item already loaded (`currentMediaItem`) *and* that
item is still in progress. So a playlist can be extended in place, or re-issued to change
`mode`/`repeatMode`, without restarting the item under the viewer.

- **Comparison:** whole-serialized-item structural equality (Kotlin `Map.equals`;
  `NSDictionary.isEqual(to:)` on iOS), not an `id` check. An `id` match alone would silently
  swallow deliberate re-issues — a re-signed `url`, refreshed `httpHeaders`, a rotated
  `drmConfig` token or `drmConfig.headers`. A missing `id` is never self-identifying.
- **In progress:** `STATE_READY`/`STATE_BUFFERING` on Android; on iOS a `.readyToPlay`
  `currentItem` plus a `currentItemIsSpent` flag (set by `stop()` and the play-to-end
  notification, cleared by `loadMediaItem`/`play`/`seekTo`) — iOS needs the flag because
  `stop()` there is pause + `seek(to: .zero)` and a finished item stays attached, neither of
  which is visible from `AVPlayer` state the way ExoPlayer's `playbackState` is.
- **`skipToIndex` deliberately has no guard** (and therefore neither do
  `skipToNext`/`skipToPrevious`): "skip to the index you are on" is a restart, and
  `MediaRepeatMode.single` is implemented through exactly that call from
  `MediaPlayer._handlePlaybackCompleted`.
- **A changed `MediaConfig` does not force a reload.** The `config` snapshot above is stored
  unconditionally and *first* — including on the skip path and the early-return paths — so the
  next real load uses it. But storing it never by itself triggers a load: a `setPlaylist` that
  carries a new config for an unchanged, in-progress item **stores the config and skips the
  load**, by design. (`MediaConfig`/`HlsConfig`/`DashConfig` define no `operator ==`, so a
  freshly built config is never equal to the previous one and comparing them would make the
  guard useless; and most `MediaConfig` streaming fields cannot take effect mid-item natively
  without a reload anyway.) `updateConfig()` is the "apply to live playback now" API; `load()`
  is "apply *and* reload".
- **Event coherence:** when native skips the load it re-emits `onStateChanged`,
  `onDurationChanged` and the three `on*TracksChanged` events. Dart mirrors the guard in
  `MediaPlayer._isPlaylistReloadSkipped` and skips its own "a load is coming" reset (clearing
  track lists, forcing `buffering`, resetting speed); the native re-emit is the safety net if
  the two comparisons ever disagree.

---

## Feature snippets

### Playlist
```dart
await controller.setPlaylist(Playlist(
  id: 'p', title: 'My list', items: [item1, item2],
  mode: PlaybackMode.sequential,        // or .shuffle
  repeatMode: MediaRepeatMode.all,      // none | single | all
));
await controller.skipToNext();          // / skipToPrevious / skipToIndex

// Extending (or re-issuing) a playlist does NOT restart the item already
// playing -- useful for sliding-window queues and for toggling shuffle
// mid-playback. See docs/api-reference/player-api.md.
await controller.setPlaylist(Playlist(
  id: 'p', title: 'My list', items: [item1, item2, item3],
  mode: PlaybackMode.shuffle,
  repeatMode: MediaRepeatMode.all,
));
```

### Quality / subtitles / audio (after Play)
```dart
await controller.setQualityTrack(controller.qualityTracks.first);
await controller.enableAutoQuality();
await controller.setSubtitleTrack(controller.subtitleTracks.first); // null to disable
await controller.setAudioTrack(controller.audioTracks.first);
```

### DRM (HTTPS required)
```dart
final drm = Platform.isAndroid
  ? DrmConfig.widevine(licenseUrl: 'https://ls/widevine', headers: {'Authorization': 'Bearer …'})
  : DrmConfig.fairplay(licenseUrl: 'https://ls/fairplay', certificateUrl: 'https://srv/cert.cer');
await controller.load(MediaItem(id: 'p', title: 'Protected', url: 'https://cdn/v.mpd', drmConfig: drm));
controller.player.drmSessionStream.listen((s) => print(s.state));
```

### Notifications (lock screen / Control Center)
```dart
final notifications = NotificationService(const NotificationConfig(enabled: true));
await notifications.initialize(controller.playerId, mediaPlayer: controller.player); // pass the player!
await notifications.show(mediaItem: item, state: controller.state, playerId: controller.playerId);
notifications.actionEventStream.listen((e) { /* play|pause|next|previous|stop|seekForward|seekBackward|seekTo */ });

// Runtime config change -- the ONLY thing that re-sends the config to native.
await notifications.updateConfig(
  const NotificationConfig(enabled: true, showSeekForward: true),
  playerId: controller.playerId,
);
```
If `MediaItem.artworkUrl` is null, the artwork is auto-generated from a **video frame**. That
extraction (Android `MediaMetadataRetriever`, iOS `AVAssetImageGenerator` via the shared
`makeAVURLAsset` helper in `AssetHTTPOptions.swift`) issues its **own** HTTP requests against
`mediaItem["url"]`, separate from playback's, so `show()` sends `httpHeaders` on the
`mediaItem` payload and both handlers apply it — without it the fetch was unauthenticated and
401/403'd on a signed URL, silently yielding no artwork. Headers are deliberately not applied
to an `artworkUrl` fetch (independent, often third-party host). Guarded by
`test/native_contract/notification_artwork_headers_test.dart`.

The config is applied at `initialize()` and changed thereafter **only** via `updateConfig()`;
`show()` re-renders from whatever config native already holds, so mutating flags anywhere else
has no effect. `updateConfig` re-sends `initializeNotification`, re-renders an already-showing
notification (stored `MediaItem` + latest `PlaybackState`) but never displays one that was not
showing, reuses the `initialize()` stream subscriptions rather than duplicating them, dismisses
before adopting an `enabled: false` config, and stores-without-sending when called before
`initialize()`.

Seek controls are opt-in (`showSeekForward`/`showSeekBackward`, both default `false`) and are
rendered **iff the flag is true AND the item is seekable** — identical on Android and iOS.
`seekInterval` only labels the control; the host app must apply the same `Duration` when it
handles the `seekForward`/`seekBackward` event.

### Fullscreen / landscape display
```dart
const MediaConfig(
  respectSafeArea: true,     // inset video below status bar / notch
  immersiveLandscape: true,  // hide system status bar in landscape (restored on portrait)
);

// expandToFill: true needs a definite size from the parent — give it one:
Stack(children: [
  Positioned.fill(child: MediaPlayerWidget(controller: controller, expandToFill: true)),
  // ...your overlay chrome above it
]);
```

### PiP & casting
```dart
if (await controller.checkPipAvailability()) await controller.enterPictureInPicture();
await controller.startCastDiscovery();
await controller.connectAndLoadMedia(device);
controller.player.pipActionStream.listen((e) { /* PipConfig.actions tap, Android only */ });
```

### Direction-aware double-tap seek
```dart
LayoutBuilder(
  builder: (context, constraints) => MediaPlayerWidget(
    controller: controller,
    // localPosition is relative to the widget's own box, so divide by
    // constraints.maxWidth (NOT the screen width).
    onDoubleTapDown: (details) {
      final back = details.localPosition.dx < constraints.maxWidth / 2;
      final target = controller.position + Duration(seconds: back ? -10 : 10);
      controller.seekTo(target < Duration.zero ? Duration.zero : target);
    },
  ),
)
```
Supplying `onDoubleTapDown` (or bare `onDoubleTap`) suppresses the built-in
double-tap-to-play/pause; supplying both runs `onDoubleTapDown` first, then `onDoubleTap`.

### Live streaming (DVR seek gating)
```dart
final controller = MediaController.create(
  config: const MediaConfig(hlsConfig: HlsConfig(enableDvr: true)),
);
await controller.load(MediaItem(id: 'live', title: 'Live', url: 'https://cdn/live.m3u8', isLive: true));
controller.player.isSeekable; // false for a live item unless enableDvr was set on the config
                              // matching its resolved StreamingFormat at load()
await controller.seekTo(pos); // throws InvalidStateException on live + !isSeekable

// URL not self-describing (CDN rewrite / signed / extension-less)? State the format:
await controller.load(MediaItem(
  id: 'live2', title: 'Live', url: 'https://cdn/live/eu/primary?token=abc',
  isLive: true, streamingFormat: StreamingFormat.dash,
));
```
Without `enableDvr: true`, a live item reports `isSeekable == false` and no duration; `seekTo`
throws rather than silently doing nothing. `hlsConfig` is never reused for a DASH item (and vice
versa) — in debug builds, a live item that resolves to a format whose config is `null` logs a
one-time warning naming the missing config and the consequence. See
[live-streaming.md](docs/api-reference/live-streaming.md).

### Live-edge signal (do not stall-detect on `position`)
```dart
controller.positionBasis;   // PositionBasis.absolute | .liveWindow
controller.liveEdgeOffset;  // Duration? — distance behind the live edge; null for VOD
controller.isAtLiveEdge;    // offset <= PlaybackState.defaultLiveEdgeTolerance (15s); false for VOD
controller.publishedLiveEdgeOffset; // Duration? signed, cross-platform distance from the published edge; null when unknowable (#120)
```
On `PositionBasis.liveWindow` the window start slides forward with the playhead, so a
**constant `position` is healthy playback, not a stall** — a naive position-sampling watchdog
escalates forever. `liveEdgeOffset` is the reliable signal **on Android**: it grows without
bound against a genuinely frozen playhead there. Reported for live streams with **and
without** `enableDvr`. **On iOS it is not sufficient on its own** (issue #124): the offset is
computed and emitted only from inside `AVPlayer.addPeriodicTimeObserver`'s block, which stops
firing when time stops progressing, so a hard stall freezes it rather than growing it. A
correct watchdog carries three signals — offset growth, `position` repeating on an absolute
basis, and **event staleness** ("no `onPositionChanged` at all while the host still intends to
play") — and stays armed while the player reports `buffering`, which is the state a stall is
reported in on both platforms. **Android and iOS also measure `liveEdgeOffset` itself
differently and the values are not comparable — `isAtLiveEdge` is effectively always `true` on
iOS.** See
[Platform divergence](docs/api-reference/live-streaming.md#platform-divergence-this-value-measures-different-things)
and [Stall watchdog for live streams](docs/api-reference/live-streaming.md#stall-watchdog-for-live-streams).

---

## Conventions & gotchas

- **One barrel.** Add a new public type? Export it from `lib/zmedia_player.dart` or it's internal.
- **Always `dispose()`** controllers/services in `State.dispose()` — they hold native resources + timers. `dispose()` is synchronous and safe mid-`initialize`/`load` (issue #139: it waits for the in-flight initialize, then sends native `dispose`; later commands throw `PlayerDisposedException`). When you must *wait* for the native player to be gone — replacing a still-loading controller on the same `playerId` — `await controller.release({timeout})` instead (stop, then dispose; `TimeoutException` if native overran; idempotent).
- **`MediaRepeatMode`**, not `RepeatMode` (renamed; breaking).
- **DRM requires HTTPS** for both license and media URLs (`InputValidator` enforces it).
- **Streaming format is resolved per item, never cross-applied.** `MediaItem.streamingFormat`
  wins; otherwise it is inferred from the URL's *path* with `endsWith` (`.m3u8`/`.mpd`), query
  and fragment stripped — not a `contains` scan of the whole URL. Set it explicitly for
  rewritten/signed/extension-less manifest URLs.
- **Quality/subtitle/audio tracks appear only after `play()`** — native reports them once buffering starts.
- **Notifications need the player**: `initialize(playerId, mediaPlayer: …)` or lock-screen state won't sync.
- **MethodChannel calls are async** — always `await`.
- **`MediaController` operations are queued, not rejected.** Every controller method (`play`, `pause`, `seekTo`, `setVolume`, `load`, track selection, `updateConfig`, …) goes onto a per-controller FIFO queue and runs one at a time, in submission order. Calling while another operation is in flight is fine — the new call waits its turn, so interleaved `pause()`/`play()` or muting a player mid-`load()` always takes effect. Consequences: the returned `Future` resolves only once that call actually ran; each operation is capped at 10 s and fails with `TimeoutException` (so one wedged native call can't stall the queue); an operation still queued when `dispose()` runs is dropped and completes as a no-op; `isOperationInProgress` is informational only (check-then-act on it is racy — you don't need it). Do **not** rebuild a per-`playerId` promise chain on top of this.
- **Speed is a setting, transport is `play`/`pause`** — never conflate them. `setSpeed`/`MediaConfig.speed` must not start or stop playback on either platform, and with `autoPlay: false` nothing plays until an explicit `play()`. On iOS this means `AVPlayer.defaultRate` (+ a stored requested speed), *not* `rate`, which is a play command.
- **`MediaFeed` contains controller failures instead of propagating them.** Every fire-and-forget controller call it makes (`_pauseOthers`, autoplay, mute/unmute on visibility change, the `MediaFeedItemState.play`/`pause`/`togglePlayPause`/`toggleMute`/`seekTo` callbacks, which are `VoidCallback`/`ValueChanged` and discard the `Future` by signature) goes through an internal guard: `PlayerDisposedException` is swallowed silently (expected scrolling teardown race), anything else is swallowed and reported via `debugPrint` prefixed `MediaFeed:`. One item's failure never stops the others. These failures therefore do **not** reach a host `runZonedGuarded`/`PlatformDispatcher.onError` reporter. When adding a new fire-and-forget controller call to `MediaFeed`, route it through that guard too.
- **Multiple players**: use distinct `playerId`s (e.g. in a `ListView` with `MediaListPlayer`); events route by `playerId`.
- **Swapping a `MediaPlayerWidget.controller` in place is supported** — do *not* key the widget on `controller.player.playerId`. `didUpdateWidget` compares `oldWidget.controller.player.playerId` with the new one: different → real teardown of the platform view (same path as `dispose()`) + recreate bound to the new player next frame; same → surface kept, only the listener moves (this is what keeps rotation/relayout from churning the surface — which also means the widget tree above the platform view must have the **same shape in every orientation**: `build()` must not add an orientation-dependent wrapper, because with no `GlobalKey` a depth change unmounts the `UiKitView`/`PlatformViewLink` and `_createNativeView()` creates a second native view for the same `playerId` (issue #161; pinned by `media_player_widget_orientation_churn_test.dart`)). The platform-view host is keyed on `playerId`, because `creationParams` (which carry it) are one-shot and never re-sent on update.
- **iOS audio + silent switch**: the plugin sets `AVAudioSession` to `.playback` on `play()`; background audio needs `UIBackgroundModes: audio` in the host `Info.plist`.
- **`expandToFill: true` needs a definite size.** It skips the `AspectRatio` wrapper, so the parent must
  give constraints that are bounded with a non-zero minimum in both axes (`Positioned.fill`,
  `SizedBox.expand`, `Expanded`, a `Scaffold` body). Under loose/zero-minimum constraints (a
  **non-positioned `Stack` child**) or constraints unbounded in an axis (an unbounded `Column`/`ListView`),
  the widget falls back to a size derived from the video aspect ratio (16:9 when unknown; screen width when
  both axes are unbounded) instead of collapsing to `Size(0, 0)`, and reports a debug-only `FlutterError`
  naming the remedy. Prior to that fix this silently produced a black screen with no exception. Use
  `expandToFill: false` (the default) — or an explicit `aspectRatio`, which always wins — when you cannot
  guarantee the constraints.
- **`boxFit`** maps to native video gravity: `contain`→aspect-fit, `cover`→aspect-fill, `fill`→stretch. Changing it at runtime propagates to the native view.
- **Color formats** in `SubtitleConfig` are ARGB ints (e.g. `0xFFFFFFFF`).
- **`toMap()` hands out copies, not live references.** Every collection-valued entry of a
  `toMap()` payload (`DrmConfig.headers`/`.customData`, `MediaItem.httpHeaders`/`.metadata`,
  `SubtitleTrack.metadata`, `CastDevice.capabilities`, `PerformanceMetrics.context`) is copied
  on the way out, so mutating the returned map never mutates the model and two `toMap()` calls
  never share an inner collection. Two limits: the copies are **shallow** (a collection nested
  inside a `Map<String, dynamic>` value is still shared), and the **fields are not copied at
  construction** — these constructors are `const`, so a caller holding the map it passed in can
  still mutate the model through it. A `null` field still serializes as a present key with a
  `null` value, never an empty collection, so the wire shape is unchanged. When adding a new
  collection field to a model, copy it in `toMap()` too.
- **Gesture callbacks come in pairs.** For each of tap / double tap / long press, `MediaPlayerWidget` exposes a bare `VoidCallback` and a position-carrying variant (`onTapDown`, `onDoubleTapDown`, `onLongPressStart`). Both fire when both are supplied (position-carrying first); supplying **either** suppresses the package default (tap→`toggleControls`, double tap→`togglePlayPause`). `details.localPosition` is relative to the widget's own box; `globalPosition` is screen-relative. A callback only runs if no widget in the controls overlay claimed the gesture first — the overlay is always mounted and stacked *above* the detector, so **visibility is not what decides ownership**. Tap and double tap fire identically in both visibility states (the visible built-in overlay re-emits them through `MediaControls.onBackgroundTap`/`onBackgroundTapDown`/`onBackgroundDoubleTap`/`onBackgroundDoubleTapDown`, whose detector spans the same box, so `localPosition` is unchanged); long press is **not** forwarded, so it only fires while the overlay is hidden.

---

## Repo / file map

```
lib/zmedia_player.dart            # PUBLIC API barrel (start here)
lib/src/core/                     # MediaPlayer, MediaController, MediaConfig, exceptions, crash reporter
lib/src/models/                   # MediaItem, PlaybackState, Playlist, DrmConfig, streaming/cast/pip/etc.
lib/src/services/                 # Notification, Cast, Streaming, Cache, Subtitle, Buffering, Network, Analytics
lib/src/widgets/                  # MediaPlayerWidget, controls, menus/, components/, overlays/
lib/src/security/                 # CertificatePinning, SecureStorage, InputValidation
android/src/main/kotlin/com/zionmedianetwork/zmedia_player/   # Kotlin: MediaPlayerManager + per-feature handlers
ios/zmedia_player/Sources/zmedia_player/                      # Swift: MediaPlayerManager + per-feature handlers (SPM layout)
ios/zmedia_player.podspec · ios/zmedia_player/Package.swift   # CocoaPods + SPM
test/                             # Dart tests (core, models, services, widgets, memory, performance, exceptions, security, crash_reporting) — run `flutter test` for the current count
example/                         # Feature-per-page gallery app (verified on a physical iPhone); has its own test/ suite too
docs/                             # api-reference/, implementation/, summary/ + QUICK_START
PLAN.md · CLAUDE.md               # Roadmap · contributor + architecture guide
```

**Native symmetry rule:** native code is decomposed into per-feature handlers mirrored across
Android and iOS (`MediaPlayerManager`, `DrmHandler`, `PipHandler`, `NotificationHandler`,
`BufferingHandler`, `CrashHandler`, `NetworkMonitor`, `SecureStorageHandler`, + the platform view).
Add a native capability → add the same handler on **both** platforms to keep the MethodChannel contract symmetric.
iOS also has one non-handler helper file, `AssetHTTPOptions.swift` (`makeAVURLAsset`): the single
place an `AVURLAsset` is built with `MediaItem.httpHeaders`/cookies, shared by `MediaPlayerManager`
(playback) and `NotificationHandler` (artwork frame extraction). Android needs no counterpart —
its two paths use different APIs (`DefaultHttpDataSource.Factory` vs `MediaMetadataRetriever`),
each taking the header map directly.

---

## If you change code

- **Delegate Flutter/Dart/native work to the `flutter-expert` subagent** (mandatory per `CLAUDE.md`) for anything under `lib/`, `test/`, `example/`, `android/`, `ios/`.
- Run `flutter analyze` (clean) and `flutter test` (keep green — run it for the current count) before proposing changes; if you touched `example/`, also run `cd example && flutter analyze` (clean) and `cd example && flutter test` (24 tests as of this writing) — CI runs both on every push and pull request via the `example-tests` job.
- **Every change ships its documentation in the same change** — any code change under `lib/`, `android/`, `ios/`, or `example/` that alters observable behavior, capability, defaults, or usage, plus every API change, data-contract change, feature addition/removal, example change, and build/platform/dependency change. Update the root `README.md`, this file, every affected file under `docs/`, `CHANGELOG.md` (under `[Unreleased]`), and `example/README.md` where the wiring changed. Only a pure internal refactor with no consumer-visible effect is exempt; when in doubt, treat it as qualifying. See `CLAUDE.md`'s **Required Documentation Updates** for the doc map, the verification greps, and why (a MethodChannel payload change, in particular, is invisible to `flutter analyze` and to the test suite, since every test mocks the channel — documentation is the only place it's recorded).
- **Verify, don't assume**: `grep -rn "<symbol>" README.md AGENTS.md CLAUDE.md docs/ example/` for every identifier you added, renamed, or removed, and fix every stale hit.
- Branch off `main` as `feat/…`/`fix/…`; PR required (no direct push to `main`); commits authored by the repo owner (no `Co-Authored-By` except the release workflow).
- Verify on a real device when touching native paths (DRM, casting, PiP, notifications, layout/rotation).

---

## Current status (honest)

Feature-complete across Dart and native layers; the audit-driven P0–P3 remediation has landed
(DRM wiring, per-`playerId` MethodChannel routing, native certificate pinning, secure storage
without plaintext fallback, `bufferedPosition`, leaked-subscription fixes, HTTPS-for-DRM).
The **Dart layer is extensively tested** (1175 tests as of this writing — run `flutter test`for the live count); **native Kotlin/Swift has no automated unit tests and nothing in CI** (only the manual on-device suite in `example/integration_test/`, see `example/README.md`),
so DRM decryption, casting, and bandwidth metering still warrant **on-device verification** before
production reliance. Core playback, fullscreen, custom controls, quality/subtitles, background audio,
and lock-screen notifications have been verified on a physical iPhone. Media notifications —
display, transport/seek actions, lock-screen rendering, and runtime config changes via
`NotificationService.updateConfig` — have been verified on **both** a physical iPhone and a
physical Android device. Live-stream DVR seek gating
and DVR-window duration reporting (`enableDvr`) have been verified on a physical Android device
(Note 9P) against a live HLS stream; the equivalent iOS wiring has not yet been verified on a
physical device.
