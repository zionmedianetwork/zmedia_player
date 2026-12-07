# Player API

`MediaController` (the reactive facade) and `MediaPlayer` (the engine). Use `MediaController`
for UI; reach `MediaPlayer` via `controller.player` when you need raw streams.

## MediaController

```dart
factory MediaController.create({String? playerId, MediaConfig? config});
```

Creates the controller and its underlying `MediaPlayer`, and calls `initialize()`.

### Operation ordering (serialization queue)

Every `MediaController` method in the tables below is submitted to a per-controller **FIFO
queue** and runs one at a time, in submission order. A call made while another is still in
flight is *queued*, never rejected — so ordinary interleaved input works:

```dart
// No awaits between them: both run, in this order.
controller.pause();
controller.play();

// Muting a player that is still loading is fine — the mute is queued behind the load.
controller.load(item);
controller.setVolume(0.0);
```

Contract:

| | Behaviour |
|---|---|
| Ordering | FIFO by submission. The returned `Future` completes after *this* call has run — so it can resolve later than it used to when other work is in flight. |
| Busy controller | Never an error. There is no "critical vs non-critical" distinction: `setVolume`, `toggleMute`, `setSpeed`, `setSubtitleTrack` and `setSecureSurface` queue like everything else. |
| Failure isolation | A failing operation completes only *its own* `Future` with that error; the queue advances. |
| Head-of-line blocking | Bounded: each operation runs under a 10 s timeout, so a wedged native call fails with `TimeoutException` and the queue advances rather than stalling forever. |
| Lifetime | A `MediaPlayer` lives from `initialize()` until you call `dispose()` (issue #133). There is no idle timeout: a paused player is never reaped, however long it sits (earlier versions disposed non-playing instances after 15 min, after which `play()` did nothing). Conversely an undisposed player is a leak. `attach()`/`detach()` are deprecated no-ops. A command sent to a player native no longer holds throws a `PlaybackException` (`errorCode` e.g. `PLAY_ERROR`) on both platforms. |
| `dispose()` | An operation still *queued* when `dispose()` runs is dropped: its `Future` completes normally as a no-op and the disposed player is never touched — same as calling a method after `dispose()`. An operation already *running* is not cancelled. |
| `release()` | `Future<void> release({Duration timeout = const Duration(seconds: 10)})` — the awaitable `dispose()` (issue #139). Stops first (queued behind any running `load()`, best effort, bounded to half of `timeout`), tears down exactly like `dispose()`, then awaits the native `dispose` for the rest of `timeout`. Use it when you must know the native player is gone — e.g. replacing a still-loading controller with one on the same `playerId` in a recovery loop. Completes normally on success; throws `TimeoutException` if native teardown overran (local teardown is done regardless). Idempotent; `dispose()` after `release()` is a no-op and `release()` after `dispose()` awaits that dispose's native teardown. |
| Dispose while loading | `dispose()`/`release()` while `initialize()` is still awaiting native (or a `load()` is waiting on it) still tears the native player down: it waits up to 5 s for `initialize`, then sends the native `dispose`, and no `load`/`play` is sent after disposal — a command that loses that race throws `PlayerDisposedException`. `dispose()` itself stays synchronous (its async native teardown failures are logged, never unhandled). |
| Not a rate limiter | The queue is unbounded and never drops or collapses work (including repeated `seekTo`s). If you need debouncing — e.g. while dragging a scrub bar — do it in your UI before calling. |

> Before this behaviour existed, a busy controller rejected calls: non-critical ones threw
> `OperationBusyException` and critical ones threw `StateError` after a short wait. Both are
> gone; `OperationBusyException` is deprecated (see [Errors](#errors)). Hosts that built
> their own per-controller promise chain to work around it no longer need one.

### Playback control

| Method | Description |
|---|---|
| `Future<void> load(MediaItem item)` | Hand a single item to the platform. **Completing does not mean it loaded** — see [`load()` completing is not "loaded"](#load-completing-is-not-loaded) |
| `Future<void> setPlaylist(Playlist playlist, {int? startIndex})` | Load (or extend/re-issue) a playlist. Does **not** restart the item at `startIndex` if it is already the loaded, in-progress item — see [Extending a playlist in place](#extending-a-playlist-in-place) |
| `Future<void> play()` / `pause()` / `stop()` | Playback control |
| `Future<void> togglePlayPause()` | Toggle play/pause |
| `Future<void> seekTo(Duration position)` | Seek to a position. Throws `InvalidStateException` for a live item that is not seekable (`isLive && !dvrEnabled` — see [Live Streaming](live-streaming.md)). `position` updates after the seek **even while paused** (issue #134): natives emit one `onPositionChanged` per seek, and for non-live items the requested position (clamped to a known duration) is also applied optimistically once the call returns. For a live DVR item `position` is window-relative and only native's event updates it |
| `Future<void> seekForward([Duration duration])` / `seekBackward([Duration duration])` | Relative seek (default 10s) |
| `Future<void> setVolume(double volume)` | 0.0–1.0 |
| `Future<void> increaseVolume([double amount])` / `decreaseVolume([double amount])` | Step volume |
| `Future<void> toggleMute()` | Mute/unmute |
| `Future<void> setSpeed(double speed)` | 0.25–4.0. A setting, not a transport command — never starts or pauses playback |
| `Future<void> cycleSpeed()` | Cycle preset speeds |

### `load()` completing is not "loaded"

`load()` resolving means the item was **handed to the platform**, not that anything played.
ExoPlayer and AVPlayer accept a media item synchronously and only then fetch the manifest,
negotiate DRM and decode — a 404, a dead CDN, an expired licence or an unsupported codec is
discovered *after* the future has already completed successfully.

What `load()` itself throws is the narrow class of **synchronous** failures: input validation
(`ConfigurationException` — e.g. the HTTPS-for-DRM rule) and a native rejection while building
the media source (`MediaLoadException`/`NetworkException`/`DrmException`).

Observe the real outcome on the streams:

| Outcome | Signal |
|---|---|
| Success | `stateStream` reaching `PlayerState.ready` or `PlayerState.playing` (reliable on both platforms: since #138 iOS no longer reports `ready` for a load that then fails) |
| Failure | `errorStream` emitting, with `currentState.state == PlayerState.error` |
| Neither (accepted, then silence) | The `MediaConfig.loadTimeout` watchdog, below |

```dart
// Correct: await the hand-off, then watch for the outcome.
final sub = player.errorStream.listen(showError);
await player.load(item);   // proves nothing about playback
await player.play();
```

**`PlayerState.error` is terminal** (issue #125). It is held until the next explicit host
command (`load`, `play`, `stop`, `seekTo`, `setPlaylist`, `skipToIndex`) or until native
reports real forward progress (`playing`/`completed`). Previously the quiescent state each
platform emits as a *consequence* of the failure — `idle` on Android, `paused` on iOS, both
arriving right after `onError` — overwrote it, so a failed load was reported identically to a
viewer pause. `errorStream` was always correct; only `PlaybackState.state` lied. Buffer
telemetry (`isBuffering`, `bufferPercentage`) still flows while the error is held.

**`PlayerState.completed` persists** (issue #132). After a natural end the state stays
`completed` (it is no longer overwritten by the `paused` each platform emits as the rate drops
to 0), so `currentState.state == PlayerState.completed` is a reliable Replay signal. It is
released by the next host command (`load`, `play`, `stop`, `seekTo`, `setPlaylist`,
`skipToIndex`) or another native state; `play()` on a completed player seeks to zero and
restarts. Playlist auto-advance and `looping` still work, since both are host commands.

#### Distinguishing a viewer pause from a dead stream

```dart
player.stateStream.listen((state) {
  if (state.state == PlayerState.error) {
    // A real failure — retry or show an error. Never reached before #125
    // for a failed load; it arrived as `paused`/`idle` instead.
    showRetry(state.errorMessage);
  } else if (state.state == PlayerState.paused) {
    // Genuinely paused. `pauseReasonStream` says why, when native knows —
    // see events.md#10-pause-reason-stream-pausereasonstream.
  }
});
```

#### `MediaConfig.loadTimeout` (the load watchdog)

A load that is accepted and then never resolves either way — no `onError`, no
`ready`/`playing` — used to leave the player in `buffering` forever with nothing on any stream.
`MediaConfig.loadTimeout` (a `Duration?`, **default 30 seconds**, `null` disables) bounds that
wait:

```dart
final player = MediaPlayer(
  playerId: 'p',
  config: const MediaConfig(loadTimeout: Duration(seconds: 15)),
);
// Opt out entirely (pre-#125 "wait forever" behaviour):
const MediaConfig(loadTimeout: null);
// Note copyWith needs the explicit flag to clear it:
config.copyWith(clearLoadTimeout: true);
```

On firing it reports a `NetworkException` with `isTimeout: true` on `errorStream` and moves
the state to `PlayerState.error`, indistinguishable to a host from a native failure. It is
**Dart-only**: never serialized into the `config` MethodChannel payload, and no native code
reads it. It is armed by `load()` and cancelled by the first `ready`/`playing`/`completed`/
`error` event, by `pause()`/`stop()`, and by `dispose()`.

Two guards make a false positive unlikely — a false "this stream is dead" is a worse failure
than a late true one. When the timer fires it reports an error only if the player is **still**
`buffering` *and* `PlaybackState.position` has not advanced since the load. A slow-but-
progressing manifest fetch or a long DRM handshake is therefore never killed.

### Playlist navigation

| Method | Description |
|---|---|
| `Future<void> skipToNext()` / `skipToPrevious()` | Move within the playlist |
| `Future<void> skipToIndex(int index)` | Jump to an index. Always (re)loads, including when `index` is the current index — this is how `MediaRepeatMode.single` restarts an item |

### Extending a playlist in place

`setPlaylist` skips reloading the item at `startIndex` when it is already the loaded item
**and** that item is still in progress. Playback (position, play/pause state, speed) is
untouched; `Playlist` contents, `currentIndex`, `mode` and `repeatMode` always refresh.

This makes two previously expensive patterns free:

```dart
// 1. Sliding window — extend the queue as the viewer advances, without
//    restarting the episode being watched. Useful when playback
//    authorisation is scoped per item (e.g. per-episode signed cookies) and
//    pre-authorising the whole playlist is not viable.
await controller.setPlaylist(Playlist(
  id: 'series-1',
  title: 'Series 1',
  items: [current, next, next2],   // was [current, next]
));

// 2. Change mode/repeatMode mid-playback (e.g. toggling shuffle), which
//    requires re-issuing the playlist.
await controller.setPlaylist(playlist.copyWith(mode: PlaybackMode.shuffle));
```

**When it still reloads.** The guard compares the *whole serialized media item* on both
sides of the MethodChannel, not just `id`, so re-issuing an item deliberately still works:

| Change | Reloads? |
|---|---|
| Different `id` at `startIndex` | Yes |
| Same `id`, changed `url` (e.g. re-signed) | Yes |
| Same `id`/`url`, changed `httpHeaders` (refreshed signed cookie / `Authorization`) | Yes |
| Same `id`/`url`, changed `drmConfig` — including a rotated `drmConfig.headers` | Yes |
| Any other differing `MediaItem` field | Yes |
| Nothing loaded yet, or state is stopped / completed / errored | Yes |
| Identical item, currently playing / paused / buffering | **No** |
| Identical item, but the call carries a changed `MediaConfig` | **No** — see below |

A missing `id` is never self-identifying: two items are not "the same item" just because
both lack an `id` — the rest of the item (notably `url`) must still match.

**A changed `MediaConfig` does not force a reload.** `setPlaylist` carries the current
`MediaConfig` snapshot on every call (see [Config snapshot on the load
paths](#config-snapshot-on-the-load-paths)) and native stores it unconditionally — including
when it skips the load — so the next real load uses it. But storing it never by itself
triggers a load: a `setPlaylist` carrying a new config for an unchanged, in-progress item
**stores the config and keeps playing**, by design. Call `updateConfig()` to apply a config
change to live playback immediately, or `load()` to apply it *and* reload.

> `skipToNext`/`skipToPrevious` route through `skipToIndex`, as does playlist auto-advance when
> an item completes.

### Track selection

| Method | Description |
|---|---|
| `Future<void> setQualityTrack(QualityTrack track)` | Manual quality |
| `Future<void> enableAutoQuality()` | Adaptive bitrate |
| `Future<void> setSubtitleTrack(SubtitleTrack? track)` | Select (null to disable) |
| `Future<void> disableSubtitles()` / `cycleSubtitleTrack()` | Subtitle helpers |
| `Future<void> setAudioTrack(AudioTrack track)` | Select audio track |

> Quality, subtitle, and audio tracks are reported by the native player only **after `play()`**.

### Controls visibility

`showControls()`, `hideControls()`, `toggleControls()`, `showControlsTemporarily()`, `forceHideControls()`.

`controlsVisible` is the single source of truth for overlay visibility — the built-in
`MediaControls`, `MaterialMediaControls` and `CupertinoMediaControls` all derive their own fade
from it rather than keeping a private copy. Note that `MediaPlayerWidget` keeps the controls
overlay **mounted and hit-testable regardless of `controlsVisible`** so that gestures declared
inside `customControls` survive an auto-hide; see
[Gesture ownership](advanced-features.md#gesture-ownership).

### `MediaPlayerWidget` gesture callbacks

| Bare | Position-carrying | Details type |
|---|---|---|
| `onTap` | `onTapDown` | `TapDownDetails` |
| `onDoubleTap` | `onDoubleTapDown` | `TapDownDetails` |
| `onLongPress` | `onLongPressStart` | `LongPressStartDetails` |

Both variants may be supplied and both fire (position-carrying first). Supplying **either**
means the host owns that gesture, so the built-in default is suppressed (single tap →
`toggleControls`, double tap → `togglePlayPause`; long press has no default).
`details.localPosition` is relative to the player widget's own box after any `aspectRatio`
sizing — divide by the widget's width, not the screen width.

A callback fires only when no widget in the (always-mounted, topmost) controls overlay claimed
the gesture first. Tap and double tap fire identically whether the overlay is visible or hidden,
`localPosition` included: with the default controls, the visible overlay re-emits them through
`MediaControls.onBackgroundTap` / `onBackgroundTapDown` / `onBackgroundDoubleTap` /
`onBackgroundDoubleTapDown`, whose detector fills the same box. Long press is not forwarded, so
it fires only while the overlay is hidden. `enableBuiltInGestures: false` disables all six.

See [Gesture callbacks](advanced-features.md#gesture-callbacks) for the worked
direction-aware double-tap seek example.

### Picture-in-Picture & casting

| Method | Description |
|---|---|
| `Future<bool> checkPipAvailability()` | Device/OS support check |
| `Future<void> enterPictureInPicture()` / `exitPictureInPicture()` | PiP control |
| `Future<void> startCastDiscovery()` / `stopCastDiscovery()` | Discover devices |
| `Future<void> connectToCastDevice(CastDevice device)` | Connect |
| `Future<void> connectAndLoadMedia(CastDevice device)` | Connect + load current media |
| `Future<void> disconnectFromCastDevice()` | Disconnect |

### Configuration & lifecycle

`Future<void> updateConfig(MediaConfig config)`, `String formatDuration(Duration)`, `void dispose()`, `Future<void> release({Duration timeout})` (awaitable dispose; see the lifetime contract above).

### Security

| Method | Description |
|---|---|
| `Future<void> setSecureSurface(bool enabled)` | Android: hard-blocks capture (`FLAG_SECURE`). iOS: detection only (`UIScreen.isCaptured`) |

### Getters

State: `state`, `isPlaying`, `isPaused`, `isBuffering`, `hasError`, `isReady`, `isInitialized`.
Position: `position`, `duration`, `progress`, `bufferedProgress`, `formattedPosition`,
`formattedDuration`, `formattedRemainingTime`.
Live: `positionBasis` (`PositionBasis.absolute` | `.liveWindow` — which timeline `position` is
measured against), `liveEdgeOffset` (`Duration?`, distance behind the live edge; `null` for
VOD), `isAtLiveEdge` (within `PlaybackState.defaultLiveEdgeTolerance`, 15s; always `false` for
VOD), `publishedLiveEdgeOffset` (`Duration?`, signed distance from the *published* live edge,
comparable across platforms; `null` when unknowable; issue #120). See [Live Streaming](live-streaming.md#stall-watchdog-for-live-streams) — do **not** build
a stall detector on `position` for a live stream. **Android and iOS measure `liveEdgeOffset`
differently and the values are not comparable** — see
[Platform divergence](live-streaming.md#platform-divergence-this-value-measures-different-things);
on iOS, `isAtLiveEdge` is effectively always `true` during live playback. `liveEdgeOffset` is
also **not a sufficient stall signal on its own**: on iOS it is emitted only from
`AVPlayer.addPeriodicTimeObserver`, which stops firing during a hard stall, so the value
freezes rather than growing. Pair it with an event-staleness check on
`MediaPlayer.positionStream` — see
[Stall watchdog for live streams](live-streaming.md#stall-watchdog-for-live-streams).
Audio: `volume`, `isMuted`, `speed`.
Content: `currentItem`, `currentPlaylist`, `hasNext`, `hasPrevious`.
Tracks: `qualityTracks`, `selectedQualityTrack`, `subtitleTracks`, `selectedSubtitleTrack`,
`audioTracks`, `selectedAudioTrack`.
PiP/Cast: `pipStatus`, `isPipAvailable`, `isInPipMode`, `castStatus`, `isCastAvailable`, `isCasting`.
Errors: `error` (most recently observed `MediaPlayerException`, or `null`), `errorStream`,
`hasError` (`state == PlayerState.error`). Note that as of issue #125 a held error is cleared
by real forward progress or an explicit host command, **not** by any state event — a
post-failure `buffering` is not recovery.
Other: `controlsVisible`, `isOperationInProgress` (**informational only** — `true` while an
operation is *running*; it does not mean the queue is empty, and you never need to check it
before issuing a call, which was always racy), `playerId`, `player` (the `MediaPlayer`),
`screenCaptureStream` (see [Advanced Features](advanced-features.md#screen-capture-protection)).

`resetOperationState()` is retained for source compatibility and only clears the
`isOperationInProgress` flag; nothing gates on it, and a failed or timed-out operation can no
longer leave the controller stuck.

`MediaController` extends `ChangeNotifier`, so `AnimatedBuilder(animation: controller)` rebuilds on any change.

## MediaPlayer

```dart
factory MediaPlayer({String? playerId, MediaConfig? config});
```

One instance per `playerId` (registry-backed). Call `await initialize()` before `load()` if
you construct it directly. Native events are routed to the correct instance by `playerId`.

### Crash reporting (static)

```dart
MediaPlayer.enableCrashReporting(myCrashReporter);
MediaPlayer.disableCrashReporting();
```

### Methods

Playback: `initialize`, `load`, `setPlaylist`, `play`, `pause`, `stop`, `seekTo`, `setVolume`,
`setSpeed`, `setMuted`, `setBoxFit`. Tracks: `setQualityTrack`, `enableAutoQuality`,
`setSubtitleTrack`, `setAudioTrack`. Playlist: `skipToNext`, `skipToPrevious`, `skipToIndex`.
`setPlaylist` has the same "don't restart the item already playing" behaviour here as on
`MediaController` — see [Extending a playlist in place](#extending-a-playlist-in-place). When
the reload is skipped it also skips its own reset: the cached quality/audio/subtitle track
lists are kept, no `PlayerState.buffering` transition is emitted, and no `setSpeed(1.0)` reset
is sent.
PiP: `checkPipAvailability`, `enterPictureInPicture`, `exitPictureInPicture`. Cast:
`startCastDiscovery`, `stopCastDiscovery`, `connectToCastDevice`, `loadMediaOnCastDevice`,
`disconnectFromCastDevice`. Security: `setSecureSurface`. Config/lifecycle: `updateConfig`,
`dispose` (waits for an in-flight `initialize`, then sends the native `dispose`; every other
command throws `PlayerDisposedException` once disposed — issue #139).

#### Config snapshot on the load paths

Every method that makes native load a media item sends the current `MediaConfig` under a
`config` key, serialized exactly as `initialize`/`updateConfig` serialize it:

| MethodChannel call | Payload |
|---|---|
| `load` | `{playerId, mediaItem, config}` |
| `setPlaylist` | `{playerId, playlist, startIndex, config}` |
| `skipToIndex` | `{playerId, index, config}` |

Because the snapshot travels on **every** such call, rebuilding a `MediaConfig` (e.g. flipping
`hlsConfig.enableDvr`) and loading again is honored immediately — for playlist-driven items
too — with no separate `updateConfig()` call. Native replaces its stored config from the
snapshot *before* any config-dependent work, but deliberately does not re-apply
volume/speed/mute from it (that would undo an in-progress runtime `setMuted()`); use
`updateConfig()` when you want those applied. The key is optional on the native side: a native
build that predates it ignores it and keeps its stored config, exactly as before.

Per-item `httpHeaders` and `drmConfig` are unaffected — they live on `MediaItem`, so per-item
auth has always worked on the playlist path. (`MediaItem.httpHeaders` is the only wired header
path, and **all** of its entries are sent on both platforms; `MediaConfig.httpHeaders` is
deprecated and inert — see [models.md](models.md#mediaconfig).)

One nuance on the `setPlaylist` path: "honored immediately" means "on the next *load*". When
`setPlaylist` skips its load because the item at `startIndex` is unchanged and in progress
(see [Extending a playlist in place](#extending-a-playlist-in-place)), the new snapshot is
still stored, but the item keeps playing under the config it was loaded with. Re-issuing a
playlist is therefore not a way to apply a config change now — `updateConfig()` is, and
`load()` applies it *and* reloads.

### Streams

`stateStream`, `positionStream`, `durationStream`, `volumeStream`, `speedStream`,
`subtitleTracksStream`, `qualityTracksStream`, `audioTracksStream`, `bandwidthStream` (bps),
`bufferHealthStream`, `pipStatusStream`, `pipActionStream` (carries `PipActionEvent` — a tap on
a custom `PipConfig.actions` entry, Android only), `castStatusStream`, `castDevicesStream`,
`drmSessionStream`, `errorStream` (typed `MediaPlayerException`s — the primary failure signal;
see [`load()` completing is not "loaded"](#load-completing-is-not-loaded)), `pauseReasonStream`
(`PlayerPauseReason` — why a pause happened, when native attributes it; see
[Events](events.md#10-pause-reason-stream-pausereasonstream)), `screenCaptureStream`,
`notificationActionEventStream` (carries `NotificationActionEvent`, including scrub-bar
position; prefer this over the deprecated `Stream<String> notificationActionStream`). See
[Events & Streams](events.md).

### Getters

`playerId`, `config`, `currentItem`, `currentPlaylist`, `currentState`, `isPlaying`,
`isInitialized`, `isDisposed`, `isLive`, `dvrEnabled` (whether DVR is enabled for the current
live item, derived from whichever `HlsConfig`/`DashConfig` matched its
`MediaItem.resolvedStreamingFormat` at `load()` time — its explicit `MediaItem.streamingFormat`
if set, else path-based URL inference; see
[Live Streaming](live-streaming.md#choosing-which-streaming-config-applies-streamingformat)),
`isSeekable` (`false` only when `isLive && !dvrEnabled`), `liveEdgeOffset`,
`isAtLiveEdge`, `positionBasis`, `currentBandwidth`, `networkQuality`,
`bufferStatistics`, `lastBufferHealth`, the track lists/selections, and the PiP/cast status
getters mirrored on the controller. `config` reflects the live `MediaConfig`, including
`loadTimeout` (see [the load watchdog](#mediaconfigloadtimeout-the-load-watchdog)).

The three live-edge getters are native-sourced and delivered on the existing `onPositionChanged`
event (see [Events](events.md#onpositionchanged)):

| Getter | Type | Value |
|---|---|---|
| `liveEdgeOffset` | `Duration?` | Distance behind the live edge. `null` for VOD and while the platform cannot answer. Reported for live streams with **and without** `enableDvr`. Android: `Player.getCurrentLiveOffset()`, sanity-checked against the live window's own duration and falling back to a bounded computation when a manifest's time anchor disagrees with its segment timeline (see [Manifest time-anchor defect](live-streaming.md#manifest-time-anchor-defect-liveedgeoffset-and-livelatency)) — commonly 15-30s during healthy playback. iOS: end of `AVPlayerItem.seekableTimeRanges.last` minus `currentTime()`, bounded by construction — which also means it reads under a second during live playback, by construction, not because the stream is closer to the edge. **These are different quantities and not comparable across platforms** — see [Platform divergence](live-streaming.md#platform-divergence-this-value-measures-different-things). |
| `publishedLiveEdgeOffset` | `Duration?` | Signed distance from the *published* live edge, comparable across platforms (issue #120); `null` when unknowable. Android: `getCurrentLiveOffset()` behind the #109 guard. iOS: configured/recommended offset plus seekable-end gap (model-derived, pending on-device validation). Use it for latency readouts; keep `liveEdgeOffset` for stall detection. `currentState.isAtPublishedLiveEdgeWithin(tolerance)` tests it. See [live-streaming.md](live-streaming.md#publishedliveedgeoffset-comparable-across-platforms) |
| `isAtLiveEdge` | `bool` | `liveEdgeOffset <= PlaybackState.defaultLiveEdgeTolerance` (15s). `false` whenever the offset is `null`. Use `currentState.isAtLiveEdgeWithin(tolerance)` for a different threshold. **Effectively always `true` on iOS** during live playback, for the reason above; Android-meaningful. Do not use it to gate a stall watchdog — see [Stall watchdog for live streams](live-streaming.md#stall-watchdog-for-live-streams), whose implementation deliberately does not consult it. |
| `positionBasis` | `PositionBasis` | Which timeline `currentState.position` is on. `liveWindow` means a **constant `position` is not a stall** — see [Live Streaming](live-streaming.md#knowing-which-timeline-position-is-on). |

## Errors

All player errors are subclasses of the sealed `MediaPlayerException`:
`MediaLoadException`, `NetworkException`, `DrmException`, `PlaybackException`,
`InvalidStateException`, `PlayerDisposedException`, `ConfigurationException`,
`PlatformOperationException`, `ProtocolMismatchException`, and the deprecated
`OperationBusyException`. Errors also surface via
`PlaybackState.state == PlayerState.error` with `errorMessage`, and as typed exceptions on
`errorStream`/`error` (above).

**The default error UI never shows raw platform text** (issue #135). `MediaPlayerWidget`
renders `ErrorOverlay` when the state is `error`, feeding it `MediaController.error` (the typed
exception, so the network / DRM / playback / HTTP category wording actually applies) and only
falling back to `errorMessage` if no typed error has arrived. Anything the overlay cannot map to
a category — an unmatched `String`, an arbitrary object — renders
`ErrorOverlay.genericMessage` ("Something went wrong playing this video. Please try again.");
the raw text goes to `debugPrint` in debug builds only. An HTTP 403 (a string containing
`403`/`unauthorized`, or `MediaLoadException.statusCode == 403`) renders
`ErrorOverlay.retryableAccessMessage`, because on signed CDN URLs a 403 is nearly always an
expired credential that a retry fixes. `ErrorOverlay.showErrorCode` (the developer-facing
"Error Code:" chip: DRM/playback code or `HTTP <status>`) defaults to `false`, and
`MediaPlayerWidget` no longer forces it on; hosts that want it build their own
`ErrorOverlay(showErrorCode: true, ...)` via `errorWidget:`.

**`errorStream` is the primary surface, not a supplement.** Most real playback failures are
detected asynchronously, after the method call that triggered them has already returned
successfully — see [`load()` completing is not "loaded"](#load-completing-is-not-loaded).
`NetworkException.isTimeout` is `true` for a `MediaConfig.loadTimeout` watchdog failure and for
nothing else this package synthesizes.

`MediaController` methods can additionally complete with a `TimeoutException` (not a
`MediaPlayerException`) when a native call exceeds the 10 s per-operation timeout — see
[Operation ordering](#operation-ordering-serialization-queue).

> **Deprecated: `OperationBusyException`.** Nothing in this package throws it any more —
> `MediaController` queues operations instead of rejecting them, so busy-retry handling in
> consumer code is dead as a rejection path and can be removed. The class is kept (not
> deleted) only because `MediaPlayerException` is `sealed`, so exhaustive `switch`es over the
> hierarchy must keep an arm for it. It will be removed in a future major release.

## Feeds and pooled playback

For a scrolling feed that must bound how many native decoder sessions stay alive at once, see
`MediaFeed` and `MediaPlayerPool` in [Advanced Features](advanced-features.md#media-feed) —
they own a small pool of `MediaController`s internally rather than taking one per row from the
host, which is what `MediaListPlayer` does.
