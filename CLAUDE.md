# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.
a step by step roadmap is available in PLAN.md. Always follow this file for implementation guidance

## Required Agent: flutter-expert

**ALWAYS delegate Flutter/Dart implementation work in this repository to the `flutter-expert` subagent** (via the Agent tool with `subagent_type: "flutter-expert"`). This is mandatory, not optional.

Applies to any task touching `lib/`, `test/`, `example/`, widgets, controllers, services, models, state management, or the native plugin layer (`android/`, `ios/`) — i.e. writing, editing, refactoring, debugging, or reviewing code. Pass the full task context (relevant files, the PLAN.md task, and the UI/UX spec section below) to the agent so it has what it needs.

Narrow exceptions where you may act directly without the agent: pure documentation edits (e.g. this file, `docs/`, `README.md`), git/branch/release operations, and answering questions that require no code changes.

## Required Documentation Updates

Documentation drift — docs describing a capability that does not exist, or omitting one that
does — is this project's recurring defect (see the audit that produced this branch's changes:
28 config fields across `HlsConfig`/`DashConfig`/etc. were declared, exported, and documented,
but reached nothing). This is not optional cleanup; it is part of finishing the change.

**Every code change ships with its documentation update in the same change.** A change is not
complete — not committable, not PR-ready — while the docs still describe the previous behavior.
Treat the doc update as part of the implementation, not as follow-up work.

### What triggers a documentation update

Any of the following, in any combination:

- **Any code change** under `lib/`, `android/`, `ios/`, or `example/` that alters observable
  behavior, capability, defaults, or usage. (Pure internal refactors that change nothing a
  consumer can see — renaming a private variable, extracting a private helper — do not trigger
  an update; if you have to argue the point, it triggers one.)
- **API change** — a public class/method/field in `lib/zmedia_player.dart`'s export surface is
  added, removed, renamed, or its behavior changes (e.g. a getter that used to always succeed
  now throws), including changes to defaults, nullability, or thrown exception types.
- **Data-contract change** — the shape of a `MethodChannel` payload changes in either direction
  (a new/removed/renamed key in a `load`/`initialize`/`updateConfig`/event-callback map, a new
  native→Dart event). **This is the easiest to miss**: `flutter analyze` cannot see it (it is a
  `Map<String, dynamic>` on both sides of the channel), and the test suite cannot catch it
  either, since every test mocks the channel rather than exercising the real native
  implementation — a payload key that native silently ignores, or a Dart field that never gets
  serialized, produces zero analyzer errors and zero failing tests. Documentation is the only
  place this class of defect is ever recorded, which is exactly how `HlsConfig`/`DashConfig`
  went unwired for as long as they did.
- **Feature addition or removal** — a config field starts (or stops) reaching a real native API,
  a field is deleted because nothing ever read it, or a field is deprecated in favor of another.
- **Example app change** — a new demo screen, a changed setup/wiring pattern, a new or removed
  dependency, permission, or platform configuration in `example/`. The example is documentation:
  code snippets in `README.md` and `docs/` must stay consistent with what `example/lib` actually
  does, and `example/README.md` must list every screen the app now has.
- **Build, platform, or dependency change** — min SDK/deployment target, `pubspec.yaml`
  dependencies, Gradle/CocoaPods/SPM config, required permissions or `Info.plist` keys.
