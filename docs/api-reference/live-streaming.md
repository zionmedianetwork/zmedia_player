# Live Streaming Guide

Complete guide to implementing live streaming with ZMedia Player.

---

## Overview

ZMedia Player plays live HLS and DASH manifests through the same `load()` path as VOD
content — set `MediaItem.isLive: true` and load the live manifest URL. Live playback quality
(live-edge behavior, seekable/DVR window, buffering, latency, and adaptive bitrate switching)
is governed entirely by the native player's own defaults for the manifest you give it —
ExoPlayer/Media3 on Android, AVPlayer on iOS — not by any configuration this package applies
on top.

> **`HlsConfig` and `DashConfig` are now partially wired to native code.** `MediaConfig.hlsConfig`
> / `MediaConfig.dashConfig` cross the platform channel and native reads a subset of their
> fields — see the table below for exactly which:
>
> | Field | Wired? | Android | iOS |
> |---|---|---|---|
> | `enableDvr` | **Yes** | Dart-side gate: `MediaPlayer.isSeekable`/`seekTo` reject seeking on a live item unless set (see [Seeking and live-edge detection](#seeking-and-live-edge-detection)). Native-side: once set, the current `Timeline.Window.durationMs` (the DVR window length) is reported as `PlaybackState.duration`, re-derived on every `onTimelineChanged` since a live window grows over time. Does not change what ExoPlayer itself does with the live window otherwise. | Same Dart-side gate; native derives the same window-length duration from `AVPlayerItem.seekableTimeRanges` (re-checked on every position tick, since `AVPlayerItem.duration` is indefinite for a live item and never fires the usual duration KVO) |
> | `liveLatency` | **Yes** | `MediaItem.LiveConfiguration.setTargetOffsetMs` — a **join target, not a maintained one**: it decides where playback starts (and where a seek-to-live lands), and is then left alone. ExoPlayer does *not* drift playback speed toward it, because this package supplies no speed bounds and Media3 forces unit speed when neither the `MediaItem` nor the manifest does — see [Is `liveLatency` maintained on Android?](#is-livelatency-maintained-on-android-no) below. See also [Manifest time-anchor defect](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency): a manifest whose unix-time anchor disagrees with its own segment timeline silently defeats even the join target on Android/DASH | `AVPlayerItem.configuredTimeOffsetFromLive` (iOS 14+ only — no effect on iOS 13) governs the join position, honored once when playback starts (or on a seek to the live edge). This package also sets `automaticallyPreservesTimeOffsetFromLive = true`, an independent AVFoundation setting that controls whether the player skips forward to restore the cushion after a rebuffer; `true` means it does, so the configured cushion is **maintained** after every rebuffer instead of drifting away (see [dartdoc on `HlsConfig.liveLatency`](../../lib/src/models/streaming_config.dart) for the full trade-off — the cost is a visible forward skip right after each rebuffer, and there is no way to opt out of it) |
> | `enableAdaptiveBitrate` | **Yes (Android only)** | `DefaultTrackSelector` — `false` forces a single fixed track instead of ABR | Not honored — AVPlayer has no API to disable ABR |
> | `maxBitrate` | **Yes** | `DefaultTrackSelector.setMaxVideoBitrate` | `AVPlayerItem.preferredPeakBitRate` |
> | `minBitrate` | **Yes (Android only)** | `DefaultTrackSelector.setMinVideoBitrate` | Not honored — no faithful AVPlayer equivalent |
> | `streamingFormat` (on `MediaItem`, not on the streaming config) | **Yes** | Selects which of `hlsConfig`/`dashConfig` applies, and which Media3 `MediaSource` is built (`HlsMediaSource`/`DashMediaSource`/`ProgressiveMediaSource`), overriding URL inference | Selects which of `hlsConfig`/`dashConfig` applies, and whether the HLS manifest is parsed for quality tracks |
> | `enableLiveStream` | Deprecated | Not read by native. OR'd into `MediaPlayer.isLive` on the Dart side only — use `MediaItem.isLive` instead | Same |
> | `bitrateStrategy`, `enableAutoQualitySwitch`, `qualitySwitchThreshold`, `enableBandwidthEstimation` | No | Not read by either platform — see `StreamingConfig`'s dartdoc | Same |
>
> `HlsConfig.streamingHeaders`/`DashConfig` prefetch/MPD-caching fields (`enableSegmentPrefetch`,
> `maxPrefetchSegments`, `enableMpdCaching`, `mpdCacheExpiration`) never had an honest native
> implementation and were removed rather than shipped as silent no-ops — use `MediaItem.httpHeaders`
> for headers (see [below](#custom-headers-for-authenticated-live-manifests)) and
> `AdaptiveCacheConfig` for segment caching instead.
>
> **Reloading with a changed config actually takes effect — on every load path.**
> `MediaPlayer.load()`, `setPlaylist()` and `skipToIndex()` each carry the current
> `MediaConfig` snapshot (including `hlsConfig`/`dashConfig`) with every call, not only at
> `initialize()`/`updateConfig()` time — so toggling `enableDvr`/`liveLatency`/the bitrate
> bounds and loading again is honored immediately, whether you reload a single `MediaItem` or
> load/advance a playlist. `skipToNext`, `skipToPrevious` and playlist auto-advance on
> completion all route through `skipToIndex`, so they carry it too. Native replaces its stored
> config from the snapshot before any config-dependent work; the key is optional on the native
> side, so an older native build simply ignores it and behaves as before.
>
> One nuance for playlists: re-issuing the *same* playlist is not a way to force a reload.
> `setPlaylist` skips the load entirely when the item at `startIndex` is the item already
> loaded and still in progress (see
> [Extending a playlist in place](player-api.md#extending-a-playlist-in-place)). The new
> config snapshot is still stored in that case — the next real load uses it — but the item
> keeps playing with the streaming config it was loaded under. Call `updateConfig()` to apply
> a config change to live playback immediately, or `load()` on the item to apply it *and*
> reload.

`StreamingService` (`lib/src/services/streaming_service.dart`) is a related but separate,
**Dart-only** helper for bandwidth-based quality-track *recommendation* math (moving-average
bandwidth, threshold-based track selection). It is not connected to the native
`bandwidthStream` or to `setQualityTrack` automatically — see
[Monitoring connection quality](#monitoring-connection-quality) below for what wiring it
actually requires.

---

## Table of Contents

- [What actually works today](#what-actually-works-today)
- [Loading a live stream](#loading-a-live-stream)
- [Choosing which streaming config applies (`streamingFormat`)](#choosing-which-streaming-config-applies-streamingformat)
- [Seeking and live-edge detection](#seeking-and-live-edge-detection)
- [Knowing which timeline `position` is on](#knowing-which-timeline-position-is-on)
- [Stall watchdog for live streams](#stall-watchdog-for-live-streams)
- [Is `liveLatency` maintained on Android? (No.)](#is-livelatency-maintained-on-android-no)
- [Manifest time-anchor defect (`liveEdgeOffset` and `liveLatency`)](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency)
- [Monitoring connection quality](#monitoring-connection-quality)
- [Complete example](#complete-example)
- [Troubleshooting](#troubleshooting)

---

## What actually works today

### Platform support

| Feature | Android | iOS |
|---------|---------|-----|
| HLS live playback | Yes (Media3 default live handling) | Yes (AVPlayer default live handling) |
| DASH live playback | Yes (Media3) | **No** — AVPlayer/AVFoundation has no MPEG-DASH support at all, regardless of configuration |
| Seeking within the live window | Whatever the manifest itself allows (its sliding window / `EXT-X-PLAYLIST-TYPE`) | Same |
| `enableDvr` (this package's own seek gate) | `MediaPlayer.isSeekable`/`seekTo` reject seeking on a live item unless `enableDvr: true` | Same |
| DVR window duration (`controller.duration` for a live item) | Reported once `enableDvr: true` — the live window's current known length, re-derived as it grows; `0`/unknown when DVR is off | Same, derived from `seekableTimeRanges` |
| `liveLatency` target | Wired as a **join target only** — honored at start and on a seek to the live edge, then not actively maintained ([why](#is-livelatency-maintained-on-android-no)). On a DASH manifest with an inconsistent time anchor, even the join target is defeated — see [below](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency) | Wired on iOS 14+ — `configuredTimeOffsetFromLive` for the join position, honored once at start/seek, plus `automaticallyPreservesTimeOffsetFromLive = true` so it is also **restored** after every rebuffer, via a visible forward skip. This is the one platform where the cushion is genuinely re-established after a stall (see the wiring table above) |
| `maxBitrate` cap | Wired — `DefaultTrackSelector` | Wired — `preferredPeakBitRate` |
| `enableAdaptiveBitrate: false` / `minBitrate` | Wired — `DefaultTrackSelector` | Not honored — no faithful AVPlayer API |
| Adaptive bitrate for HLS | ExoPlayer's own track selection, constrained by `maxBitrate`/`minBitrate` when set | AVPlayer's own track selection, capped by `maxBitrate` when set |

Because DASH has no iOS path at all, a DASH manifest should only ever be loaded on Android in
your own platform-branching logic. Note that an app doing exactly this — HLS on iOS, DASH on
Android — must configure **both** `hlsConfig` and `dashConfig`; see
[Choosing which streaming config applies](#choosing-which-streaming-config-applies-streamingformat).

---

## Loading a live stream

```dart
import 'package:zmedia_player/zmedia_player.dart';

final controller = MediaController.create();

final liveStream = MediaItem(
  id: 'live_hls',
  title: 'Live Event',
  url: 'https://your-cdn.com/live/stream.m3u8',
  isLive: true, // metadata only — does not change native playback behavior
);

await controller.load(liveStream);
await controller.play();
```

DASH is the same shape, Android only:

```dart
final liveStream = MediaItem(
  id: 'live_dash',
  title: 'Live Event',
  url: 'https://your-cdn.com/live/stream.mpd',
  isLive: true,
);
```

If your manifest URL does not end in `.m3u8`/`.mpd` (CDN rewrite, signed URL, extension-less
endpoint), add `streamingFormat:` so the right streaming config is applied — see
[Choosing which streaming config applies](#choosing-which-streaming-config-applies-streamingformat).

### Custom headers for authenticated live manifests

`MediaItem.httpHeaders` is the **only** header path that is actually wired to native `load()`.
`StreamingConfig` has no headers field of its own — it was removed (it was never read by
native) — and `MediaConfig.httpHeaders` is deprecated and inert for the same reason: it is
serialized onto the `config` payload but neither Android nor iOS ever reads
`config["httpHeaders"]` (both read `mediaItem["httpHeaders"]`). Use `MediaItem.httpHeaders`
for authenticated manifest/segment requests:

```dart
final liveStream = MediaItem(
  id: 'live_event',
  title: 'Live Event',
  url: 'https://your-cdn.com/live/stream.m3u8',
  isLive: true,
  httpHeaders: const {
    'Authorization': 'Bearer YOUR_TOKEN',
    'X-Session-ID': 'session_123',
  },
);
```

**Every entry is sent, on both platforms.** Android applies the whole map as
`DefaultHttpDataSource.Factory`'s default request properties in a single call; iOS applies it
as `AVURLAssetHTTPHeaderFieldsKey`. Android previously called
`setDefaultRequestProperties` once per entry, and because that method *replaces* rather than
merges, only the **last** header of the map reached the wire — so the example above would have
sent `X-Session-ID` but not `Authorization` (issue #127). iOS was never affected. A source-text
guard (`test/native_contract/android_http_headers_test.dart`) now fails the suite if the
per-entry call pattern comes back.

The same headers also authenticate the **notification-artwork** frame extraction, which opens
its own connection to the media URL when the item has no `artworkUrl` (they previously did
not reach it, so artwork silently never appeared for an authenticated stream — see
[Models](models.md#mediaitem)). They are never sent to an `artworkUrl` fetch.

> iOS additionally converts a `Cookie` header into `AVURLAssetHTTPCookiesKey` cookies (and
> drops the header) so signed-cookie auth survives AVFoundation's out-of-process requests —
> see `MediaPlayerManager.swift`.

---

## Choosing which streaming config applies (`streamingFormat`)

Exactly one of `MediaConfig.hlsConfig` / `MediaConfig.dashConfig` applies to a given
`MediaItem`, and it decides whether `enableDvr`, `liveLatency` and the bitrate bounds reach
the player at all. Which one applies follows the item's **resolved streaming format**
(`MediaItem.resolvedStreamingFormat`):

1. **`MediaItem.streamingFormat`, if you set it** — `StreamingFormat.hls`,
   `StreamingFormat.dash` or `StreamingFormat.progressive`. An explicit value always wins,
   on the Dart side and on both native platforms.
2. **Otherwise, inference from the URL's *path*.** The query string and fragment are stripped
   first, then the path is matched case-insensitively with `endsWith`: `.m3u8` → HLS, `.mpd` →
   DASH, anything else → progressive. A malformed URL never throws; it resolves to
   progressive.

Because the match is `endsWith` on the path, a signed URL such as
`…/manifest.mpd?token=abc.m3u8` resolves to DASH, and a rewritten path such as
`/hls.m3u8-archive/eu/manifest.mpd` resolves to DASH rather than HLS. (Before v0.3.1 the rule
was `url.contains('.m3u8')` tested before `url.contains('.mpd')`, which got both of those
wrong.)

Set `streamingFormat` explicitly whenever your URL is not self-describing — a CDN rewrite, a
signed URL whose path is masked, or an extension-less manifest endpoint:

```dart
final liveStream = MediaItem(
  id: 'live_dash',
  title: 'Live Event',
  // Nothing in this path says "DASH"; say so explicitly.
  url: 'https://your-cdn.com/live/eu/primary?token=abc',
  isLive: true,
  streamingFormat: StreamingFormat.dash,
);
```

`StreamingFormat.progressive` is also meaningful as an explicit value: it opts an item out of
every streaming config, even if its URL ends in `.m3u8`/`.mpd`.

### The two configs are never cross-applied

If your backend serves **HLS to one platform and DASH to another** (a common setup: `.m3u8`
for iOS, `.mpd` for Android), you must set **both** `hlsConfig` and `dashConfig`. Setting only
`hlsConfig` leaves DASH items with *no* streaming config at all, so `enableDvr` is `false`
there — which in turn makes the item non-seekable and suppresses the live-window duration:

```dart
final controller = MediaController.create(
  config: const MediaConfig(
    hlsConfig: HlsConfig(enableDvr: true, liveLatency: Duration(seconds: 6)),
    dashConfig: DashConfig(enableDvr: true, liveLatency: Duration(seconds: 6)),
  ),
);
```

The package deliberately does *not* fall back to `hlsConfig` for a DASH item — silently
applying an HLS config to a DASH stream would just replace one invisible surprise with
another. Instead, in **debug builds only**, loading a live item that resolves to a format
whose config is `null` logs a one-time warning per format, e.g.:

```text
MediaPlayer(player_1): WARNING - live item "live_dash" resolved to StreamingFormat.dash
(inferred from its URL), but MediaConfig.dashConfig is null. enableDvr therefore falls back
to false, so this stream is not seekable (MediaPlayer.isSeekable == false, seekTo throws
InvalidStateException) and no live-window duration is reported. To enable DVR, pass
dashConfig: DashConfig(enableDvr: true, ...) ...
```

The warning is compiled out of release builds and logged at most once per resolved format per
player instance, so reloading a misconfigured item does not spam the log.

---

## Seeking and live-edge detection

This package rejects `seekTo` outright on a live item unless DVR is explicitly enabled — set
`enableDvr: true` on whichever streaming config matches the item's
[resolved streaming format](#choosing-which-streaming-config-applies-streamingformat)
(`HlsConfig` for HLS, `DashConfig` for DASH):

```dart
final controller = MediaController.create(
  config: const MediaConfig(hlsConfig: HlsConfig(enableDvr: true)),
);
```

`MediaPlayer.isSeekable` reflects this: `false` for a live item unless `enableDvr` was set on
the config that matched its resolved streaming format at `load()` time (see `dvrEnabled`). This is purely a
Dart-side gate — how *far* you can actually seek, once allowed through, still depends entirely
on the manifest's own live window (its sliding window / `EXT-X-PLAYLIST-TYPE` for HLS, its DASH
`timeShiftBufferDepth`); this package does not extend or shrink that window itself.

With `enableDvr: true`, `controller.duration` for a live item is the DVR window's current
known length (not the total time the stream has been broadcasting, which is unbounded) —
expect it to grow over time as more of the window becomes available, and treat `0`/unknown as
"nothing known about the window yet" rather than "the stream just started." Without
`enableDvr: true`, duration stays unreported (`0`) for a live item, matching `isSeekable ==
false`. `controller.position` is always reported relative to the *start* of that window on both
platforms (Android's `ExoPlayer.getCurrentPosition()` is window-relative already; iOS
translates `AVPlayerItem.currentTime()`, which is on an absolute timeline, into the same
window-relative unit), so `position` and `duration` share the same zero point and
`controller.duration` works as a "jump to live edge" target on both platforms.

> **That window-relative basis has a cost.** Because the window *start* also slides forward,
> a playhead healthily riding the live edge reports a roughly **constant** `position` — which
> is indistinguishable, from `position` alone, from a genuinely frozen playhead. Do not build
> a stall detector on `position`. Use `liveEdgeOffset` / `positionBasis` instead; see
> [Stall watchdog for live streams](#stall-watchdog-for-live-streams).

```dart
// Seek back 30 seconds, if the manifest's live window covers it
await controller.seekTo(controller.position - const Duration(seconds: 30));

// Jump to the current live edge (the end of the current duration)
await controller.seekTo(controller.duration);
```

### How far behind the live edge am I?

Do **not** compute this yourself from `duration - position`. That arithmetic only
works when `enableDvr: true` (otherwise `duration` is `0`), and it measures the
end of the *known window*, which is not always the live edge. The package asks
the platform directly instead:

```dart
// Native-sourced, updated on the same ~500ms tick as position.
final Duration? behind = controller.liveEdgeOffset;  // null for VOD
final bool atEdge = controller.isAtLiveEdge;         // false for VOD
```

| API | Type | Value |
|-----|------|-------|
| `controller.liveEdgeOffset` / `player.liveEdgeOffset` / `state.liveEdgeOffset` | `Duration?` | Distance behind the live edge. `null` for VOD, and for a live item the platform cannot answer for yet. Reported for live streams **with and without** `enableDvr`. |
| `controller.isAtLiveEdge` / `player.isAtLiveEdge` / `state.isAtLiveEdge` | `bool` | `liveEdgeOffset <= PlaybackState.defaultLiveEdgeTolerance`. Always `false` when the offset is `null`. |
| `state.isAtLiveEdgeWithin(tolerance)` | `bool` | Same test with a caller-supplied tolerance. |
| `controller.publishedLiveEdgeOffset` / `player.publishedLiveEdgeOffset` / `state.publishedLiveEdgeOffset` | `Duration?` | **Cross-platform** distance from the *published* live edge (issue #120). Signed, `null` when unknowable. See [`publishedLiveEdgeOffset`](#publishedliveedgeoffset-comparable-across-platforms). |
| `state.isAtPublishedLiveEdgeWithin(tolerance)` | `bool` | `publishedLiveEdgeOffset <= tolerance`; `false` when `null`; a negative value counts as at the edge. There is no default-tolerance getter. |
| `PlaybackState.defaultLiveEdgeTolerance` | `Duration` | **15 seconds.** |

### Platform divergence: this value measures different things

`liveEdgeOffset` is one field name with two different measurement strategies
underneath, and **the two are not comparable** (issue #120):

- **Android** — `Player.getCurrentLiveOffset()` measures distance from the
  *published* live edge, as the manifest's own segment timeline describes it.
  On a standard (non-low-latency) HLS/DASH stream this commonly reads 15-30s
  during perfectly healthy playback, which is exactly why the 15s
  `defaultLiveEdgeTolerance` above is calibrated the way it is.
- **iOS** — end of `AVPlayerItem.seekableTimeRanges.last` minus
  `currentTime()`. During live playback AVPlayer keeps the playhead pinned to
  that end, so the subtraction reads **under one second, with sub-second
  jitter, by construction** — not because iOS plays measurably closer to the
  edge, but because both operands are defined by the same loaded range.

Verified on-device against the same stream (the built-in Unified Streaming
demo channel), Android and iOS side by side: Android held a stable ~18s;
iOS stayed consistently under 1s. Both readings are internally correct for
what each platform's computation actually measures — the defect is that one
name and one tolerance were documented as covering both.

Practical consequences:

1. **`isAtLiveEdge` is effectively always `true` on iOS.** A value pinned near
   zero can never exceed a 15-second tolerance, so `defaultLiveEdgeTolerance`
   and `isAtLiveEdgeWithin(...)` are Android-meaningful and near-degenerate on
   iOS. Treat a `false` reading on iOS as the informative signal — a steady
   `true` there does not mean "riding 15-30s behind the edge" the way it does
   on Android.
2. **Readings are not comparable across platforms.** A host that surfaces
   `liveEdgeOffset` as one number regardless of platform will show wildly
   different figures for identical playback health, and any threshold tuned
   against one platform's numbers will not transfer to the other.
3. **A configured `liveLatency` cushion is invisible to `liveEdgeOffset` on
   iOS.** With `configuredTimeOffsetFromLive` set, the gap AVPlayer maintains
   lives between the seekable range's end and the *published* live edge — a
   quantity outside what `seekableTimeRanges.last - currentTime()` can see.
   Watching `liveEdgeOffset` on iOS will not show that cushion being held or
   eroded; see
   [High latency behind live edge / frequent buffering](#high-latency-behind-live-edge--frequent-buffering)
   for what is actually observable there.

#### `publishedLiveEdgeOffset`: comparable across platforms

Added for issue #120. `liveEdgeOffset` and `isAtLiveEdge` are unchanged; this is
a new, explicitly named, explicitly nullable field for the question
`liveEdgeOffset` cannot answer on iOS: "how far is the viewer from the
*published* live edge, in the same units on both platforms?"

| | Android | iOS |
|---|---|---|
| Source | `Player.getCurrentLiveOffset()`, behind the same #109 sanity guard as `liveEdgeOffset` (a value larger than the live window is discarded) | `configuredTimeOffsetFromLive` when set, else `recommendedTimeOffsetFromLive`, **plus** `seekableTimeRanges.last.end - currentTime()` |
| Rejected / unknown | `null` (no bounded fallback, unlike `liveEdgeOffset`, because the fallback measures a different quantity) | `null` |
| Negative | reported as-is | reported as-is |
| Status | measured | **model-derived, pending on-device validation** |

It is `null` for VOD, before the platform can answer, on older cached native
builds, and whenever it cannot be derived (iOS: not live, no seekable range,
invalid or indefinite times, no valid configured/recommended offset; Android:
unset or rejected by the guard, including a manifest with an inconsistent
time anchor, issue #110). It is **signed and not clamped**, unlike
`liveEdgeOffset`: a small negative is real jitter while the edge advances
between samples, so treat it as "at the edge" (`isAtPublishedLiveEdgeWithin`
does). The iOS value deliberately does **not** use `currentDate()` or the wall
clock, which depend on an optional, possibly wrong `EXT-X-PROGRAM-DATE-TIME`
anchor and on device clock skew.

When to use which:

- **Latency readout, "jump to live" threshold, analytics, anything compared
  across platforms:** `publishedLiveEdgeOffset`. Pick the tolerance from the
  stream's `liveLatency` (for example `liveLatency` plus a few seconds), not
  from `defaultLiveEdgeTolerance`.
- **Stall watchdog, DVR scrub-back detection, the existing LIVE badge:**
  keep using `liveEdgeOffset` / `isAtLiveEdge`; their behaviour is unchanged.
- It is emitted on the same tick as `liveEdgeOffset`, so on iOS it also
  freezes (rather than grows) during a hard stall. It is not a stall signal.

**iOS validation still pending.** The formula assumes AVPlayer holds the
playhead the configured/recommended cushion behind the seekable end. On a
debug iOS build the package prints a rate-limited (every 5 s) line,
`publishedLiveEdgeOffset diag: ...`, with `seekable.last.end`, `currentTime`,
`configuredTimeOffsetFromLive`, `recommendedTimeOffsetFromLive` and the
computed value; it is compiled out of release builds. To validate, load the
demo stream
`https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8` in the
example app's wired-config verification page at `liveLatency` 18 s and again at
45 s, and compare `publishedLiveEdgeOffset` with `liveEdgeOffset` (page rows
side by side) and with Android on the same stream. Expect the iOS value to track
the configured `liveLatency`; if it does not, the formula needs revising before
the field is relied on.

What works identically on both platforms: **DVR scrub-back**. Seeking backward
grows the offset on both, because the playhead moves while the reference point
(seekable end on iOS / published edge on Android) does not.

What does **not** work identically, contrary to what this guide used to claim
(issue #124): a genuinely **frozen playhead** does *not* grow
`liveEdgeOffset` without bound on iOS. The arithmetic would — the seekable
range's end keeps advancing while `currentTime()` does not — but the value is
computed and emitted only from inside `AVPlayer.addPeriodicTimeObserver`'s
block, and that observer stops firing when time stops progressing. During a
hard stall on iOS the offset is therefore never sampled, and the last value
delivered to Dart simply freezes. On Android the offset really does grow
without bound, because position events keep being emitted while
`playWhenReady && STATE_BUFFERING`. See
[Stall watchdog for live streams](#stall-watchdog-for-live-streams) below for
the three signals a correct watchdog needs as a result.

**Why 15 seconds, and when to change it.** A healthy live player does *not* sit
at an offset of zero. A standard (non-low-latency) HLS or DASH player
deliberately rides roughly three target segment durations behind the edge —
commonly 15-30s — so a tolerance of a second or two would report
`isAtLiveEdge == false` for a perfectly healthy stream and light up a
"jump to live" button that does nothing useful. 15 seconds is the same default
[video.js uses for its equivalent `liveTolerance` option][videojs-live-tolerance],
and it absorbs ordinary edge jitter (an ABR switch, a segment boundary) without
flapping a LIVE badge, while still going `false` once a viewer has scrubbed
meaningfully back into a DVR window. Tighten it for low-latency HLS/DASH, widen
it for long-segment streams:

```dart
final atEdge = controller.state.isAtLiveEdgeWithin(const Duration(seconds: 4)); // LL-HLS
```

[videojs-live-tolerance]: https://videojs.com/guides/live/

Natively, `liveEdgeOffset` comes from `Player.getCurrentLiveOffset()` on Android
**when that value is sanity-checked against the live window and passes** —
falling back to `Timeline.Window.durationMs - Player.getCurrentPosition()`
when the platform-reported value is `C.TIME_UNSET`, **or** when it is larger
than the window's own known duration (impossible by construction, and a real
manifest defect — see
[Manifest time-anchor defect](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency)
below). On iOS it is the end of `AVPlayerItem.seekableTimeRanges.last` minus
`AVPlayerItem.currentTime()`, which is bounded by construction (both operands
share the item's own timeline, with no unix-time anchor involved) and needs no
such check — which is also exactly why it reads under a second during live
playback on iOS; see
[Platform divergence](#platform-divergence-this-value-measures-different-things)
above for what that means in practice. It arrives on the existing
`onPositionChanged` event under the `liveEdgeOffset` key — see
[Events](events.md#onpositionchanged).

```dart
// LIVE badge / "jump to live" affordance
if (controller.isAtLiveEdge)
  const Chip(label: Text('LIVE'))
else
  ElevatedButton(
    onPressed: () => controller.seekTo(controller.duration),
    child: const Text('Go to Live'),
  )
```

---

## Knowing which timeline `position` is on

`PlaybackState.positionBasis` (a `PositionBasis`) reports which timeline
`position` is currently measured against, so a host never has to infer it from
its own `MediaConfig`:

| Value | `position` is measured from | Does a constant `position` mean a stall? |
|-------|-----------------------------|------------------------------------------|
| `PositionBasis.absolute` | The start of the media — a fixed zero point | **Yes** |
| `PositionBasis.liveWindow` | The start of the live/DVR window, which itself slides forward in wall-clock time | **No** — that is what a healthy live edge looks like |

Which value you get, per case:

| Case | Android | iOS |
|------|---------|-----|
| VOD | `absolute` | `absolute` |
| Live, `enableDvr: false` | `liveWindow` | `absolute` |
| Live, `enableDvr: true` | `liveWindow` | `liveWindow` |

The live-without-DVR row genuinely differs by platform, and that is deliberate.
ExoPlayer's `getCurrentPosition()` is window-relative for *any* live item, DVR
or not; on iOS the plugin only translates `AVPlayerItem.currentTime()` into
window-relative units when the DVR window is in play, so without DVR position
stays on the item's own absolute timeline. Each platform reports the basis its
values are actually on — which is precisely why you should branch on
`positionBasis` rather than on your own `enableDvr` flag.

`positionBasis` is `PositionBasis.absolute` between a `load()` and the first
native position event, and on any older cached native build that predates the
field. `state.isPositionWindowRelative` is shorthand for
`positionBasis == PositionBasis.liveWindow`.

---

## Stall watchdog for live streams

This is the pattern the live-edge API exists for. **Sampling `position` and
escalating when it stops advancing is wrong for live streams** — on
`PositionBasis.liveWindow` the playhead and the window start advance together,
so a healthy live edge reports a roughly constant `position` and a naive
watchdog escalates forever (reload -> re-auth -> hard reopen, minting a new
native player every lap).

There is, however, **no single signal that covers every platform and every
class of stall** — an earlier version of this guide claimed `liveEdgeOffset`
alone did, and it does not (issue #124). A correct watchdog carries three:

| # | Signal | Fires for | Blind to |
|---|--------|-----------|----------|
| 1 | `liveEdgeOffset` growing past a threshold | Any Android stall — its offset is referenced to a wall clock, so it widens by construction. An iOS *soft* stall, where media-playlist refreshes still succeed | iOS during healthy playback (pinned under a second — see [Platform divergence](#platform-divergence-this-value-measures-different-things)) and, more importantly, an iOS *hard* stall, where the value is neither emitted nor growing |
| 2 | `position` repeating on `PositionBasis.absolute` | VOD, and live-without-DVR on iOS | Anything on `PositionBasis.liveWindow`, where a constant `position` is healthy playback |
| 3 | **Event staleness** — no `onPositionChanged` arriving at all while the host still intends to play | An iOS hard stall — the case neither of the others sees | A stall where the platform keeps talking, which is Android's behavior by design |

**Why signal 3 is not optional.** iOS drives position from
`AVPlayer.addPeriodicTimeObserver`; the periodic emission
(`emitPositionSnapshot` in `MediaPlayerManager.swift`, which also computes
`liveEdgeOffset`) is called from that observer's block. (It is additionally
called once from a seek's completion — issue #134 — a one-off that follows a
host command, not a heartbeat, and neither platform's periodic tick emits
while paused, so a paused seek never looks like playback progress to a
watchdog that only judges `playing`/`buffering`.) The observer only fires while time is
progressing, so during a hard stall on iOS **nothing is emitted at all**:
`position`, `positionBasis` and `liveEdgeOffset` all freeze at their last
values. `liveEdgeOffset` does not grow there, because it is never sampled.
Android is the opposite: it keeps emitting position events while
`playWhenReady && STATE_BUFFERING`, so its offset visibly grows through a
rebuffer.

**And a native fix on iOS would only be a partial one.** Android's
`Player.getCurrentLiveOffset()` is referenced to a wall clock, so it widens
during any stall whatever the cause. iOS's reference point is the end of
`AVPlayerItem.seekableTimeRanges.last`, which advances only as media-playlist
refreshes succeed. During a soft stall (decode trouble, network still up) that
range keeps advancing, so the offset would grow if it were emitted; during a
total-connectivity-loss stall the refreshes fail too, the range's end stops
moving, and the offset stays constant *even if you emit it*. **Event
staleness, not offset growth, is the correct iOS hard-stall signal**, and it
would remain so even if iOS started emitting position through a stall.

**The watchdog must stay armed while the player reports `buffering`.** A
rebuffer is reported as `PlayerState.buffering` on both platforms
(`Player.STATE_BUFFERING` on Android; `.waitingToPlayAtSpecifiedRate` and
`AVPlayerItemPlaybackStalled` on iOS), so a first guard of
`if (state != PlayerState.playing) { reset(); return; }` disarms the watchdog
at the exact moment the stall becomes visible — and discards the escalation
level it had accumulated. Judge on "does the host still intend to play", i.e.
`playing` **or** `buffering`. A user pause, an idle or completed player and a
reported `error` are all still "not a stall".

```dart
import 'dart:async';
import 'package:zmedia_player/zmedia_player.dart';

/// Escalating stall watchdog that is correct for VOD, live-without-DVR and
/// live-with-DVR alike, on both Android and iOS, because it branches on what
/// the player reports rather than on the app's own config — and because it
/// carries three independent stall signals rather than trusting any one of
/// them to cover every platform.
class LiveStallWatchdog {
  LiveStallWatchdog(
    this.controller, {
    required this.onEscalate,
    this.samplingInterval = const Duration(seconds: 2),
    this.liveEdgeStallThreshold = const Duration(seconds: 45),
  });

  final MediaController controller;
  final void Function(int level) onEscalate;

  /// How often the sampler runs. Every "how many samples" constant below is
  /// expressed in multiples of this.
  final Duration samplingInterval;

  /// Signal 1: escalate once the playhead has fallen this far behind the
  /// live edge.
  ///
  /// Calibrate this against **Android**, where a standard (non-low-latency)
  /// HLS/DASH stream sits 15-30s behind the edge when perfectly healthy. On
  /// iOS `liveEdgeOffset` is pinned under a second during live playback
  /// (issue #120), so this branch effectively never fires there and signals
  /// 2 and 3 carry that platform. Tighten it freely for low-latency streams:
  /// nothing here is clamped to `PlaybackState.defaultLiveEdgeTolerance`.
  final Duration liveEdgeStallThreshold;

  /// Signal 2: how many consecutive samples `position` may repeat, on an
  /// absolute basis, before we call it a stall. 6 x 2s = 12s of no progress.
  static const _absoluteStallSamples = 6;

  /// Signal 3: how many consecutive samples may pass with no native
  /// `onPositionChanged` at all. 3 x 2s = 6s, comfortably longer than the
  /// ~500ms tick both platforms emit while playing.
  static const _silentSamples = 3;

  Timer? _timer;
  StreamSubscription<Duration>? _positionEvents;
  Duration? _lastPosition;
  int _repeats = 0;
  int _silentStreak = 0;
  bool _sawPositionEvent = false;
  int _level = 0;

  void start() {
    stop();
    // Subscribe to the RAW native tick, not to MediaController's change
    // notifications: the controller throttles position-only updates to one
    // per 500ms and drops the rest, and "did an event arrive at all" is
    // exactly the question a throttle can silently answer wrong.
    _positionEvents = controller.player.positionStream.listen((_) {
      _sawPositionEvent = true;
    });
    _timer = Timer.periodic(samplingInterval, (_) => _sample());
  }

  void _sample() {
    // Judge liveness only while the host still INTENDS to play. `buffering`
    // must count: a rebuffer is reported as PlayerState.buffering on both
    // platforms, so treating only `playing` as live would disarm the
    // watchdog at the exact moment a stall starts — and reset the escalation
    // level with it. A user pause, an idle/completed player and a reported
    // error are genuinely not stalls.
    final state = controller.state.state;
    final intendsToPlay =
        state == PlayerState.playing || state == PlayerState.buffering;
    if (!intendsToPlay) {
      _reset();
      return;
    }

    // Signal 3's bookkeeping. This streak is cleared here, by an event
    // actually having arrived, and nowhere else — deliberately not by the
    // "not stalled" path below. Folding it into a general reset would clear
    // it on every healthy-looking sample, and a staleness counter that is
    // zeroed every time it fails to reach its own threshold can never reach
    // it.
    final sawEvent = _sawPositionEvent;
    _sawPositionEvent = false;
    if (sawEvent) {
      _silentStreak = 0;
    } else {
      _silentStreak++;
    }

    // Signal 3 is checked first: it is the only one that can fire once the
    // platform has stopped talking, and when it fires the other two are
    // reading values frozen at their last sample by definition.
    final stalled = _silentStreak >= _silentSamples ||
        (controller.positionBasis == PositionBasis.liveWindow
            ? _liveWindowStalled()
            : _absoluteStalled());

    if (!stalled) {
      // Only the escalation level unwinds here. `_repeats`/`_lastPosition`
      // are owned by _absoluteStalled(), and `_silentStreak` by the block
      // above.
      _level = 0;
      return;
    }

    _level++;
    onEscalate(_level);
  }

  /// Signal 1. On a sliding window `position` is expected to be constant, so
  /// judge on the distance from the live edge instead.
  bool _liveWindowStalled() {
    final offset = controller.liveEdgeOffset;

    // The platform cannot answer yet (playlist just loaded, or an older
    // cached native build). Fall back to the position-repeat heuristic
    // rather than guessing — it is weak on this basis, so it is only ever
    // reached when there is genuinely nothing better.
    if (offset == null) return _absoluteStalled();

    // There is deliberately NO `if (controller.isAtLiveEdge) return false;`
    // short-circuit here, and adding one back would be a regression.
    // `isAtLiveEdge` is `offset <= PlaybackState.defaultLiveEdgeTolerance`
    // (15s), so for any threshold >= 15s the comparison below already
    // subsumes it — and for a threshold tightened below 15s, which
    // low-latency streams want, it would silently suppress every real
    // escalation in the band between the threshold and 15s.
    return offset > liveEdgeStallThreshold;
  }

  /// Signal 2. On an absolute basis (VOD, and live-without-DVR on iOS), a
  /// position that stops advancing really is a stall.
  bool _absoluteStalled() {
    final position = controller.position;
    if (position == _lastPosition) {
      _repeats++;
    } else {
      _lastPosition = position;
      _repeats = 0;
    }
    return _repeats >= _absoluteStallSamples;
  }

  /// Full reset: only for "the host is not trying to play" and [stop]. See
  /// _sample() for why the not-stalled path deliberately does less.
  void _reset() {
    _lastPosition = controller.position;
    _repeats = 0;
    _silentStreak = 0;
    _level = 0;
  }

  /// Stops sampling and releases the position subscription. Safe to call
  /// repeatedly, and safe to [start] again afterwards.
  void stop() {
    _timer?.cancel();
    _timer = null;
    _positionEvents?.cancel();
    _positionEvents = null;
    _sawPositionEvent = false;
    _reset();
  }

  void dispose() => stop();
}
```

Wiring it up:

```dart
final watchdog = LiveStallWatchdog(
  controller,
  onEscalate: (level) async {
    switch (level) {
      case 1:
        await controller.load(currentItem);          // in-place reload
      case 2:
        await controller.load(await refreshedItem()); // fresh credentials
      default:
        await rebuildPlayerWithNewId();               // discard the controller
    }
  },
)..start();

// ...
watchdog.dispose();
```

This class is copied verbatim into
[`test/core/live_stall_watchdog_test.dart`](../../test/core/live_stall_watchdog_test.dart)
and exercised against injected `MethodChannel` events, so it is a checked
artifact rather than an aspirational snippet: an iOS hard stall, an Android
rebuffer, a healthy live edge, a low-latency threshold and a user pause each
have a test. Keep the two copies in sync when you edit either.

**Platform notes for watchdog authors:**

- **Android** keeps emitting position events while playback is stalled but the
  host still intends to play (`playWhenReady && STATE_BUFFERING`), so
  `liveEdgeOffset` visibly grows through a rebuffer and signal 1 carries the
  platform. It stays silent while genuinely paused, idle or ended — which is
  why signal 3 is gated on "still intends to play" rather than firing on any
  silence.
- **iOS** emits nothing at all during a hard stall (see above), so signal 3 is
  the *only* one that fires there. Do not remove it because "the offset
  covers it" — the offset is frozen, not growing.
- **`buffering` is not a reason to stand down** on either platform. It is the
  state a stall is reported in.
- `liveEdgeOffset` is `null` for VOD, so `isAtLiveEdge` is always `false`
  there — never use `isAtLiveEdge` as a proxy for "is this a live stream"; use
  `player.isLive` or `positionBasis` for that.
- **On iOS, `isAtLiveEdge` is effectively always `true` during live playback**
  (see [Platform divergence](#platform-divergence-this-value-measures-different-things)).
  That is one more reason the watchdog above does not consult it: a value that
  is `true` on nearly every iOS sample cannot gate anything useful there, and
  on Android it only duplicates the threshold comparison. Do not read a steady
  `true` on iOS as evidence the stream is healthily riding 15-30s behind the
  edge the way it would on Android.

**Seeing these fields on a real device.** The example app's
`pages/wired_config_verification_page.dart` renders `liveEdgeOffset`,
`isAtLiveEdge`, `positionBasis`, and whether the offset is bounded by
`duration` as their own rows, plus a color-coded banner naming which case
you're looking at (defect/anomaly, healthy live edge, or VOD) — the only way
to confirm any of this by eye, since CI never builds native code and every
test in the package/example suites mocks the `MethodChannel`.

---

## Is `liveLatency` maintained on Android? (No.)

This guide, the README and `HlsConfig.liveLatency`'s own dartdoc used to state
that ExoPlayer "actively maintains" the configured cushion by adjusting
playback speed toward it. **That is false as this package ships** (issue #110).
`liveLatency` is a **join target**: it decides where playback starts and where
a seek to the live edge lands, and nothing then holds the playhead there.

Verified against Media3 1.11.0's own sources:

1. `MediaPlayerManager.kt`'s `buildMediaItem` sets **only**
   `MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(...)`. It supplies
   no `minPlaybackSpeed`/`maxPlaybackSpeed`.
2. `DashMediaSource.updateLiveConfiguration` (and `HlsMediaSource`'s
   equivalent) reacts to that by **forcing `minPlaybackSpeed =
   maxPlaybackSpeed = 1f`**, with the comment *"Force unit speed (instead of
   automatic adjustment with fallback speeds) if there are no specific speed
   limits defined by the media item or the manifest, and the manifest contains
   no low-latency target offset either."* On HLS the equivalent condition is
   the playlist declaring neither `HOLD-BACK` nor `PART-HOLD-BACK` in
   `EXT-X-SERVER-CONTROL`; on DASH it is the manifest carrying no
   `ServiceDescription` target offset.
3. `DefaultLivePlaybackSpeedControl.setLiveConfiguration` then does
   `if (minPlaybackSpeed == 1f && maxPlaybackSpeed == 1f)
   { mediaConfigurationTargetLiveOffsetUs = C.TIME_UNSET; }`, and
   `getAdjustedPlaybackSpeed` returns `1f` unconditionally from that point on.
   **The speed control is switched off entirely** for every ordinary
   (non-low-latency) HLS/DASH live stream this package plays.

Even fully enabled, the correction would be small: Media3's
`DEFAULT_FALLBACK_MAX_PLAYBACK_SPEED` is `1.03f`, i.e. at most 0.03s of
cushion recovered per second of playback.

**What this means for you.** After a rebuffer on Android, the playhead is
wherever the rebuffer left it; the configured `liveLatency` is not
re-established. iOS is the outlier here, not Android: it *does* restore the
cushion after every rebuffer, because this package sets
`automaticallyPreservesTimeOffsetFromLive = true` — at the cost of a visible
forward skip. If you need a cushion held on Android, hold it yourself with a
corrective `seekTo` when `liveEdgeOffset` drifts past your tolerance.

**The open option (not implemented).** Supplying explicit speed bounds
(`setMinPlaybackSpeed`/`setMaxPlaybackSpeed` on the `MediaItem
.LiveConfiguration`) would re-enable `DefaultLivePlaybackSpeedControl` and
make the target genuinely maintained. It is deliberately **not** done today:
it would change playback timing — and therefore audio pitch handling and
A/V sync behavior — for every live consumer of this package, on every stream,
including the many that are perfectly happy with unit speed. It is tracked on
issue #110 as a candidate change, not as a pending fix.

---

## Manifest time-anchor defect (`liveEdgeOffset` and `liveLatency`)

This is a manifest/packaging defect this package can detect and route around for
`liveEdgeOffset`, but cannot fix for `liveLatency` — the underlying arithmetic belongs to
Media3, and its input is the manifest.

**What it looks like.** On Android, `Player.getCurrentLiveOffset()` computes
`nowUnixTime - windowStartTime - position`. For DASH, `windowStartTime` derives from
`manifest.availabilityStartTimeMs`. Ordinarily that unix-time anchor and the manifest's own
segment timeline agree. If a packager anchors `availabilityStartTime` to when the broadcast
began, while re-basing the segment timeline to a rolling window (a live event that has been
running far longer than its DVR window covers is the common trigger), the two disagree —
`getCurrentLiveOffset()` then reports **broadcast age**, not distance from the live edge. It
returns a large, real number, not `C.TIME_UNSET`, so nothing about the value itself flags it
as wrong.

**Worked example (the real numbers this was diagnosed from — issues #109/#110).** A DASH DVR
stream (`suggestedPresentationDelay=PT18S`, `timeShiftBufferDepth=PT60S`, 6s segments)
reported:

```
liveEdgeOffset = 1973165ms  (~33 minutes)
position       = 57732ms
duration       = 61466ms    (the DVR window length)
```

The playhead was genuinely **~3.7s** from the edge (`duration - position`) — an offset of 33
minutes inside a 61-second window is impossible by construction. `liveLatency` was set to 18s,
read back correctly from `controller.config`, and had **zero measurable effect** on join
position or on how close to the edge playback settled (a probe at 45s produced an identical
result) — because `MediaItem.LiveConfiguration.targetOffsetMs` is computed from that same
poisoned anchor (`windowDefaultStartPositionUs`, derived from the same broken
`nowInWindowUs`), Media3 clamps the join to the real live edge regardless of the configured
target.

(An earlier version of this section also blamed `DefaultLivePlaybackSpeedControl` for
"speeding up to close a gap that was never real". That was wrong on every count and has been
removed: the speed control is **switched off entirely** for a stream like this one — see
[Is `liveLatency` maintained on Android?](#is-livelatency-maintained-on-android-no) — it is
capped at 1.03x even when it is enabled, and it corrects *toward* a target rather than eroding
a cushion. The join-position clamp above is the whole of the defect.)

**How to detect it.**

- `liveEdgeOffset` (see [How far behind the live edge am I?](#how-far-behind-the-live-edge-am-i))
  is now sanity-checked against the live window's known duration on Android: a reported value
  larger than the window is rejected in favor of the bounded fallback
  (`duration - position`), which is unaffected by the anchor defect. So as of this fix,
  `controller.liveEdgeOffset` reads correctly (~3.7s in the example above) even on an affected
  manifest — you no longer need to guard against it app-side.
- The rejection itself is diagnostic: native logs a one-time-per-loaded-item warning (tag
  `MediaPlayerInstance`, `Log.w`) naming the observed offset, the window duration, and that
  `liveLatency` will not take effect on this stream — check `adb logcat` for it if `liveLatency`
  appears to do nothing. It is *not* emitted on the normal 500ms position tick — only once per
  item, the first time the mismatch is observed.
- `liveLatency` having no measurable effect on join position or steady-state cushion, on
  Android/DASH specifically, combined with chronic rebuffering, is the behavioral symptom (see
  [High latency behind live edge / frequent buffering](#high-latency-behind-live-edge--frequent-buffering)
  below).
- On device, the example app's `pages/wired_config_verification_page.dart` renders
  `liveEdgeOffset` and an explicit "offset <= duration" row against a real stream, so this
  fix (and the still-open issue #110 diagnostic) can be confirmed by eye rather than only via
  `adb logcat` — see the pointer in [Stall watchdog for live streams](#stall-watchdog-for-live-streams)
  above. That page's Source selector has a **Custom** option specifically for this: paste in
  the URL of a stream suspected of this defect (with an explicit `streamingFormat` override if
  the URL doesn't end in `.mpd`/`.m3u8` — see
  [Choosing which streaming config applies](#choosing-which-streaming-config-applies-streamingformat)
  — and an optional HTTP header for a signed/token-gated origin) and reload, rather than being
  limited to the app's own bundled fixtures.

**How far this actually reaches — scope it precisely.** The defect is
**Android/DASH-specific**, and the three cases genuinely differ:

- **Android/DASH — proven broken, and this package cannot correct it.**
  `DashMediaSource.updateLiveConfiguration` floors the target at
  `minLiveOffsetMs = usToMs(nowInWindowUs - windowDurationUs)`, derived purely from the
  `availabilityStartTime` anchor. An app-supplied `minOffsetMs` is passed through
  `constrainValue(value, minLiveOffsetMs, maxPossibleOffsetMs)`, so it can only *raise* that
  floor, never lower it. There is no input this package could send that would recover the
  intended join position.
- **Android/HLS — not affected the same way.** `HlsMediaSource` constrains the target against
  the *playlist's own* duration (`constrainValue(target, liveEdgeOffsetUs,
  playlist.durationUs + liveEdgeOffsetUs)`), so a live playlist with no
  `EXT-X-PROGRAM-DATE-TIME` has a floor of zero and `liveLatency` is honored normally. Two
  caveats: an `EXT-X-START` offset in the playlist wins over the configured target, and a
  wildly stale `EXT-X-PROGRAM-DATE-TIME` inflates `liveEdgeOffsetUs`
  (`nowUnixTime - playlist end time`) and can raise the floor the same way DASH's anchor does
  — a consistent PDT, or none at all, is fine.
- **iOS — structurally immune.** `AVPlayerItem.configuredTimeOffsetFromLive` is applied
  against the item's own seekable range, with no unix-time anchor anywhere in the path, so a
  manifest whose clock disagrees with its segment timeline cannot move it. (DASH has no iOS
  playback path at all, so in practice this is about HLS.)

**What to do about it.** On Android/DASH, this is a packager/origin-side defect: report it to
whoever operates the encoder/packager for the stream (an inconsistency between
`availabilityStartTime` and the segment timeline it publishes). As a stopgap, an app-side
corrective `seekTo(duration - desiredLatency)` after load holds a cushion; nothing in ExoPlayer
will erode it (the speed control is inert — see
[Is `liveLatency` maintained on Android?](#is-livelatency-maintained-on-android-no)), but
nothing will re-establish it after a rebuffer either, so re-seek when `liveEdgeOffset` drifts
past your tolerance rather than on a timer.

---

## Monitoring connection quality

`StreamingService` computes a recommended quality track from bandwidth samples you feed it —
it does not read the native bandwidth estimate on its own, and it does not call
`controller.setQualityTrack()` for you. Wiring it up end to end looks like this:

```dart
final streamingService = StreamingService(
  const StreamingConfig(
    enableBandwidthEstimation: true,
    enableAutoQualitySwitch: true,
  ),
);

// Feed it real bandwidth samples from the native estimate.
controller.player.bandwidthStream.listen(streamingService.updateBandwidth);

// Feed it the tracks the native player actually reported.
controller.player.qualityTracksStream.listen(streamingService.setAvailableQualityTracks);

// Act on its recommendation yourself — it does not call setQualityTrack for you.
streamingService.qualityStream.listen((recommended) {
  if (recommended != null) {
    controller.setQualityTrack(recommended);
  }
});
```

Dispose `streamingService` yourself when you are done with it — it is not owned by
`MediaController`/`MediaPlayer`.

### Handling network issues

```dart
controller.player.stateStream.listen((state) {
  if (state.state == PlayerState.buffering) {
    showBufferingIndicator();
  } else if (state.state == PlayerState.error) {
    handleStreamError(state.errorMessage);
  }
});

// The typed half — most live failures (dead origin, expired token, 404 on the
// manifest) are detected asynchronously and arrive here, not as a thrown
// exception from load().
controller.player.errorStream.listen((e) {
  if (e is NetworkException && e.isTimeout) {
    // The MediaConfig.loadTimeout watchdog fired: the platform accepted the
    // item and then went silent. Common for a live URL whose origin is down.
    offerRetry();
  }
});
```

### A dead live stream vs a paused one (issue #125)

This is the failure mode most often hit with live: a live URL whose origin is
down, or whose token has expired, is accepted by the platform and then fails
asynchronously. Two things used to make that indistinguishable from a healthy
paused player, and both are fixed:

1. **`load()` completing proved nothing.** It still does not prove anything —
   it means the item was handed to the platform (see
   [`load()` completing is not "loaded"](player-api.md#load-completing-is-not-loaded)) —
   but the outcome is now reliably observable.
2. **`PlayerState.error` was overwritten.** The quiescent state each platform
   emits as a *consequence* of the failure (`idle` on Android, `paused` on iOS)
   arrived right after `onError` and clobbered it, so a dead stream reported
   `paused`. `PlayerState.error` is now terminal until an explicit host command
   or real forward progress.

A live-specific recovery watchdog therefore has three distinct signals, and
should use all three:

```dart
controller.player.stateStream.listen((state) {
  switch (state.state) {
    case PlayerState.error:
      // Definitive failure — retry with backoff, or surface it.
      scheduleReload();
    case PlayerState.paused:
      // A real pause. pauseReasonStream says why, when native knows: an
      // audioFocusLoss/audioBecomingNoisy pause is a reasonable thing to
      // auto-resume from, a `user` pause is not.
      break;
    default:
      break;
  }
});
```

**Do not substitute `position` for any of this.** For a live item
`positionBasis` is `liveWindow`, where a constant `position` is healthy
playback — see [Stall watchdog for live streams](#stall-watchdog-for-live-streams).
The stall signal is `liveEdgeOffset` growing without bound (on Android) or
`onPositionChanged` going silent entirely while the player still intends to
play (on iOS); `PlayerState.error` is the failure signal. They are not
interchangeable.

`MediaConfig.loadTimeout` (default 30s) covers the third case — accepted, then
total silence — which a live stream pointed at a dead origin can otherwise sit
in forever. Raise it if your live items routinely take longer than that to
produce their first frame; set it to `null` to run your own detection instead.

---

## Complete example

```dart
import 'package:flutter/material.dart';
import 'package:zmedia_player/zmedia_player.dart';

class LiveStreamPage extends StatefulWidget {
  const LiveStreamPage({super.key});

  @override
  State<LiveStreamPage> createState() => _LiveStreamPageState();
}

class _LiveStreamPageState extends State<LiveStreamPage> {
  late final MediaController _controller;
  bool _isAtLiveEdge = true;

  @override
  void initState() {
    super.initState();
    // enableDvr: true is required for seekTo/_jumpToLive below to work at
    // all — without it, isSeekable is false for a live item and seekTo
    // throws InvalidStateException.
    _controller = MediaController.create(
      config: const MediaConfig(hlsConfig: HlsConfig(enableDvr: true)),
    );
    _loadLiveStream();
    _listenToPosition();
  }

  Future<void> _loadLiveStream() async {
    final liveStream = MediaItem(
      id: 'live_event',
      title: 'Live Event',
      url: 'https://your-cdn.com/live/stream.m3u8',
      isLive: true,
    );

    await _controller.load(liveStream);
    await _controller.play();
  }

  void _listenToPosition() {
    _controller.player.positionStream.listen((position) {
      final duration = _controller.duration;
      final behindLive = (duration - position).inSeconds;

      setState(() {
        _isAtLiveEdge = behindLive < 5;
      });
    });
  }

  Future<void> _jumpToLive() async {
    await _controller.seekTo(_controller.duration);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Live Stream'),
        actions: [
          if (!_isAtLiveEdge)
            TextButton.icon(
              onPressed: _jumpToLive,
              icon: const Icon(Icons.fiber_manual_record, color: Colors.red),
              label: const Text('LIVE', style: TextStyle(color: Colors.white)),
            ),
        ],
      ),
      body: Column(
        children: [
          AspectRatio(
            aspectRatio: 16 / 9,
            child: MediaPlayerWidget(
              controller: _controller,
              showControls: true,
            ),
          ),
          // Your UI here
        ],
      ),
    );
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }
}
```

---

## Troubleshooting

### Can't seek within the live stream

First check `enableDvr: true` is set on the matching streaming config (`HlsConfig` for an item
that resolves to HLS, `DashConfig` for one that resolves to DASH — see
[Choosing which streaming config applies](#choosing-which-streaming-config-applies-streamingformat))
— without it, `seekTo` is rejected before it ever reaches native (see
[Seeking and live-edge detection](#seeking-and-live-edge-detection)). In debug builds, a live
item that resolved to a format with no config logs a warning saying exactly that; if your URL
does not end in `.m3u8`/`.mpd`, set `MediaItem.streamingFormat` explicitly. With `enableDvr: true`,
remaining seek availability is a property of the manifest itself (its live window /
`EXT-X-PLAYLIST-TYPE:EVENT` for HLS, its DASH `timeShiftBufferDepth`). Check:
- The stream manifest actually declares a live window / DVR buffer
- You are seeking within that window — seeking earlier than the window start will fail or
  clamp, depending on the native player

### `controller.duration` / notification scrubber stays at 0 for a live stream

Expected when `enableDvr` is not set — duration is only reported for a live item once DVR is
enabled on the matching streaming config (see the table above and
[Seeking and live-edge detection](#seeking-and-live-edge-detection)); it deliberately does not
report the unbounded, unknowable "time since the stream started broadcasting". If `enableDvr`
is already `true` and duration is still `0`, confirm it is set on the config for the format the
item actually resolved to (check the debug warning, or `MediaItem.resolvedStreamingFormat`),
and that the config actually reached native for *this* load — `load()`, `setPlaylist()` and
`skipToIndex()` all carry the current config snapshot on every call (see above), so a stale,
DVR-disabled config is only possible if the installed native build predates that wiring and
ignores the `config` key: rebuild the app so the native side matches this Dart package.

If you flipped `enableDvr` on an item that is *already playing*, re-issuing the same playlist
will not apply it: `setPlaylist` stores the new config but skips the reload when the start item
is already loaded and in progress. Call `updateConfig()`, or `load()` on the item, to apply it
now.

The same seekability gate also removes the notification's seek-forward/seek-backward controls:
`NotificationConfig.showSeekForward`/`showSeekBackward` are honoured only when the item is
seekable, so a live stream without DVR never shows them on either platform even if both flags
are `true`. Enabling `enableDvr` brings them back on the next notification update — no
re-initialize needed.

### My stall detector escalates forever on a healthy live stream

You are almost certainly sampling `controller.position`. On a live stream whose
`positionBasis` is `PositionBasis.liveWindow` (always on Android; on iOS whenever
`enableDvr: true`), the window start slides forward at the same rate as the playhead, so
`position` stays roughly **constant during perfectly healthy playback**. A watchdog that treats
"position stopped advancing" as a stall will reload, re-authenticate and hard-reopen the player
in an endless loop.

Branch on `controller.positionBasis` and judge liveness from `controller.liveEdgeOffset`
(which grows without bound against a genuinely frozen playhead **on Android**) rather than
from `position` — and pair it with an event-staleness check, because on iOS a hard stall stops
the position events entirely and freezes the offset instead of growing it. See
[Stall watchdog for live streams](#stall-watchdog-for-live-streams) for a complete,
copy-pasteable implementation carrying all three signals, covering VOD, live-without-DVR and
live-with-DVR.

### `isAtLiveEdge` is false even though playback looks fine

`isAtLiveEdge` compares `liveEdgeOffset` against `PlaybackState.defaultLiveEdgeTolerance`
(15 seconds). Standard (non-low-latency) HLS/DASH streams with long target segment durations
legitimately ride 20-30s behind the edge. Widen the tolerance for your stream with
`controller.state.isAtLiveEdgeWithin(const Duration(seconds: 35))`, or reduce your segment
duration / switch to low-latency HLS if you actually want to be closer to the edge.

`isAtLiveEdge` is also always `false` for VOD (`liveEdgeOffset` is `null` there) — use
`player.isLive` to ask "is this live", not `isAtLiveEdge`.

**Note:** the tolerance reasoning above is calibrated to Android, where `liveEdgeOffset`
measures distance from the *published* live edge. On iOS it measures something else — see
the next entry.

If `liveEdgeOffset` instead reads as an implausibly large value — minutes, when `duration`
(the DVR window) is under a minute — that is not a tolerance problem; it is the manifest
time-anchor defect covered in
[Manifest time-anchor defect](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency)
below. As of this fix, Android's `liveEdgeOffset` already falls back to a bounded computation
when it detects this, so a value larger than `duration` should not reach Dart any more; if you
still observe one, please file an issue with the manifest details.

### `isAtLiveEdge` reads `true` no matter what on iOS

This is expected, not a bug (issue #120). On iOS, `liveEdgeOffset` is the end of
`AVPlayerItem.seekableTimeRanges.last` minus `currentTime()`, and AVPlayer keeps the playhead
pinned to that end during live playback — so the value sits under a second by construction, and
a 15-second (or wider) tolerance can essentially never exceed it. See
[Platform divergence](#platform-divergence-this-value-measures-different-things) for the full
explanation. Practically:

- Do not use `isAtLiveEdge` on iOS to distinguish "riding the edge normally" from "riding it
  unusually close" — both look identical (`true`) there.
- A `false` reading on iOS is the informative one, but do not over-read *which* case produced
  it. It means one of: `liveEdgeOffset` was `null` (VOD, or the platform cannot answer yet);
  the viewer has scrubbed back into the DVR window; or the playhead genuinely fell more than
  the tolerance behind the end of the seekable range, which is what a *soft* stall looks like
  on iOS. All three are real and all three happen — DVR scrub-back and soft-stall growth are
  exactly the cases this document says still work on iOS.
- If you need an Android-comparable "how far behind the published edge" number on iOS, this
  package does not currently compute one; see the issue for the trade-offs of adding an
  `AVPlayerItem.currentDate()`-against-wall-clock approach, which was considered and deferred
  because it reintroduces the manifest-clock-trust problem covered in
  [Manifest time-anchor defect](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency).

### High latency behind live edge / frequent buffering

Set `liveLatency` on the matching streaming config to give the native player a target offset
from the live edge (`MediaItem.LiveConfiguration` on Android; `AVPlayerItem
.configuredTimeOffsetFromLive` on iOS 14+ — no effect on iOS 13). Beyond that target, actual
latency and buffering are still governed by ExoPlayer's/AVPlayer's own adaptive behavior for
the manifest. Reducing your CDN's segment duration at the encoder/packager level, and using an
LL-HLS-compliant manifest, are the other levers that affect this.

**On iOS specifically**, `liveLatency` applies at join/seek time and is also maintained
afterward: this package sets `automaticallyPreservesTimeOffsetFromLive = true`, so AVPlayer
skips forward to restore the configured cushion after a rebuffer. The cost is a visible forward
jump in the playhead right after a rebuffer rather than a smooth correction (see the wiring
table and `HlsConfig.liveLatency`'s dartdoc for the full trade-off), and there is no way to opt
out of it.

**On Android the target is not maintained at all.** It is honored at join and at a seek to the
live edge, and then left alone — ExoPlayer's `DefaultLivePlaybackSpeedControl` is switched off
for every ordinary HLS/DASH stream this package plays, because neither this package nor a
non-low-latency manifest supplies the playback-speed bounds it requires. See
[Is `liveLatency` maintained on Android?](#is-livelatency-maintained-on-android-no) for the
Media3 code paths that establish this. Hold a cushion yourself with a corrective `seekTo` if
you need one.

**This cushion is not observable through `liveEdgeOffset` on iOS** (issue #120): the gap
`automaticallyPreservesTimeOffsetFromLive` maintains lives between the seekable range's end and
the *published* live edge, which is outside what `seekableTimeRanges.last - currentTime()` can
see — `liveEdgeOffset` stays pinned near zero on iOS whether or not the cushion is actually
being held. If you need to confirm the skip is happening, the visible forward jump in
`controller.position` right after a rebuffer is the only signal this package's API currently
exposes; there is no dedicated event for it. (On Android, `liveEdgeOffset` does track the
playhead's real distance from the published edge — but there is no maintained target for it to
reflect; see
[Is `liveLatency` maintained on Android?](#is-livelatency-maintained-on-android-no).)

If `liveLatency` reaches native correctly (confirm via `controller.config`) but changing its
value has **no observable effect** on Android/DASH — join position and steady-state cushion stay
identical regardless of the configured target, alongside chronic rebuffering — check
`adb logcat` for the one-time `MediaPlayerInstance` warning about an inconsistent manifest time
anchor. This is a distinct, manifest-side defect, not a wiring bug; see
[Manifest time-anchor defect](#manifest-time-anchor-defect-liveedgeoffset-and-livelatency) above
for the full diagnosis and what to do about it.

### DASH does not load on iOS

Expected — AVPlayer has no MPEG-DASH decoder at all. Branch by platform and only ever load a
`.mpd` URL on Android.

### Sync issues between multiple viewers

Sync across viewers is a property of each viewer's live-edge distance under the native
player's own buffering behavior; this package does not offer a shared latency target to
coordinate it.

---

## Additional Resources

- **HLS Specification:** [RFC 8216](https://tools.ietf.org/html/rfc8216)
- **DASH Specification:** [ISO/IEC 23009-1](https://www.iso.org/standard/79329.html)
- **Low-Latency HLS:** [Apple Documentation](https://developer.apple.com/documentation/http_live_streaming/protocol_extension_for_low-latency_hls)

---

## Related Documentation

- [Getting Started](getting-started.md) - Basic setup
- [Events & Callbacks](events.md) - Stream events
- [Advanced Features](advanced-features.md) - Bandwidth & buffering streams

---

**Status:** Active development — `enableDvr` seek gating and DVR window duration reporting have
been verified on an Android device (Samsung Note 9P) against a live HLS stream with a real
601-second DVR window (`dumpsys media_session` showed `actions=311` with a 600960ms duration
when DVR was enabled, `actions=55` with `0` duration when it was not). The equivalent iOS
wiring (`seekableTimeRanges`-derived duration, position/seek translation,
`configuredTimeOffsetFromLive`) is implemented but not yet verified on a physical iOS device.