- **UI/UX change** — controls layout, theming, or behavior that diverges from, or extends, the
  spec in [UI/UX Design Specifications](#uiux-design-specifications) below. Update that spec
  section — it is the authority. (The screenshots it was written against, under
  `docs/images/screenshots/`, are not in the repository; update those too if they are restored.)

When in doubt about whether a change qualifies, treat it as qualifying.

### What MUST be updated

In the same commit/PR as the code:

- the root `README.md` — feature list, quick-start snippets, capability tables (the release
  and tests badges are self-updating; never hand-edit them)
- `AGENTS.md`
- every affected file under `docs/` — see the map below
- `CHANGELOG.md` (under `[Unreleased]`, in the appropriate Keep-a-Changelog category —
  `BREAKING`/`Deprecated`/`Fixed`/`Changed`/`Added`)
- `example/README.md` and the affected `example/lib` code, when the change alters how a
  consumer wires the player up
- `CLAUDE.md` itself, when the change invalidates something it states (component map, gotchas,
  platform notes, MethodChannel protocol list)
- `PLAN.md` — per [Tasks and Plan](#tasks-and-plan) below

### Where to look under `docs/`

| Change touches | Update at minimum |
|---|---|
| Public API surface (`lib/zmedia_player.dart`) | `docs/api-reference/player-api.md`, `docs/api-reference/models.md` |
| Config/value models (`HlsConfig`, `DashConfig`, `MediaConfig`, …) | `docs/api-reference/models.md`, `docs/api-reference/advanced-features.md` |
| DRM (`DrmHandler`, `DrmConfig`) | `docs/api-reference/drm.md`, `docs/implementation/security.md` |
| Live/DVR behavior | `docs/api-reference/live-streaming.md` |
| Streams/events, MethodChannel events | `docs/api-reference/events.md` |
| Casting / AirPlay | `docs/api-reference/airplay.md`, `docs/api-reference/advanced-features.md` |
| Setup, install, first-run | `docs/QUICK_START.md`, `docs/api-reference/getting-started.md`, root `README.md` |
| Security layer (`lib/src/security/`) | `docs/implementation/security.md` |
| Tests added/removed, coverage claims | `docs/implementation/testing.md`, `docs/summary/test-coverage.md` |
| Feature added/removed/completed | `docs/summary/features.md`, `docs/summary/phases.md`, `docs/summary/production-readiness.md` |

This map is a floor, not a ceiling: grep the docs tree for the symbol you changed and fix every
hit.

### How to verify (do this, don't assume)

1. `grep -rn "<symbol-or-field-name>" README.md AGENTS.md CLAUDE.md docs/ example/` for every
   identifier you added, renamed, or deleted — fix every stale hit, and add the identifier to
   the docs that should mention it but don't.
2. For a removal, confirm zero remaining references outside `CHANGELOG.md` history entries.
3. Verify every doc claim you write against the code you just changed — do not describe a
   capability you have not confirmed by reading the native implementation (Kotlin *and* Swift),
   and do not leave a stale claim (e.g. "not yet wired", a removed field, an inert default)
   after the underlying code has moved on.
4. Check that code snippets you touched still compile against the current API — mirror them from
   `example/lib` where possible rather than hand-writing them.
5. State in the PR description which docs you updated and why the untouched ones were unaffected.

## Project Overview

ZMedia Player is a comprehensive Flutter media player package with advanced features for video and audio playback across Android and iOS platforms. It provides enterprise-grade capabilities including DRM support, adaptive streaming (HLS/DASH), Picture-in-Picture, casting (Chromecast/AirPlay), and live streaming.

**Version:** see `pubspec.yaml` (the release workflow updates it there and in
`ios/zmedia_player.podspec` only, so a version hardcoded here would go stale at the next release)
**Flutter SDK:** >=3.19.0
**Dart SDK:** >=3.0.0 <4.0.0

## Development Commands

### Testing

```bash
# Run all tests
flutter test

# Run specific test file
flutter test test/core/media_controller_test.dart

# Run tests with coverage
flutter test --coverage

# Run performance tests
flutter test test/performance/

# Run memory leak tests
flutter test test/memory/

# Run crash reporting tests
flutter test test/crash_reporting/
```

### Building
```bash
# Get dependencies
flutter pub get

# Run example app
cd example && flutter run

# Build example app for Android
cd example && flutter build apk

# Build example app for iOS
cd example && flutter build ios

# Analyze code
flutter analyze

# Format code
dart format lib/ test/
```

### Plugin Development
```bash
# Clean build artifacts
flutter clean

# Build plugin
flutter pub get && flutter analyze

# Test on specific platform
cd example && flutter run -d <device-id>
```

### Pre-commit Hooks

This project uses pre-commit hooks to automatically format code, run analysis, and perform checks before committing.

```bash
# Install pre-commit (one-time setup)
pip install pre-commit

# Install the git hooks
pre-commit install

# Run hooks manually on all files
pre-commit run --all-files

# Run hooks on staged files only
pre-commit run

# Skip hooks (not recommended, use only when necessary)
git commit --no-verify -m "message"
```

**Hooks included:**
- Dart code formatting (`dart format`)
- Flutter static analysis (`flutter analyze`)
- Trailing whitespace removal
- End of file fixes
- YAML syntax validation
- Large file detection
- Merge conflict detection
- Debug statement detection (prevents `print()` statements)

**Note:** The hooks will automatically format your Dart code before each commit, ensuring consistency with CI requirements.

## Architecture Overview

### High-Level Structure

The package follows **clean architecture** with clear separation between Flutter/Dart layer and native platform implementations:

```
┌─────────────────────────────────────────────────┐
│           Flutter/Dart Layer                    │
│  ┌──────────────┐  ┌──────────────────────┐    │
│  │ Controllers  │  │  Widgets             │    │
│  │ (Facade)     │  │  (UI Components)     │    │
│  └──────┬───────┘  └──────────────────────┘    │
│         │                                        │
│  ┌──────▼──────────────────────────────────┐   │
│  │   MediaPlayer (Core)                    │   │
│  │   - State Management                    │   │
│  │   - MethodChannel Communication         │   │
│  └──────┬──────────────────────────────────┘   │
└─────────┼──────────────────────────────────────┘
          │ MethodChannel
┌─────────▼──────────────────────────────────────┐
│         Native Platform Layer                   │
│  ┌─────────────────┐  ┌─────────────────────┐  │
│  │ Android (Kotlin)│  │  iOS (Swift)        │  │
│  │ - ExoPlayer     │  │  - AVPlayer         │  │
│  │ - Widevine DRM  │  │  - FairPlay DRM     │  │
│  │ - Chromecast    │  │  - AirPlay          │  │
│  └─────────────────┘  └─────────────────────┘  │
└─────────────────────────────────────────────────┘
```

### Core Components

#### 1. MediaPlayer (`lib/src/core/media_player.dart`)
- **Primary interface** for all media operations
- Manages MethodChannel communication with native platforms
- Handles state management via broadcast streams
- Singleton per playerId pattern (multiple instances supported)
- Includes crash reporting integration

**Key responsibilities:**
- Load/play/pause/seek operations
- Playlist management
- Quality/subtitle/audio track selection
- DRM session handling
- PiP and casting coordination
- Bandwidth monitoring

#### 2. MediaController (`lib/src/core/media_controller.dart`)
- **Simplified facade** over MediaPlayer
- Follows Observer pattern (extends ChangeNotifier)
- Auto-hiding controls logic
- Prevents race conditions with operation locks
- Throttles position updates (500ms minimum interval)

**Use MediaController when:** Building UI components that need reactive state updates
**Use MediaPlayer when:** Need direct access to advanced features or custom integration

#### 3. Native Platform Managers

**Android:** `MediaPlayerManager.kt`
- AndroidX Media3 (ExoPlayer) implementation
- Handles Widevine DRM
- Manages HLS/DASH adaptive streaming
- Chromecast integration via CastHandler

**iOS:** `MediaPlayerManager.swift`
- AVPlayer-based implementation
- Handles FairPlay DRM
- Manages HLS streaming
- AirPlay integration via AirPlayHandler

Both managers follow identical interface patterns defined by the MethodChannel protocol.

**Native code is decomposed into per-feature handlers** (mirrored across `android/src/main/kotlin/com/zionmedianetwork/zmedia_player/` and `ios/zmedia_player/Sources/zmedia_player/`): `MediaPlayerManager`, `DrmHandler`, `PipHandler`, `NotificationHandler`, `BufferingHandler`, `CrashHandler`, `NetworkMonitor`, `SecureStorageHandler`, plus the platform view (`MediaPlayerView`/`MediaPlayerViewFactory`). Android tracks each player's live host views in `PlayerViewTracker` (newest = active; when the active host is disposed the newest survivor is re-attached, like iOS `activateTopmostView()`; issue #162; JVM unit test in `android/src/test/kotlin`). iOS additionally has
`AssetHTTPOptions.swift`, a headers/cookies `AVURLAsset` builder (`makeAVURLAsset`) shared by
`MediaPlayerManager`'s playback path and `NotificationHandler`'s artwork frame extraction, so
the two cannot drift on how `MediaItem.httpHeaders` is applied. Casting/AirPlay handlers are platform-specific (`CastHandler`/`CastOptionsProvider` on Android; `AirPlayHandler`/`AirPlayButtonFactory` on iOS). The plugin entry points are `ZMediaPlayerPlugin.kt` / `ZMediaPlayerPlugin.swift`. When adding a native capability, add the same handler on both platforms to keep the MethodChannel contract symmetric.

### Public API Surface

`lib/zmedia_player.dart` is the single barrel file that defines the package's public API — **everything a consumer can use is exported here**. When adding a new public class, export it from this file; anything not exported is internal. The file is organized by the PLAN.md phase that introduced each piece (Core, Models, Services, Widgets, Security), which is the fastest map of what exists.

### Data Flow Patterns

#### Playback State Flow
```
User Action → MediaController → MediaPlayer → MethodChannel
                                              ↓
                                    Native Platform
                                              ↓
                                    Event Callbacks
                                              ↓
                        StreamController.broadcast()
                                              ↓
                        UI Updates via Stream Listeners
```

#### DRM License Acquisition
```
MediaItem(drmConfig) → MediaPlayer.load()
                              ↓
              Native Platform (DrmHandler)
                              ↓
         License Server Request (with auth headers)
                              ↓
         DRM Session State → drmSessionStream
```

### Services Layer

**StreamingService** (`lib/src/services/streaming_service.dart`)
- Bandwidth estimation algorithms
- Automatic quality selection based on network conditions
- Quality switch threshold management (default 0.8)

**CacheService** (`lib/src/services/cache_service.dart`)
- Progressive download with progress tracking
- Cache size management (configurable max size)
- Expiration policies (configurable duration)

**SubtitleService** (`lib/src/services/subtitle_service.dart`)
- SRT/WebVTT/ASS/SSA parsing
- Subtitle rendering with customizable styling
- Multi-language subtitle track management

**NotificationService** (`lib/src/services/notification_service.dart`)
- Media playback notifications (Android/iOS)
- Notification actions (play/pause/next/previous)
- Action stream for UI integration

**CastService** (`lib/src/services/cast_service.dart`)
- Device discovery (Chromecast/AirPlay)
- Connection management
- Media session control on cast devices

**BufferingService** (`lib/src/services/buffering_service.dart`)
- Buffer health tracking (`BufferHealth`) and adaptive buffering config (`BufferingConfig`)
- Drives the buffering indicators/badges in the UI layer

**NetworkResilienceService** (`lib/src/services/network_resilience_service.dart`)
- Network status monitoring (`NetworkStatus`) and reconnection/retry logic
- Backed natively by `NetworkMonitor` on each platform (`ConnectivityManager.NetworkCallback` on
  Android, `NWPathMonitor` on iOS), owned by `ZMediaPlayerPlugin` as a single plugin-lifetime
  instance and pushed to Dart via the `onNetworkStatusChanged` MethodChannel event. `MediaPlayer`
  owns a live `NetworkResilienceService` per player instance, feeds it from that event, and
  exposes it via `MediaPlayer.networkStatus` / `.networkStatusStream` / `.networkChangeStream` /
  `.networkResilienceService` — so it is reachable from the normal `MediaPlayer`/`MediaController`
  path, not just constructible standalone.

**AnalyticsService** (`lib/src/services/analytics_service.dart`)
- Playback analytics/QoE metrics (`AnalyticsMetrics`): startup time, rebuffering, bitrate

### Security Layer (`lib/src/security/`)

A separate exported module — not to be confused with `CrashReporter` in core:
- **CertificatePinning** (`certificate_pinning.dart`) — pins TLS certs for license/media endpoints
- **SecureStorage** (`secure_storage.dart`) — Dart wrapper over native `SecureStorageHandler` (Keychain/Keystore) for DRM tokens and credentials
- **InputValidation** (`input_validation.dart`) — validates/sanitizes URLs and config before they reach native code (enforces the HTTPS-for-DRM rule)

## Key Patterns and Conventions

### Instance Management
- **MediaPlayer uses factory pattern with instance registry**
- Each playerId gets a unique instance stored in `_instances` map
- **There is no time-based reaper on any layer** (issue #133). Dart, Android and iOS each used to
  dispose any non-playing instance idle for 15 min, which reaped a paused on-screen player and
  broke Play (silent no-op on Android, `playerNotFound` on iOS, no event either way). An
  instance now lives from `initialize` until the host calls `dispose()`
  (`MediaPlayer.dispose`/`MediaController.dispose`) or the plugin detaches from the engine
  (`shutdown()`). `MediaPlayer.attach()`/`detach()` are deprecated no-ops.
- Always dispose controllers — with the reaper gone, an undisposed player is a real leak
  (Dart registry entry + native ExoPlayer/AVPlayer)
- `MediaController.dispose()` is synchronous (a `State.dispose()` cannot await). When the caller
  must know the native player is gone -- e.g. replacing a still-loading controller on the same
  `playerId` -- `await controller.release()` instead (issue #139; gotcha 24)

### Error Handling
- Custom exceptions in `lib/src/core/exceptions.dart`
- Platform-specific error mapping (PlatformException → MediaPlayerException)
- CrashReporter integration for production error tracking
- Error state propagated via PlaybackState.state = PlayerState.error, which is **terminal**
  until a host command or real forward progress (issue #125 — see gotcha 16)

### State Management
- **All state is broadcast via StreamControllers**
- Streams are broadcast type to allow multiple listeners
- Position updates throttled to prevent excessive notifications
- State transitions follow defined lifecycle: idle → loading → playing/paused → completed/error

### Native Communication Protocol

**MethodChannel calls (Dart → Native):**
- `initialize`: Setup player instance
- `load`: Load media with configuration
- `play/pause/stop`: Playback control
- `seekTo`: Position seeking
- `setQualityTrack`: Manual quality selection
- `enterPictureInPicture`: PiP mode activation
- `setDrmConfig`: DRM configuration

**Event callbacks (Native → Dart):** (payload shapes documented in
`docs/api-reference/events.md`'s "Native Event Payloads" section)
- `onStateChanged`: State transitions. Payload `{playerId, state, isBuffering,
  bufferPercentage, pauseReason?}`. **Both natives suppress this event entirely while the
  player sits in a reported error** (issue #125 — `playerError != null` on Android,
  `currentItem?.status == .failed` on iOS); see gotcha 16. **Both also suppress the plain
  `paused` that follows a natural end** (issue #132 — `playbackState == STATE_ENDED` on
  Android, `currentItemPlayedToEnd` on iOS) so `completed` persists; see gotcha 20. **`ready`
  means only "loaded, not yet started"**: Android reports `paused` (no `pauseReason`) for a
  `STATE_READY` with `playWhenReady == false` once the item has started (issue #137); see
  gotcha 22. **`ready`/`playing` are a reliable success signal on both platforms** (issue
  #138): iOS emits `ready` only from `AVPlayerItem.status == .readyToPlay`, never from the
  player-level `AVPlayer.status`, so a failing load goes `buffering` -> `onError` with no
  `ready` in between; see gotcha 23
- `onPositionChanged`: Playback position updates (plus `liveEdgeOffset`/`positionBasis`).
  Periodic while playing (Android: also while stalled-but-intending-to-play; silent while
  paused), **plus exactly one one-off emit after every seek regardless of play state**
  (issue #134: Android `onPositionDiscontinuity` for `SEEK`/`SEEK_ADJUSTMENT`, iOS
  `seek(to:completionHandler:)` completion via `emitPositionSnapshot`), so a scrubber moves
  on a paused seek. `MediaPlayer.seekTo` also applies the requested position optimistically
  for non-live items (skipped if native already reported one during the call);
  `MediaController.seekTo` reopens its position throttle so the report is not dropped.
  Guarded by `test/native_contract/paused_seek_position_test.dart`
- `onDurationChanged`: Media duration
- `onQualityTracksChanged` / `onSubtitleTracksChanged` / `onAudioTracksChanged`: track lists
- `onDrmSessionUpdate`: DRM session state
- `onBandwidthChanged`: Network bandwidth estimation
- `onNetworkStatusChanged`: OS-level connectivity (see `NetworkMonitor` on each platform)
- `onError`: Typed failure. Payload `{playerId, error, category?, nativeErrorCode?,
  httpStatusCode?}`. **The primary path for real playback failures** — they are detected
  asynchronously, after the `load`/`play` call has already returned successfully
- `onPipStatusChanged` / `onPipAction` / `onCastStatusChanged` / `onCastDevicesChanged` /
  `onNotificationAction` / `onScreenCaptureChanged` / `onBufferHealthUpdate`

## Testing Strategy

### Test Organization
- **Unit tests:** `test/core/`, `test/models/`, `test/services/`
- **Performance tests:** `test/performance/` (with specific targets)
- **Memory tests:** `test/memory/` (leak detection)
- **Example app tests:** `example/test/` — its own automated suite (widget/layout
  regressions and wired-behavior end-to-end checks against real page composition), run via
  `cd example && flutter test`; also used for manual testing (`cd example && flutter run`)
- **On-device integration suite:** `example/integration_test/` — runs the real native code on
  a physical device (`cd example && flutter test integration_test -d <device-id>`) and asserts
  on *raw* native events via `raw_channel_spy.dart`, so Dart-side latches/optimistic updates
  cannot mask a native regression (the mocked-channel suites cannot see that class of defect).
  Checks A-D, F for #132-#137 and G for #139 (dispose/replace while a load is in flight); check E (21-minute idle, #133) is opt-in via
  `--dart-define=ZMP_LONG_IDLE=true`. Needs a device + network; **not run in CI** and excluded
  from `example/test/`. Update it when changing native state/seek/lifecycle/error behavior

### Mock Strategy
- Use mocks for native platform communication in unit tests
- Memory leak tests use actual StreamController/Timer to verify cleanup
- Performance tests have specific latency targets (e.g., <100ms for DRM init)

### Test Coverage
- Run `flutter test` for the current pass count (the suite has grown well past the
  original 113 as audit-remediation work added regression coverage)
- Coverage is strongest in the Dart layer: state management, playlist logic, DRM/
  config models, MethodChannel event routing, subtitle parsing, retry/backoff, and
  value-model equality
- **Gaps:** native Android/Kotlin and iOS/Swift code has no automated *unit* tests, and the
  only native-behavior coverage is the manual on-device `example/integration_test/` suite
  (not in CI); several native features (DRM decryption, certificate pinning, casting,
  bandwidth metering) are implemented but still require on-device verification
- Performance benchmarks included for critical paths

## Important Implementation Details

### DRM Multi-Platform Support
- **Android:** Widevine L1/L3 via ExoPlayer's DefaultDrmSessionManager
- **iOS:** FairPlay via AVContentKeySession
- **EZDRM integration:** Simplified license server configuration
- Token-based auth: Custom headers with JWT support

### Live Streaming DVR
- `enableDvr: true` on the matching `HlsConfig`/`DashConfig` allows seeking in live streams
  (`MediaPlayer.isSeekable`/`seekTo`) and enables reporting of a DVR-window duration to seek
  within; without it, `seekTo` throws `InvalidStateException`
- `liveLatency` (a `Duration?`, no default — unset means native's own default live-edge
  behavior applies) configures the target offset from the live edge:
  `MediaItem.LiveConfiguration.setTargetOffsetMs` on Android,
  `AVPlayerItem.configuredTimeOffsetFromLive` on iOS (14+ only). It is a **join target on
  both platforms**, and *maintained* after a rebuffer on **iOS only**:
  `automaticallyPreservesTimeOffsetFromLive = true` means AVPlayer skips forward after a
  rebuffer to restore the cushion to what it was when buffering began, and there is no way to
  opt out of that skip. **Android does not maintain it** (issue #110) — ExoPlayer's
  `DefaultLivePlaybackSpeedControl` would, but it is switched off for every ordinary HLS/DASH
  live stream this package plays: `buildMediaItem` supplies only `setTargetOffsetMs` and no
  `min`/`maxPlaybackSpeed`, so `DashMediaSource`/`HlsMediaSource` force
  `minPlaybackSpeed == maxPlaybackSpeed == 1f`, and the speed control responds by setting its
  own target to `C.TIME_UNSET` and returning a constant `1f` (verified against Media3
  1.11.0's sources; even fully enabled its cap is `DEFAULT_FALLBACK_MAX_PLAYBACK_SPEED =
  1.03f`). Earlier revisions of this file, the README, `models.md` and the `liveLatency`
  dartdoc all claimed Android maintained the cushion "via playback-speed adjustment" — that
  claim was false and has been removed everywhere. Supplying explicit speed bounds is an open
  candidate change on #110, deliberately not implemented, since it would alter playback timing
  for every live consumer. See `HlsConfig.liveLatency`'s dartdoc and
  `docs/api-reference/live-streaming.md`'s
  "Is `liveLatency` maintained on Android? (No.)" section.
- `MediaItem.isLive` is the canonical live flag; `HlsConfig`/`DashConfig.enableLiveStream` is
  deprecated in its favor
- `maxBitrate`/`minBitrate`/`enableAdaptiveBitrate` bound track selection (Android via
  `DefaultTrackSelector`; iOS honors only `maxBitrate` via `preferredPeakBitRate`)
- **Which config is "the matching" one** is decided by `MediaItem.resolvedStreamingFormat`:
  the item's explicit `MediaItem.streamingFormat` (`StreamingFormat.hls`/`.dash`/
  `.progressive`) when set, otherwise inference from the URL's *path* — query string and
  fragment stripped, then a case-insensitive `endsWith('.m3u8')` -> HLS /
  `endsWith('.mpd')` -> DASH, anything else -> progressive (an unparseable URL never
  throws). `hlsConfig` and `dashConfig` are **never** cross-applied, so an app that serves
  HLS to one platform and DASH to another must set both; in debug builds a live item that
  resolves to a format whose config is `null` logs a one-time warning naming the missing
  config and the consequence. The hint crosses the channel as the `streamingFormat` key of
  the `mediaItem` payload, and both natives prefer it over their own inference.
- **Live-edge signal (issue #88).** `PlaybackState.position` is *window-relative* for a live
  item, so at the live edge of a sliding window the playhead and the window start advance
  together and `position` stays roughly **constant** — indistinguishable from a frozen
  playhead. Never build a stall detector on `position` for a live stream. Three fields close
  the gap, all native-sourced on the existing `onPositionChanged` event (payload keys
  `liveEdgeOffset` (int ms, omitted when unknown), `positionBasis` (String) and, since issue
  #120, the separate signed `publishedLiveEdgeOffset` (int ms, omitted when unknowable)):
  - `liveEdgeOffset` (`Duration?`) — distance behind the live edge; `null` for VOD, reported
    for live **with and without** DVR. Grows without bound against a genuinely frozen
    playhead **on Android**, which is what makes it the reliable signal there; on iOS it
    freezes instead (see below). Android:
    `Player.getCurrentLiveOffset()` when it agrees with the window — see below — falling back
    to `Timeline.Window.durationMs - getCurrentPosition()` on `C.TIME_UNSET` **or** when the
    reported value exceeds the window's own duration. iOS: end of
    `AVPlayerItem.seekableTimeRanges.last` minus `currentTime()` (NOT
    `configuredTimeOffsetFromLive`/`recommendedTimeOffsetFromLive` — those are targets,
    constant by construction) — bounded by construction (both operands come from the
    `AVPlayerItem`'s own timeline, with no unix-time anchor involved), so it cannot exhibit
    the Android defect below and needed no change. **That same boundedness is why iOS reads
    near-zero.** During live playback AVPlayer keeps the playhead pinned to the end of the
    seekable range, so the subtraction is under a second, by construction — verified
    on-device on the same stream: Android held a stable ~18s, iOS stayed consistently under
    1s (issue #120). This is not a units/timeline bug on either side — both computations are
    internally correct and measure different things (Android: distance from the *published*
    edge; iOS: a value that is ~0 whenever the item is loaded and playing live, whatever its
    actual health). Consequences: `isAtLiveEdge` is effectively always `true` on iOS (see
    below); the two platforms' `liveEdgeOffset` values are not comparable; and a `liveLatency`
    cushion held via `automaticallyPreservesTimeOffsetFromLive` on iOS is invisible to this
    field — the gap it maintains sits between the seekable range's end and the *published*
    edge, outside what `seekableTimeRanges.last - currentTime()` can see. What works
    identically on both platforms: DVR scrub-back grows the value correctly. What does
    **not** (issue #124, correcting an earlier claim in this file): a frozen playhead grows
    the value without bound on **Android only**. The iOS computation and its periodic
    emission (`emitPositionSnapshot`, driven by `addPeriodicTimeObserver`'s block — also
    called once from a seek's completion, issue #134, which is a one-off, not a stall
    signal) stop when time stops progressing, so a hard stall freezes the value rather than
    growing it — the arithmetic would grow, but it is never sampled. Even a native fix that
    emitted through a stall would be partial: iOS's reference point
    (`seekableTimeRanges.last.end`) only advances as media-playlist refreshes succeed, so a
    total-connectivity-loss stall would hold the offset constant anyway, while Android's
    wall-clock-referenced `getCurrentLiveOffset()` grows for every stall class. Both
    platforms clamp a negative computed offset to `0` (`coerceAtLeast(0L)` on both Kotlin
    return paths, `max(0, ...)` in Swift) — neither returns `null` where the other clamps.
    See `docs/api-reference/live-streaming.md`'s "Platform divergence" section for the full
    write-up.
  - **Manifest time-anchor defect (issue #109/#110).** `Player.getCurrentLiveOffset()` is
    `nowUnixTime - windowStartTime - position`, and for DASH, `windowStartTime` derives from
    `manifest.availabilityStartTimeMs`. If a packager anchors that to broadcast start while
    re-basing the segment timeline to a rolling window, the two disagree: the method returns
    broadcast age (a large, real number — not `C.TIME_UNSET`), which the old logic trusted
    unconditionally. Observed: `liveEdgeOffset=1973165ms` (~33 min) against a `duration`
    (window length) of `61466ms`, while the playhead was genuinely ~3.7s from the edge. Since
    `MediaItem.LiveConfiguration.targetOffsetMs` (`liveLatency`) is computed from that same
    poisoned anchor, this also silently defeats `liveLatency` on the affected stream — Media3
    clamps the join to the real live edge regardless of the configured target (issue #110).
    Android now rejects a reported offset larger than the known window duration and prefers
    the bounded fallback instead (never clamps — clamping would fabricate "exactly at window
    start", which is its own lie); when the window duration is unknown, `reported` is trusted
    since there's nothing to check it against. A rejection also logs a one-time-per-item
    `Log.w` naming the observed numbers and the `liveLatency` consequence, pointing at #110 —
    see `currentLiveEdgeOffsetMs`/`warnLiveOffsetAnchorInconsistentOnce` in
    `MediaPlayerManager.kt`. This is a manifest/packaging defect, not something fixable in
    this package; see `docs/api-reference/live-streaming.md` for the full worked example.
  - `isAtLiveEdge` / `isAtLiveEdgeWithin(tolerance)` / `PlaybackState.defaultLiveEdgeTolerance`
    (**15s**, matching video.js's `liveTolerance`; a healthy standard-HLS player rides 15-30s
    behind the edge, so a tighter default would read `false` for healthy playback). This
    reasoning is Android-calibrated: since `liveEdgeOffset` is under a second by construction
    on iOS during live playback, `isAtLiveEdge` reads effectively always `true` there — a
    `false` reading is the informative signal on iOS, not a steady `true` (issue #120).
  - `positionBasis` (`PositionBasis.absolute` | `.liveWindow`) — which timeline `position` is
    on. `liveWindow` for any live item on Android; on iOS only when `enableDvr: true`. That
    divergence is deliberate: each platform reports the basis its values are actually on.

  All three are on `PlaybackState`, `MediaPlayer` and `MediaController`. See
  `docs/api-reference/live-streaming.md` ("Stall watchdog for live streams").
- Android emits position events while `playWhenReady && STATE_BUFFERING` as well as while
  `isPlaying`, so `liveEdgeOffset` keeps updating through a rebuffer. iOS's
  `addPeriodicTimeObserver` only fires while time is progressing, so a hard stall suspends
  updates there — a host watchdog must treat **event staleness** ("no `onPositionChanged` at
  all while the host still intends to play") as its own signal, and it is the *only* signal
  that fires for an iOS hard stall.
- **A stall watchdog must stay armed while the player reports `buffering`.** A rebuffer is
  reported as `PlayerState.buffering` on both platforms (`Player.STATE_BUFFERING` on Android;
  `.waitingToPlayAtSpecifiedRate` and `AVPlayerItemPlaybackStalled` on iOS), so a first guard
  of `if (state != PlayerState.playing) { reset(); return; }` disarms the watchdog at the
  exact moment the stall becomes visible — and throws away its accumulated escalation level.
  Judge on `playing` **or** `buffering`. The worked implementation lives in
  `docs/api-reference/live-streaming.md` ("Stall watchdog for live streams") and is pinned by
  `test/core/live_stall_watchdog_test.dart`, which holds a verbatim copy of it.

### Picture-in-Picture
- Android: Uses `enterPictureInPictureMode()` API
- iOS: Uses `AVPictureInPictureController`
- Availability check before attempting PiP
- PiP state tracked via pipStatusStream

### Playlist Management
- Sequential and shuffle playback modes
- Repeat modes: none, single, all
- Auto-advance on completion
- Skip next/previous with boundary checks

## Common Gotchas

1. **Always initialize MediaPlayer before use** - Call `initialize()` explicitly or use MediaController.create() factory
2. **Dispose controllers in State.dispose()** - Prevents memory leaks and native resource cleanup
3. **DRM requires HTTPS** - License and media URLs must use secure connections
4. **PiP availability is platform/device dependent** - Always check `checkPipAvailability()` first
5. **Live streams need `MediaItem.isLive: true`** - that's the canonical flag (`HlsConfig`/`DashConfig.enableLiveStream` is deprecated and native never reads it). To allow seeking on a live stream, also set `enableDvr: true` on the matching `HlsConfig`/`DashConfig` — "matching" means the config for the item's `resolvedStreamingFormat` (explicit `MediaItem.streamingFormat`, else path-based URL inference). The two configs are never cross-applied: an HLS-on-iOS/DASH-on-Android app must set **both**, and a URL that doesn't end in `.m3u8`/`.mpd` (CDN rewrite, signed, extension-less) needs an explicit `streamingFormat`
6. **Subtitle styling uses ARGB color format** - e.g., 0xFFFFFFFF for white, 0x80000000 for semi-transparent black
7. **Multiple instances are supported** - Use unique playerIds for concurrent players (e.g., ListView)
8. **MethodChannel calls are async** - Always await native operations to prevent race conditions
9. **`seekTo` throws on a non-seekable live stream** - `MediaPlayer.seekTo` throws `InvalidStateException` when `isLive && !dvrEnabled`; check `MediaPlayer.isSeekable` first, or set `enableDvr: true` on the matching `HlsConfig`/`DashConfig`
10. **Every load path carries the current config snapshot** - `load()`, `setPlaylist()` and `skipToIndex()` each send a `config` key (the current `MediaConfig`, serialized exactly as `initialize`/`updateConfig` send it) with every call, so reloading with a changed `MediaConfig` (e.g. flipping `hlsConfig.enableDvr`) takes effect immediately — on playlist-driven items too. `skipToNext()`/`skipToPrevious()`/playlist auto-advance route through `skipToIndex()` and are covered by the same key. Native replaces its stored config from it before any config-dependent work, but deliberately does not re-run `applyConfig()` from these paths (that would undo an in-progress runtime `setMuted()`); the key is optional on the native side, so an older Dart caller cannot break a newer native build
11. **`setPlaylist` no longer restarts the item already playing** - native skips its `loadMediaItem` call when `items[startIndex]` is, key for key, the currently loaded item AND that item is still in progress (issue #79). This is what makes sliding-window playlists and mid-playback `mode`/`repeatMode` changes free. A changed `url`/`httpHeaders`/`drmConfig` for the same `id`, a different `id`, or a stopped/completed/errored player all still reload. `skipToIndex` deliberately keeps its unconditional reload — `MediaRepeatMode.single` repeats an item through exactly that call
12. **A changed `MediaConfig` does not force a reload** - a `setPlaylist()` carrying a new config for an unchanged, in-progress item **stores that config** (gotcha 10 — the next real load uses it) but **does not reload the item** (gotcha 11). Re-issuing a playlist is therefore not a way to apply config immediately: call `updateConfig()` to apply a config change to live playback now, or `load()` to apply it *and* reload
13. **Never stall-detect on `position` for a live stream — and never on `liveEdgeOffset`
   alone either** (issue #124) - when
   `PlaybackState.positionBasis == PositionBasis.liveWindow`, a *constant* `position` is
   healthy playback in a sliding window, not a stall. `liveEdgeOffset` is the right
   replacement **on Android**, where it grows without bound against a frozen playhead. It is
   **not sufficient on iOS**: it is computed and emitted only from inside
   `addPeriodicTimeObserver`'s block, which stops firing when time stops progressing, so a
   hard stall freezes it instead of growing it. A correct watchdog carries three signals —
   offset growth, `position` repeating on an absolute basis, and **event staleness** ("no
   `onPositionChanged` at all while the host still intends to play") — and it must treat
   `PlayerState.buffering` as "still intends to play", since that is the state a stall is
   reported in on both platforms. Do **not** gate it on `isAtLiveEdge`: that comparison is
   either redundant with the threshold or, for a tightened low-latency threshold, actively
   suppresses real escalations. See "Live Streaming DVR" above,
   `docs/api-reference/live-streaming.md`'s "Stall watchdog for live streams", and
   `test/core/live_stall_watchdog_test.dart`, which pins a verbatim copy of the documented
   implementation
14. **`NetworkStatus.quality`/`.isAvailable` and `.connectionType` are two independent
   signals** - `NetworkStatus.fromPlatform` honours the platform's `quality` field (falling
   back to `NetworkQuality.fromBandwidth(downloadSpeed)` only when `quality` is absent or
   unparseable), and `NetworkMonitor.kt`'s Android API >= 23 branch floors a non-positive
   `linkDownstreamBandwidthKbps` hint against `estimateBandwidthFromType` (issue #112), but a
   degraded/zero bandwidth reading is still possible in principle and describes *link
   quality*, not reachability. `connectionType == ConnectionType.none` (set only by each
   platform's canonical `offlineStatus()`/no-connection map) is the reliable reachability
   discriminator; don't assume `!isAvailable` means disconnected. This promise used to be
   silently broken on iOS: `NetworkMonitor.swift`'s `estimateBandwidth(from:)` had its own
   fallthrough (a connected path whose interface matched none of the recognized transports)
   that also returned `"none"`, so a connected device could hit it too — fixed, that
   fallthrough now returns `"unknown"`/a ~1 Mbps floor, mirroring Android's own
   unrecognized-transport fallback. `downloadSpeed` on iOS is never link-derived at all — it's
   always a fixed per-transport constant (see `docs/api-reference/models.md`'s Network
   section), unlike Android's system-hint-derived value. See
   `docs/api-reference/events.md#onnetworkstatuschanged`
15. **`liveEdgeOffset`/`isAtLiveEdge` are not comparable across platforms** (issue #120) -
   Android measures distance from the *published* live edge (commonly 15-30s during healthy
   playback); iOS's computation is pinned under a second by construction during live playback
   (AVPlayer keeps the playhead at the end of the seekable range, which is also the value's
   own reference point). Consequently `isAtLiveEdge` is effectively always `true` on iOS, and
   a `liveLatency` cushion held via `automaticallyPreservesTimeOffsetFromLive` is invisible to
   `liveEdgeOffset` there. Both computations are internally correct; do not treat either as a
   defect, and do not build cross-platform UI/alerting thresholds on the assumption the two
   numbers mean the same thing. Note also that both platforms clamp a negative computed
   offset to `0` (`coerceAtLeast(0L)` / `max(0, ...)`) — neither reports `null` where the
   other clamps, so do not build on an asymmetry there. For a cross-platform-comparable value
   use the additive `publishedLiveEdgeOffset` (issue #120; `liveEdgeOffset` is unchanged):
   signed and **not clamped**, `null` when unknowable. Android: `getCurrentLiveOffset()` via
   the shared #109 guard (`trustedPublishedLiveOffsetMs`), `null` when rejected, no bounded
   fallback. iOS: `configuredTimeOffsetFromLive` (else `recommendedTimeOffsetFromLive`) plus
   `seekableTimeRanges.last.end - currentTime()`, **model-derived and pending on-device
   validation** (a debug-only, 5 s rate-limited `zlog` line prints the inputs); never
   `currentDate()`/wall clock. Use it for latency readouts; keep `liveEdgeOffset` for stall
   watchdogs. See "Live-edge signal (issue #88)"
   above and `docs/api-reference/live-streaming.md`'s "Platform divergence" section
16. **`MediaItem.httpHeaders` is the only wired header path — and all of its entries are now
   sent on Android** (issue #127). Android's `loadMediaItem` used to call
   `DefaultHttpDataSource.Factory.setDefaultRequestProperties(mapOf(key to value))` once per
   entry from inside a `forEach`. That method **replaces** rather than merges (it delegates to
   `HttpDataSource.RequestProperties.clearAndSet` — `Map.clear()` then `Map.putAll()`), so
   only the *last* header survived, and which one that was depended on map iteration order.
   The whole map is now passed in one call. Note the asymmetry with the sibling
   `HttpMediaDrmCallback.setKeyRequestProperty(key, value)` used in `DrmHandler.kt`, which
   **is** additive and is correctly called per entry. iOS was never affected (one
   `AVURLAssetHTTPHeaderFieldsKey` assignment). Guarded by
   `test/native_contract/android_http_headers_test.dart`, which parses the Kotlin source —
   nothing else can see this class of defect, since `flutter analyze` sees only a
   `Map<String, dynamic>` and every test mocks the channel.
   The map also reaches the **notification-artwork frame extraction**, which makes its own
   HTTP requests against the media URL (Android `MediaMetadataRetriever`, iOS
   `AVAssetImageGenerator`) and is therefore not covered by the playback data source's
   headers. Both platforms sent none — Android hardcoded `emptyMap<String, String>()` into
   `setDataSource`, iOS built a bare `AVURLAsset(url:)` — so artwork silently never appeared
   for a signed/authenticated URL. `NotificationService.show()` now sends `httpHeaders` on its
   `mediaItem` payload and both `NotificationHandler`s apply it; iOS builds **every** asset
   through the shared `makeAVURLAsset` helper (`ios/.../AssetHTTPOptions.swift`), so the
   `Cookie` -> `AVURLAssetHTTPCookiesKey` conversion covers the artwork fetch too. Headers are
   deliberately **not** attached to a `MediaItem.artworkUrl` fetch (independent, often
   third-party host — sending an `Authorization`/`Cookie` there would leak it). Guarded by
   `test/native_contract/notification_artwork_headers_test.dart`.
   **`MediaConfig.httpHeaders` is deprecated and inert**: it is still serialized onto the
   `config` payload (wire shape unchanged) but no native code has ever read
   `config["httpHeaders"]`. It is deprecated rather than removed (compilation) or wired
   (silent behavior change), exactly as `HlsConfig`/`DashConfig.enableLiveStream` was
   deprecated in favor of `MediaItem.isLive`
17. **`load()` completing means "handed to the platform", not "loaded"** (issue #125) -
   ExoPlayer/AVPlayer accept a media item synchronously and only then fetch the manifest,
   negotiate DRM and decode, so a 404/dead CDN/expired licence/unsupported codec surfaces
   *after* `load()`'s future has already completed successfully. What `load()` itself throws is
   the narrow synchronous class (validation, a rejected media source). Observe the outcome on
   the streams: `PlayerState.ready`/`.playing` for success, `errorStream` +
   `PlayerState.error` for failure. `crashReporter?.log('Media load handed to platform', ...)`
   is worded that way deliberately — it used to say "Media loaded successfully"
18. **`PlayerState.error` is terminal until a host command** (issue #125) - it is held until
   `load`/`play`/`stop`/`seekTo`/`setPlaylist`/`skipToIndex`, or until native reports real
   forward progress (`playing`/`completed`). It used to be overwritten by the very next state
   event, and both platforms emit a quiescent state as a *direct consequence of* the failure
   (`STATE_IDLE` -> `"idle"` on Android; `timeControlStatus` -> `.paused` -> `"paused"` on
   iOS), arriving right after `onError` — so a failed load ended up byte-identical to a viewer
   pause while `errorStream` was correct all along. Three layers: both natives suppress the
   trailing event at the source, and `MediaPlayer._errorLatched` holds it on the Dart side too
   (defense in depth — the only protection for new Dart against an older cached native build).
   Buffer telemetry (`isBuffering`, `bufferPercentage`) deliberately still flows while latched.
   A post-failure `buffering` is **not** recovery. `MediaConfig.loadTimeout` (a `Duration?`,
   default 30s, `null` disables) additionally bounds a load that goes silent, reporting a
   `NetworkException` with `isTimeout: true`; it is **Dart-only** (never serialized, no native
   code reads it) and refuses to fire unless the state is still `buffering` AND `position` has
   not advanced
19. **iOS `PlayerPauseReason.user` is host-inferred; Android's is player-reported** (issue
   #126) - Android maps all four of ExoPlayer's `PlayWhenReadyChangeReason` constants
   (`USER_REQUEST`/`AUDIO_FOCUS_LOSS`/`AUDIO_BECOMING_NOISY`/`REMOTE`), which the player fills
   in itself. AVFoundation has no `reasonForPausing` at all, so iOS infers `user` from a flag
   set by this package's own `pause()`, and `audioFocusLoss` from an in-progress
   `AVAudioSession` interruption; `audioBecomingNoisy` and `remote` are **Android-only**. A
   pause native cannot attribute sends no `pauseReason` key and emits nothing —
   `PlayerPauseReason.fromWireValue` returns `null` for absent *and* unrecognized values and
   never guesses `user`, because that is what a host keys "don't auto-recover" on. Same class
   of documented asymmetry as gotcha 15. `pauseReasonStream` is now chatty (it fires on every
   attributed pause, not only audio-focus loss) — a **breaking** change, along with the two
   new enum members. Guarded by `test/native_contract/pause_reason_vocabulary_test.dart`

20. **`PlayerState.completed` persists after a natural end** (issue #132) - both platforms
   used to emit a quiescent event right after `completed` (Android `onIsPlayingChanged(false)`,
   ~8ms after `STATE_ENDED`; iOS `timeControlStatus` -> `.paused`), overwriting it with
   `paused`, so a Replay control keyed on `PlayerState.completed` never appeared and
   `MediaPlayer.play()`'s restart-if-completed guard never fired. Three layers, mirroring
   gotcha 18: Android's `onIsPlayingChanged` returns early on `!isPlaying` while
   `STATE_ENDED`; iOS's `handleTimeControlStatusChange` `.paused` branch returns early while
   `currentItemPlayedToEnd` (set in `playerDidFinishPlaying`, reset on load/play/seekTo/stop —
   deliberately separate from `currentItemIsSpent`, which `stop()` also sets); and
   `MediaPlayer._completedLatched` holds `completed` against a trailing `paused`/`idle` in
   Dart until a host command or another native state. Playlist auto-advance/`looping` are host
   commands (`skipToIndex`/`seekTo`) so they clear the latch. Guarded by
   `test/native_contract/completed_persists_test.dart` and
   `test/core/media_player_completed_latch_test.dart`; on-device confirmation still needed
21. **Commands against a missing native player fail loudly on both platforms** (issue #133) -
   Android's manager calls `requirePlayer(playerId)` synchronously (before the main-thread
   `post`) so the plugin handler returns its `*_ERROR` `FlutterError` (`IllegalStateException`
   "Player not found"), symmetric with iOS's `MediaPlayerError.playerNotFound` (now a
   `LocalizedError`, so the message is readable). Dart surfaces it as the method's typed
   `MediaPlayerException` (e.g. `PlaybackException` with `errorCode` `PLAY_ERROR` from `play()`;
   `load()` maps to `MediaLoadException`). It used to be a silent
   `players[id]?.play()` no-op on Android. Do **not** reintroduce a time-based reaper: the only
   leak it guarded is an orphaned native instance (Dart never disposed), which is the host's
   bug and is loud now, whereas reaping a live paused player is silent data loss. Guarded by
   `test/native_contract/no_stale_reaper_test.dart` and `test/core/media_player_lifetime_test.dart`
22. **`PlayerState.ready` only occurs before an item has started playback** (issue #137) -
   Android used to map `STATE_READY` + `playWhenReady == false` to `ready` unconditionally, so a
   `seekTo()`/rebuffer while paused ended `paused` -> `buffering` -> `ready`. `MediaPlayerManager.kt`
   now keeps `hasStartedPlayback` (set when `isPlaying` first becomes true or on `STATE_ENDED`;
   reset in `loadMediaItem` and `stop()`) and `readyStateName()` returns `paused` once it is set.
   That re-reported `paused` carries **no** `pauseReason` (it is not a new pause), so
   `pauseReasonStream` stays silent. iOS never emits `ready` after a seek (its only `"ready"`
   emission is the one-time item `readyToPlay` status KVO at load; see gotcha 23). `MediaPlayer` has
   the same rule (`_itemStarted`, set only by native `playing`/`completed` -- never by `paused`,
   because iOS emits a raw `paused` during every load before anything has played; reset by
   load/stop/skipToIndex/reloading setPlaylist) as defense in depth. Guarded by `test/native_contract/ready_after_start_paused_test.dart` and
   `test/core/media_player_paused_seek_state_test.dart`
23. **iOS `ready` comes only from the item, never the player** (issue #138) - `AVPlayer.status`
   turns `.readyToPlay` once the `AVPlayer` object is usable, whatever the current item will do,
   so emitting `ready` from it reported a 404/unresolvable-host load as ready right before its
   `onError` (`buffering, paused, buffering, ready, onError`); Android never did (it emits
   `ready` only from `STATE_READY`). `handleStatusChange(status: AVPlayer.Status)` now emits no
   state on `.readyToPlay` (it still reports `.failed`); `handlePlayerItemStatusChange` is the
   single `"ready"` source and also owns the duration report, DVR-window check and topmost-view
   re-bind. Consequently `ready`/`playing` mean the media is loadable on both platforms, and the
   `loadTimeout` watchdog (requires `buffering`) is no longer defeated by a spurious `ready`.
   No Dart backstop: Dart cannot tell a spurious `ready` from a real one. Guarded by
   `test/native_contract/ready_only_from_item_status_test.dart` and on-device check F
24. **Disposing mid-`initialize` must still tear native down; use `release()` to wait for it**
   (issue #139) - `MediaPlayer.dispose()` flips `isDisposed` and leaves `_instances`
   synchronously, but used to send the native `dispose` only `if (_isInitialized)`, which is false
   while `initialize()` awaits native. The native player then came up anyway, and the `load()`
   queued behind `_ensureInitialized()` loaded and played it with no Dart owner (stacked audio on
   iOS; one leak per recovery in a live-recovery loop). Now: `dispose()` awaits an in-flight
   initialize (bounded, 5s) and then sends native `dispose` -- skipped when initialize failed, and
   skipped when a replacement with the same `playerId` has already started initializing (a
   `dispose` keyed by the shared id would kill it; native `initializePlayer` disposes whatever it
   replaces). `_invokeMethod` refuses every command but `dispose` once disposed
   (`PlayerDisposedException`; `load`/`setPlaylist` rethrow it instead of latching an error
   state), which covers every multi-await path (`setSpeed(1.0)` before `load`, `seekTo` before
   `play`) in one place -- a new multi-await method needs no extra check. Native
   `initializePlayer` disposes an existing instance for the same id before replacing it, on both
   platforms (Android in both the main-looper and posted branches). `MediaController.dispose()`
   stays synchronous (its native teardown is unawaited, failures logged); `await
   controller.release({timeout})` is the awaitable form: stop (queued behind any running
   `load()`, bounded to half the timeout), same teardown, then await `MediaPlayer.dispose()`;
   `TimeoutException` if native teardown overran, idempotent, safe before/after `dispose()`.
   Android's `disposePlayer`/`dispose()` are synchronous on the main looper too (they used to
   always post, so a reused-id `dispose` -> `initialize` ran as initialize -> late dispose and
   killed the replacement); the off-main posted path dispose-checks the captured instance's
   identity. Deliberately no `activePlayerIds`/`disposeAll()`. Guarded by
   `test/core/media_player_dispose_during_initialize_test.dart`,
   `test/native_contract/initialize_disposes_existing_test.dart` and on-device check G
   (`example/integration_test/check_g_test.dart`, which disposes at 0-20ms offsets so `dispose()`
   lands after `initialize` is sent but before native answers; disposing synchronously after
   `MediaController.load()` never enters that window, since the queued op drops first)

## UI/UX Design Specifications

All control overlays and layouts MUST strictly follow the design specifications written out in this section. **The written spec below is the authority.**

> **Note on the reference screenshots.** This section was originally written against screenshots at
> `docs/images/screenshots/controls_*`. **That directory does not exist in the repository** — no such
> images are checked in anywhere. Until they are restored, do not treat a missing screenshot as
> license to improvise: implement against the measurements, colors, spacing and behavior described
> below, and if something is genuinely underspecified, raise it rather than guessing. Screenshot
> filenames are referenced throughout as `**Reference:**` lines; read those as names for the layout
> being described, not as files you can open.

### Control Overlay Structure

**Reference:** `controls_full_size.png`, `controls_normal_size.png`

The control overlay consists of three main zones:

#### Top Bar (Always visible when controls are shown)
- **Position:** Top edge of video player
- **Left side:** Collapse/Exit fullscreen button (chevron down icon)
- **Right side (in order):**
  1. Settings icon (gear icon)
  2. Cast icon (Chromecast/AirPlay icon)
  3. Picture-in-Picture icon (PiP icon)
- **Styling:**
  - Icons: White, semi-transparent background
  - Size: Consistent icon sizing (~24-28dp/pt)
  - Spacing: Equal horizontal spacing between right-side icons
  - Padding: 16dp/pt from edges

#### Center Controls (Overlaid on video)
- **Position:** Vertically and horizontally centered on video
- **Layout:** Horizontal row with three buttons
  1. **Rewind 10 seconds** (left)
     - Icon: Circular arrow counterclockwise with "10" label
     - Size: Medium (~48-56dp/pt)
  2. **Play/Pause** (center)
     - Icon: Circular background with play/pause icon
     - Size: Large (~64-72dp/pt), larger than side buttons
     - Style: Prominent, filled circle background
  3. **Forward 10 seconds** (right)
     - Icon: Circular arrow clockwise with "10" label
     - Size: Medium (~48-56dp/pt)
- **Styling:**
  - All buttons: White icons with semi-transparent dark background
  - Spacing: Equal spacing between buttons (~24-32dp/pt)
  - Visual hierarchy: Center button is largest

#### Bottom Bar (Seek controls)
- **Position:** Bottom edge of video player
- **Layout:** Stacked vertically
  1. **Seek bar**
     - Progress indicator with draggable thumb
     - Buffered progress (secondary color)
     - Played progress (primary/accent color)
     - Remaining progress (gray/dim)
  2. **Time display**
     - Format: "current / duration" (e.g., "0:00 / 0:14")
     - Position: Below or integrated with seek bar, left-aligned
     - Typography: Small, monospace or tabular numbers
- **Styling:**
  - Padding: 16dp/pt from edges
  - Seek bar height: ~4-6dp/pt (inactive), ~8-10dp/pt (active/dragging)
  - Thumb size: ~12-16dp/pt
  - Colors: White/accent for progress, gray for remaining

### Fullscreen vs Normal Mode

**Reference:** Compare `controls_full_size.png` vs `controls_normal_size.png`

- **Fullscreen mode:**
  - Video occupies entire screen
  - Controls overlay on top of video
  - Larger control elements for easier touch targets

- **Normal mode:**
  - Video in constrained container
  - Same control layout, proportionally scaled
  - Collapse button changes to expand/fullscreen button

### Settings Menu Design

**Reference:** `controls_settings.png`

#### Main Settings Bottom Sheet
- **Presentation:** Modal bottom sheet with rounded top corners
- **Background:** Dark gray overlay (rgba(0, 0, 0, 0.85) or similar)
- **Border radius:** 16-20dp/pt on top corners
- **Header:**
  - Title: "Settings" (bold, large text ~20-24sp/pt)
  - Close button: X icon (top-right corner)
  - Padding: 20-24dp/pt
- **Menu Items:** List of navigation items, each containing:
  - **Icon** (left): Relevant icon for the option
    - Subtitles: CC/closed captions icon
    - Video: Play/video icon
    - Playback speed: Gauge/speedometer icon
  - **Label** (center-left): Option name (medium weight)
  - **Current value** (center-right): Current selection in gray text
  - **Chevron** (right): Right-pointing arrow (›)
  - **Divider:** Optional subtle line between items
  - **Height:** 56-64dp/pt per item
  - **Padding:** 16-20dp/pt horizontal, 12-16dp/pt vertical
- **Interaction:**
  - Tap to navigate to submenu
  - Smooth slide-in animation from bottom
  - Backdrop: Semi-transparent black overlay (rgba(0, 0, 0, 0.5))

#### Video Quality Submenu

**Reference:** `controls_settings_video_quality.png`

- **Header:** "Video Quality" title with close button
- **List items:** Quality options presented vertically
  - **Auto (Recommended)** - with "Recommended" as subtitle
  - **Full HD** - 1080p resolution label
  - **High** - 720p resolution label
  - **Medium** - 480p resolution label
  - (Additional options as needed: Low, SD, etc.)
- **Selected state:**
  - **Background:** Rounded pill/capsule background (border-radius: 28-32dp/pt)
  - **Color:** Lighter gray than sheet background (rgba(255, 255, 255, 0.15))
  - **Checkmark:** Right-aligned checkmark icon
  - **Padding:** Item padding creates pill shape (12-16dp/pt vertical, 20-24dp/pt horizontal)
- **Non-selected state:**
  - Transparent background
  - No checkmark
  - Same text styling

#### Subtitles Submenu

**Reference:** `controls_settings_subtitle.png`

- **Header:** "Subtitles" title with close button
- **List items:** Language/subtitle track options
  - **Off** - Disables subtitles
  - **English** - Language options
  - (Additional languages as available)
- **Selected state:** Same rounded pill style as Video Quality
  - Rounded pill background
  - Checkmark on right
- **Item height:** 56-64dp/pt
- **Typography:** Language names in regular weight, ~16-18sp/pt

#### Playback Speed Submenu

**Reference:** `controls_settings_speed_vertical.png`

- **Header:** "Speed" title with close button
- **List items:** Speed multiplier options presented vertically
  - **Slowest** - 0.5x
  - **Slow** - 0.75x
  - **Normal** - 1.0x (default)
  - **Fast** - 1.25x
  - **Fastest** - 1.5x
  - (Additional speeds as needed: 1.5x, 2.0x, etc.)
- **Layout:**
  - **Label** (left): Descriptive name (Slowest, Slow, Normal, etc.)
  - **Multiplier** (right of label): Speed value in gray (0.5x, 1.0x, etc.)
  - **Checkmark** (far right): For selected item
- **Selected state:** Same rounded pill background as other submenus
- **Default selection:** "Normal (1.0x)"

### Design System Specifications

#### Color Palette
- **Background overlays:**
  - Semi-transparent black: rgba(0, 0, 0, 0.6-0.7) for video overlay
  - Dark gray: rgba(40, 40, 40, 0.95) or similar for bottom sheets
- **Text:**
  - Primary: White (#FFFFFF) or near-white
  - Secondary: Light gray (#B0B0B0, #808080)
  - Accent: Use theme accent color for interactive elements
- **Selection state:**
  - Pill background: rgba(255, 255, 255, 0.1-0.15)
  - Checkmark: White or accent color

#### Typography
- **Bottom sheet titles:** Bold, 20-24sp/pt
- **Menu item labels:** Medium weight, 16-18sp/pt
- **Secondary text (values, multipliers):** Regular, 14-16sp/pt, gray color
- **Time display:** Regular or medium, 12-14sp/pt, monospace recommended

#### Spacing & Layout
- **Bottom sheet padding:**
  - Horizontal: 20-24dp/pt
  - Vertical (header): 20-24dp/pt
  - Between items: 8-12dp/pt
- **Menu item padding:**
  - Horizontal: 16-20dp/pt
  - Vertical: 12-16dp/pt
  - Icon spacing: 12-16dp/pt from left edge
  - Value spacing: 12-16dp/pt from right edge
- **Icon sizes:**
  - Menu icons: 24dp/pt
  - Checkmarks: 20-24dp/pt
  - Control buttons: 24-32dp/pt (top bar), 48-72dp/pt (center controls)

#### Animation & Transitions
- **Bottom sheet appearance:**
  - Duration: 250-300ms
  - Easing: Deceleration curve (ease-out)
  - Motion: Slide up from bottom
- **Submenu navigation:**
  - Duration: 200-250ms
  - Easing: Standard curve
  - Motion: Slide right (to submenu), slide left (back to main)
- **Selection state:**
  - Duration: 150-200ms
  - Easing: Standard curve
  - Visual feedback: Immediate pill background appearance

#### Accessibility Requirements
- **Touch targets:** Minimum 48x48dp/pt for all interactive elements
- **Contrast ratios:**
  - Text on dark backgrounds: Minimum 4.5:1 (WCAG AA)
  - Icons: Minimum 3:1
- **Screen reader support:**
  - All buttons must have semantic labels
  - Bottom sheet must announce content changes
  - Selection state must be announced
- **Keyboard navigation:** Support for D-pad and keyboard navigation on TV/tablet devices

### Implementation Notes

1. **Strict adherence required:** All implementations MUST match the screenshots exactly
   - Layout structure and positioning
   - Visual styling (colors, borders, shadows)
   - Typography and spacing
   - Animation behavior

2. **Platform adaptation:**
   - Android: Use Material Design 3 components where applicable (BottomSheet, ListTile, etc.)
   - iOS: Use Cupertino components for iOS styling variant
   - Maintain same UX patterns across platforms, adapt visual styling only

3. **Responsive behavior:**
   - Controls scale proportionally with video size
   - Touch targets maintain minimum size requirements
   - Text remains legible at all sizes

4. **Testing requirements:**
   - Visual regression tests against reference screenshots
   - Interaction tests for all menu navigation
   - Accessibility audits (TalkBack, VoiceOver)
   - Performance: Animations must maintain 60fps

5. **Design assets:** intended location `docs/images/screenshots/controls_*` — **currently absent
   from the repository** (see the note at the top of this section)
   - Implement against the written spec above; it is the authority while the images are missing
   - If the screenshots are restored, compare the implementation against them and keep both in sync
   - If the design evolves, update the written spec in the same change — and the screenshots too,
     once they exist

## Platform-Specific Notes

### Android
- Min SDK: 23 (Marshmallow)
- Uses AndroidX Media3 (androidx.media3.exoplayer)
- Consuming apps must **not** also declare ExoPlayer 2
  (`com.google.android.exoplayer:exoplayer`). Both on the classpath can make
  `androidx.media3.ui.PlayerView` fail to construct with a `ClassCastException` on
  `AspectRatioFrameLayout` — presenting as audio playing with no video, latently and
  non-deterministically. Documented for consumers in
  `docs/api-reference/getting-started.md` and `README.md` (issue #108)
- Requires INTERNET and ACCESS_NETWORK_STATE permissions
- Chromecast requires Google Play Services

### iOS
- Min iOS: 13.0 (Swift concurrency; Flutter 3.44+ dropped iOS 12)
- Plugin supports both Swift Package Manager (`ios/zmedia_player/Package.swift`) and CocoaPods
- Uses AVPlayer/AVFoundation
- Requires NSAppTransportSecurity configuration for HTTP
- Background audio requires UIBackgroundModes in Info.plist
- FairPlay requires valid certificate from Apple

## Documentation Structure

- **`docs/api-reference/`** - User-facing API documentation and guides
- **`docs/implementation/`** - Architecture, testing, security documentation
- **`docs/summary/`** - Project status, metrics, feature lists
- **`docs/releases/`** - Per-release notes
- **`example/`** - Full-featured demo app with all capabilities; it is documentation too — the
  snippets in `README.md` and `docs/` must match what `example/lib` actually does

Keeping all of the above in sync with the code is mandatory on every change — see
[Required Documentation Updates](#required-documentation-updates).

## Development Workflow

1. Make changes in `lib/src/` or native code
2. Run `flutter analyze` to check for issues
3. Write/update tests in `test/`
4. Run `flutter test` to verify
5. Test in example app: `cd example && flutter run`
6. Update the docs in the same change: `README.md`, `AGENTS.md`, every affected file under
   `docs/`, `CHANGELOG.md`, and `example/README.md` — see
   [Required Documentation Updates](#required-documentation-updates) above. This applies to any
   code, example, data-contract, or feature change, not only to "if adding features", and it is
   part of the change, not follow-up work.
7. Run the verification greps from that section for every identifier you added, renamed, or
   removed, and fix every stale hit
8. Ensure no breaking changes to public API (or, if the change is intentionally breaking,
   document it under `CHANGELOG.md`'s `BREAKING` section per step 6)

## Branching Strategy

### Main Branch
- **main** - Production-ready code (protected)
- All feature branches are created from and merged back to main
- Requires passing CI checks and code review before merge

### Git Configuration (CRITICAL)

**⚠️ IMPORTANT: Commit Ownership**

All commits MUST be owned by the local GitHub user, never by automated tools or AI assistants.

#### First-Time Setup

```bash
# Set your GitHub username and email (one-time setup)
git config --global user.name "Your Name"
git config --global user.email "your.email@example.com"

# Verify configuration
git config --global user.name
git config --global user.email

# Ensure commits are signed (recommended)
git config --global commit.gpgsign true  # if you have GPG key
```

#### Verify Before Every Commit

```bash
# Check current Git identity
git config user.name
git config user.email

# If these show incorrect values, fix them:
git config user.name "Your Name"
git config user.email "your.email@example.com"
```

**❌ NEVER commit as:**
- Claude <noreply@anthropic.com>
- Any automated user
- Generic/placeholder names

**✅ ALWAYS commit as:**
- Your actual GitHub username and email
- The account that will push to the repository

### Automated Branch Creation for PLAN.md Tasks

For each task in PLAN.md, create a feature branch from main following this workflow:

#### Branch Naming Convention

**Format:** `feat/<ticket-title>` (kebab-case, lowercase)

**Examples:**
- "Material Design 3 controls" → `feat/material-design-3-controls`
- "Quality/Resolution selection UI" → `feat/quality-resolution-selection-ui`
- "Settings bottom sheet with animations" → `feat/settings-bottom-sheet-animations`

**Prefix by Type:**
- `feat/` - New features from PLAN.md
- `fix/` - Bug fixes
- `docs/` - Documentation updates
- `chore/` - Refactoring, maintenance
- `test/` - Test additions

#### Creating Branch for a PLAN.md Task

```bash
# 1. Ensure you're on main and up to date
git checkout main
git pull origin main

# 2. Create branch for task (example: Phase 2 Material Design 3 controls)
git checkout -b feat/material-design-3-controls

# 3. Push branch to remote
git push -u origin feat/material-design-3-controls

# 4. Verify your Git identity before making commits
git config user.name   # Should show YOUR name
git config user.email  # Should show YOUR email
```

#### Batch Branch Creation Script

Create `scripts/create_plan_branches.sh` for creating multiple branches:

```bash
#!/bin/bash
# Create all branches for a PLAN.md phase
# Usage: ./scripts/create_plan_branches.sh 2

PHASE=$1

# Verify Git identity first
echo "Git User: $(git config user.name) <$(git config user.email)>"
read -p "Is this correct? (y/n) " -n 1 -r
echo
if [[ ! $REPLY =~ ^[Yy]$ ]]; then
  echo "Please configure Git with your credentials first:"
  echo "  git config user.name 'Your Name'"
  echo "  git config user.email 'your.email@example.com'"
  exit 1
fi

# Ensure on main
git checkout main
git pull origin main

# Phase 2 UI/UX Enhancement tasks
if [ "$PHASE" = "2" ]; then
  branches=(
    "feat/quality-resolution-selection-ui"
    "feat/audio-track-selection-ui"
    "feat/subtitle-controls-enhancement"
    "feat/speed-controls-enhancement"
    "feat/settings-bottom-sheet-animations"
    "feat/reusable-component-extraction"
    "feat/material-design-3-controls"
    "feat/cupertino-controls"
    "feat/adaptive-widget-selection"
    "feat/fullscreen-widget-variants"
    "feat/custom-controls-base-class"
    "feat/buffering-indicator-enhancement"
    "feat/error-overlay-enhancement"
    "feat/status-badges-indicators"
    "feat/visual-feedback-enhancements"
    "feat/media-theme-design-system"
    "feat/typography-scale"
    "feat/spacing-layout-tokens"
    "feat/animation-library"
    "feat/icon-set-standardization"
    "feat/accessibility-features-basic"
  )

  for branch in "${branches[@]}"; do
    echo "Creating branch: $branch"
    git checkout -b "$branch" main
    git push -u origin "$branch"
    git checkout main
  done

  echo "✅ Created ${#branches[@]} branches for Phase $PHASE"
fi
```


#### Development Workflow for PLAN.md Tasks

```bash
# 1. Pick a task from PLAN.md
# Example: Phase 2, Week 3-4: "Material Design 3 controls"

# 2. Verify your Git identity (CRITICAL)
git config user.name   # Must show YOUR name
git config user.email  # Must show YOUR email

# 3. Create and switch to feature branch
git checkout -b feat/material-design-3-controls main

# 4. Implement the task following PLAN.md specifications
# (Write code, create files, etc.)

# 5. Stage changes
git add lib/src/widgets/controls/material_controls.dart
git add lib/src/widgets/components/

# 6. YOU create the commit (not automated tools)
git commit -m "feat: implement Material Design 3 controls

- Create MaterialMediaControls widget with M3 design language
- Implement Material 3 components (seek bar, buttons, sheets)
- Add Material color scheme integration
- Add elevation and shadows per M3 spec
- Integrate with Material ThemeData

Implements: Phase 2, Week 3-4 task from PLAN.md"

# 7. Verify commit author BEFORE pushing
git log -1 --format="%an <%ae>"
# Should show YOUR name and email, NOT Claude's

# 8. If commit author is wrong, amend it:
git commit --amend --reset-author

# 9. Push to remote
git push -u origin feat/material-design-3-controls

# 10. Create pull request (YOU create it, not automated)
gh pr create --title "feat: Material Design 3 controls" \
  --body "## Summary
Implements Material Design 3 controls widget from Phase 2, Week 3-4 of PLAN.md.

## Changes
- MaterialMediaControls widget with M3 design
- Material-specific components
- Theme integration
- Accessibility compliance

## Testing
- Tested on Android devices
- Material theme switching verified
- Accessibility with TalkBack tested

Closes #[issue-number] (if applicable)"

# 11. After merge, clean up
git checkout main
git pull origin main
git branch -d feat/material-design-3-controls
```

### Tasks and Plan

For each completed task in PLAN.md, you MUST update the following:

#### 1. Mark Tasks as Complete
Check the box next to the task and all its sub-tasks to mark them as completed in PLAN.md.

#### 2. Update PLAN.md Metadata (REQUIRED)
After completing ANY task, always update the metadata section at the top of PLAN.md:

```markdown
**Last Updated:** [Current Date in format: Month DD, YYYY]
**Current Phase:** Phase X - [Phase Name] (Week Y [Status] - Z%)
```

**Examples:**
- `**Last Updated:** November 29, 2025`
- `**Current Phase:** Phase 2 - UI/UX Enhancement (Week 5 Complete - 68%)`

**Update triggers:**
- ✅ After completing a task or sub-task
- ✅ After updating progress percentages
- ✅ After adding/modifying deliverables
- ✅ After creating/modifying files listed in PLAN.md

#### 3. Update Progress Tracking
Update the following sections when applicable:
- Phase completion percentage in the progress table
- File counts in "Files Created" sections
- Task counts (e.g., "14/22 tasks complete")
- Overall completion percentage

**Example workflow:**
```bash
# After completing "Visual feedback enhancements" task:
# 1. Mark task as complete with [x]
# 2. Update: Phase 2: 64% → 68%
# 3. Update: Files Created: 10/22 → 15/22
# 4. Update: Last Updated: November 29, 2025
# 5. Update: Current Phase: Phase 2 - UI/UX Enhancement (Week 5 Complete - 68%)
```

#### 4. Document Changes in Files Created/Modified
When you create or modify files as part of task completion:
- Add new files to the "Files Created" list with [x]
- Update the "Files Modified" list with descriptions
- Keep accurate counts of total files created

### Commit Authorship Rules

**✅ CORRECT Commit Process:**
1. Developer writes code locally
2. Developer stages changes: `git add .`
3. Developer creates commit: `git commit -m "..."`
4. Developer verifies authorship: `git log -1 --format="%an <%ae>"`
5. Developer pushes: `git push`

**❌ INCORRECT - DO NOT DO THIS:**
1. ~~AI assistant creates commit automatically~~
2. ~~Commits with Claude's email~~
3. ~~Automated commits without user verification~~
4. ~~Co-authored-by Claude in commit message~~ (unless explicitly requested by user)

**Exception:**
The ONLY time "Co-Authored-By: Claude" should appear is in the automated release workflow (`.github/workflows/release.yml`) which is explicitly designed for that purpose.

### Branch Protection Rules

Configure on GitHub repository settings:

- ✅ Require pull request before merging
- ✅ Require status checks (CI tests, linting, analysis)
- ✅ Require code review (minimum 1 approval)
- ✅ Require branches up to date before merge
- ✅ Require signed commits (recommended)
- ❌ No force push to main
- ❌ No direct commits to main
- ❌ No deletion of main

### Tips for Branch Management

1. **One task = one branch** - Each branch corresponds to one PLAN.md task
2. **Keep branches short-lived** - Merge within 1-3 days
3. **Sync with main regularly** - Rebase/merge main frequently to avoid conflicts
4. **Delete merged branches** - Clean up after PR merge
5. **Verify authorship always** - Check `git log` before pushing
6. **Use conventional commits** - Follow format: `type: description`

### Branch Naming Reference

```bash
# Phase 2 UI/UX Enhancement Examples
feat/quality-resolution-selection-ui      # Week 1-2
feat/audio-track-selection-ui             # Week 1-2
feat/subtitle-controls-enhancement        # Week 1-2
feat/speed-controls-enhancement           # Week 1-2
feat/settings-bottom-sheet-animations     # Week 1-2
feat/reusable-component-extraction        # Week 1-2
feat/material-design-3-controls           # Week 3-4
feat/cupertino-controls                   # Week 3-4
feat/adaptive-widget-selection            # Week 3-4
feat/fullscreen-widget-variants           # Week 3-4
feat/custom-controls-base-class           # Week 3-4
feat/buffering-indicator-enhancement      # Week 5
feat/error-overlay-enhancement            # Week 5
feat/status-badges-indicators             # Week 5
feat/visual-feedback-enhancements         # Week 5
feat/media-theme-design-system            # Week 6
feat/typography-scale                     # Week 6
feat/spacing-layout-tokens                # Week 6
feat/animation-library                    # Week 6
feat/icon-set-standardization             # Week 6
feat/accessibility-features-basic         # Week 6
```

## Commit Verification and Best Practices

### Pre-Commit Checklist

Before EVERY commit, verify:

```bash
# 1. Check Git identity
git config user.name && git config user.email

# 2. Review staged changes
git status
git diff --cached

# 3. Run pre-commit hooks manually (if needed)
pre-commit run

# 4. Run tests
flutter test

# 5. Run analysis
flutter analyze

# 6. Confirm docs moved with the code (see Required Documentation Updates)
#    Every identifier you added/renamed/removed must be consistent across the docs:
grep -rn "<symbol-you-changed>" README.md AGENTS.md CLAUDE.md docs/ example/
#    And the change must be listed under [Unreleased] in CHANGELOG.md:
git diff --cached --name-only | grep -E 'README\.md|AGENTS\.md|CHANGELOG\.md|^docs/'

# 7. Create commit with YOUR credentials
git commit -m "feat: your feature description"

# 8. Verify commit author
git log -1 --format="Author: %an <%ae>"

# 9. If author is wrong, fix immediately
git commit --amend --reset-author
```

### Fixing Incorrect Commit Authorship

If you accidentally commit with wrong author:

```bash
# For the last commit (not yet pushed)
git commit --amend --reset-author

# For multiple commits (not yet pushed)
git rebase -i HEAD~3  # Replace 3 with number of commits
# Mark commits as 'edit', then for each:
git commit --amend --reset-author
git rebase --continue

# For already pushed commits (AVOID if possible)
# Contact repository maintainer for guidance
```

### Conventional Commit Format

All commits should follow this format:

```
<type>: <description>

[optional body]

[optional footer]
```

**Types:**
- `feat:` New feature
- `fix:` Bug fix
- `docs:` Documentation changes
- `style:` Code style (formatting, no logic change)
- `refactor:` Code refactoring
- `perf:` Performance improvement
- `test:` Test additions/changes
- `chore:` Maintenance tasks

**Examples:**

```bash
# Simple feature
git commit -m "feat: add quality selection menu"

# With body
git commit -m "feat: implement Material Design 3 controls

- Add MaterialMediaControls widget
- Implement M3 design language
- Add theme integration

Implements Phase 2, Week 3-4 from PLAN.md"

# Breaking change
git commit -m "feat!: refactor MediaControls API

BREAKING CHANGE: MediaControls now requires theme parameter
See migration guide for details"
```

## Release Workflow

ZMedia Player uses automated semantic versioning with customizable release notes generation.

### Creating a Release

#### Option 1: GitHub Actions UI (Recommended)
1. Go to **Actions** → **Release** workflow
2. Click **Run workflow**
3. Select options:
   - **Version bump**: `auto` (detect from commits) or `major`/`minor`/`patch`
   - **Manual version**: Optional - specify exact version (e.g., `1.2.3`) to override version bump
   - **Pre-release**: `none` (stable) or `alpha`/`beta`/`rc`
   - **Dry run**: Test without creating actual release
4. Click **Run workflow**

#### Option 2: GitHub CLI
```bash
# Stable release (auto-detect version)
gh workflow run release.yml --ref main -f version_bump=auto -f pre_release=none

# Manual version (overrides version_bump)
gh workflow run release.yml --ref main -f manual_version=1.2.3 -f pre_release=none

# Pre-release (beta)
gh workflow run release.yml --ref main -f version_bump=minor -f pre_release=beta

# Manual version with pre-release
gh workflow run release.yml --ref main -f manual_version=2.0.0 -f pre_release=beta

# Dry run (test only)
gh workflow run release.yml --ref main -f version_bump=auto -f dry_run=true
```

### Semantic Versioning

The workflow uses **conventional commits** to automatically determine version bumps:

- `feat:` → MINOR version bump (new features)
- `fix:` → PATCH version bump (bug fixes)
- `perf:` → PATCH version bump (performance)
- `BREAKING CHANGE:` → MAJOR version bump (breaking changes)
- `docs:`, `style:`, `test:`, `chore:` → No version bump

**Example commits:**
```bash
# Feature (bumps MINOR)
git commit -m "feat: Add Chromecast support for Android"

# Bug fix (bumps PATCH)
git commit -m "fix: Resolve memory leak in MediaController"

# Breaking change (bumps MAJOR)
git commit -m "refactor!: Remove deprecated autoLoop parameter

BREAKING CHANGE: The autoLoop parameter has been removed.
Use repeatMode: MediaRepeatMode.all instead."
```

### Release Process

Releasing is **two workflows**, and the split is the point: nothing is tagged or published
until the version bump is on `main`.

**Phase 1 — `release.yml` ("Release", manually dispatched):**

1. **Commit Analysis**: analyzes non-merge commits since the latest tag
2. **Version Calculation**: semantic versioning (or `manual_version` if specified)
3. **Pre-flight guard**: fails immediately if `v{version}` already exists — before any branch
   is pushed or PR opened
4. **Quality gates**: `dart format --set-exit-if-changed`, `flutter analyze`, `flutter test`
   (the same gates as `ci.yml`, so a release can never ship a commit CI would reject)
5. **Version Bump**: updates `pubspec.yaml` and `ios/zmedia_player.podspec` — each edit
   verified, failing loudly rather than shipping a stale version. `README.md` is not touched;
   its badges update themselves
6. **Changelog**: `scripts/promote_changelog.py` closes the hand-written `[Unreleased]`
   section as `## [X.Y.Z] - <date>` and opens a fresh empty `[Unreleased]` above it
7. **Release Branch + PR**: pushes `release/vX.Y.Z` and opens the bump PR with auto-merge
   enabled

**Phase 2 — `release-publish.yml` ("Publish Release", automatic):**

8. Triggered by a push to `main` that changes `pubspec.yaml` (i.e. the bump PR merging),
   by an **hourly reconciliation cron**, or by manual dispatch
9. **Git Tag**: annotated `v{version}` on **main's own commit**
10. **GitHub Release**: body rendered from that version's `CHANGELOG.md` section

It publishes only when `pubspec.yaml`'s version is untagged **and** `CHANGELOG.md` has a
matching `## [X.Y.Z]` section — proof that `release.yml` prepared it. A hand-edited or
mid-development version bump is therefore never published by the cron.

**Why the cron exists.** A push made with `GITHUB_TOKEN` does not trigger workflows. When
`RELEASE_PAT` is unset, the bump PR is created and merged by `app/github-actions`, so the push
trigger never fires — v0.4.0 had to be published by hand for exactly this reason. A scheduled
run is not subject to that restriction, so the hourly check completes any prepared release on
its own. Setting `RELEASE_PAT` makes the push trigger work and reduces the cron to a no-op
safety net.

**Why two phases.** Phase 1 used to tag the `release/vX.Y.Z` branch and then squash-merge it,
so the tagged commit existed on no branch — `git describe` was unusable anywhere in the
release path — and the release shipped whether or not the PR merged. Four of six bump PRs
were closed unmerged (#51, #54, #59, #61), which is why `CHANGELOG.md` has no `[0.2.3]` or
`[0.2.4]` entry although both tags exist. A release now exists if and only if `main` carries
its version bump.

**Branch Protection Compatibility:**

- Phase 1 opens a PR instead of pushing to `main`, so required status checks run on the bump
- Auto-merge is enabled on that PR; it merges itself once checks pass, which fires phase 2
- If auto-merge or PR creation is blocked (org policy / missing `RELEASE_PAT`), the run warns
  loudly and **nothing is released** — merge the PR manually to publish

**Post-Release Steps:**

1. Merge the bump PR (automatic when auto-merge is enabled)
2. `release-publish.yml` tags `main` and publishes the release — no manual step
3. The release branch is deleted by the auto-merge
4. To publish a bump that landed some other way, dispatch **Publish Release** manually; it
   no-ops when the version is already tagged

**Manual Version Override:**

- If `manual_version` is specified (e.g., `1.2.3`), it overrides automatic version calculation
- Manual version must follow MAJOR.MINOR.PATCH format
- Allows creating releases without new commits (useful for hotfixes or corrections)
- Pre-release suffixes are still applied if `pre_release` is set

**Files Updated During Release:**

- `pubspec.yaml` - Package version
- `CHANGELOG.md` - `[Unreleased]` promoted to the released version (see
  `scripts/promote_changelog.py`); a fresh empty `[Unreleased]` is left at the top
- `ios/zmedia_player.podspec` - CocoaPods version metadata

`README.md` is **not** touched by a release. Both badges are self-updating: the release badge
is a shields `github/v/release` badge, and the tests badge is a shields `endpoint` badge fed by
`ci.yml` on every push to `main` (it writes `badges/tests.json` on an orphan `badges` branch).
The release used to rewrite the tests count with `sed`, which only took effect when a bump PR
actually merged — the count was stale by 283 at v0.3.0.

Every one of these edits is verified after it is made; the workflow fails rather than
shipping a file it did not actually change.

**Release Branch:**

- Created as `release/vX.Y.Z` (e.g., `release/v1.2.3`)
- Contains exactly one commit: `chore(release): bump version to X.Y.Z`
- Deleted automatically when the bump PR merges
- **Not** the tag source any more — the tag is cut from `main` after the merge

### Pre-releases

Create pre-release versions for testing:

```bash
# Alpha (early development)
gh workflow run release.yml --ref main -f pre_release=alpha

# Beta (feature complete)
gh workflow run release.yml --ref main -f pre_release=beta

# Release Candidate (final testing)
gh workflow run release.yml --ref main -f pre_release=rc
```

Pre-release versions: `v1.2.0-alpha.1`, `v1.2.0-beta.1`, `v1.2.0-rc.1`

### Version History

All versions are preserved:

- ✅ Git tags (never deleted)
- ✅ GitHub releases (permanent)
- ✅ CHANGELOG.md (complete history)
- ✅ Git repository (install any version via Git reference)

> **Note**: Package is currently distributed via GitHub releases. pub.dev publishing is planned for future releases.

### Customizing Release Notes

Edit `.github/workflows/release.yml` to customize:

- Changelog format
- Sections and categories
- Commit filtering
- Release body template

See `.github/RELEASE_PLAN.md` for comprehensive release documentation.
