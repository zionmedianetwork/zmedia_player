package com.zionmedianetwork.zmedia_player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.ui.AspectRatioFrameLayout
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.ConcurrentHashMap

class MediaPlayerManager(
    private val context: Context,
    private val methodChannel: MethodChannel
) {
    private val players = ConcurrentHashMap<String, MediaPlayerInstance>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val crashHandler = CrashHandler(methodChannel)

    /**
     * Invoked (on the main thread) with the playerId whenever something the
     * PiP window depends on changes for that player: its video size or its
     * isPlaying flag. The plugin uses it to keep PictureInPictureParams
     * (aspect ratio, auto-enter) current without an explicit enter call.
     */
    @Volatile
    var pipStateListener: ((String) -> Unit)? = null

    /** Whether [playerId] is currently playing. Main thread only. */
    fun isPlaying(playerId: String): Boolean = players[playerId]?.isPlaying() ?: false

    /** Decoded video size of [playerId] as (width, height), or null if unknown. Main thread only. */
    fun videoSize(playerId: String): Pair<Int, Int>? = players[playerId]?.videoSize()

    private fun wirePipListener(playerId: String, instance: MediaPlayerInstance) {
        instance.onPipRelevantChange = { pipStateListener?.invoke(playerId) }
    }

    // C-03b: this MediaPlayerManager's own handle onto the process-wide
    // shared adaptive-stream SimpleCache (see AdaptiveCacheHolder). Null
    // until the first player lazily enables adaptive caching; non-null
    // exactly once acquired, so shutdown() knows whether it owes a matching
    // AdaptiveCacheHolder.release() call.
    @Volatile
    private var sharedAdaptiveCache: SimpleCache? = null

    /**
     * Lazily acquires (idempotently, per this manager instance) and returns
     * the shared adaptive-stream [SimpleCache]. Called from
     * [MediaPlayerInstance.loadMediaItem] only when that player's config has
     * adaptive caching enabled for the item currently being loaded.
     */
    @Synchronized
    fun acquireSharedAdaptiveCache(maxSizeBytes: Long): SimpleCache {
        val existing = sharedAdaptiveCache
        if (existing != null) return existing
        val created = AdaptiveCacheHolder.acquire(context, maxSizeBytes)
        sharedAdaptiveCache = created
        return created
    }

    // Issue #133: there is deliberately NO time-based "stale instance" reaper
    // here. It used to dispose any player idle for 15 minutes that was not
    // playing -- which includes a paused player still on screen -- and told
    // Dart nothing, so the next play() was a silent no-op. Dart owns the
    // lifecycle: an instance lives from "initialize" until Dart sends "dispose"
    // (MediaPlayer.dispose / MediaController.dispose) or the engine detaches
    // (ZMediaPlayerPlugin.onDetachedFromEngine -> shutdown()).

    /**
     * Issue #133: fails loudly, on the calling (method-channel) thread, when a
     * command targets an id native does not hold. Every handler in
     * ZMediaPlayerPlugin catches the exception and returns it as its own
     * `*_ERROR` FlutterError, which Dart surfaces as a typed exception --
     * symmetric with iOS's `MediaPlayerError.playerNotFound`. Replaces the
     * silent `players[playerId]?.x()` no-op.
     */
    private fun requirePlayer(playerId: String): MediaPlayerInstance =
        players[playerId] ?: throw IllegalStateException(
            "Player not found: $playerId (it was never initialized or has been disposed)"
        )

    /**
     * Issue #139: never overwrite a live instance without disposing it. A
     * reused playerId (a recovery loop that replaces a controller) would
     * otherwise orphan the old ExoPlayer -- still loaded, still playing,
     * unreachable by Dart, `disposePlayer` and `shutdown()` alike, because
     * `players` no longer references it. Must run on the main thread, like
     * every other access to `players`.
     */
    private fun disposeExistingPlayer(playerId: String) {
        players.remove(playerId)?.dispose()
    }

    fun initializePlayer(playerId: String, config: Map<String, Any>?) {
        android.util.Log.d("MediaPlayerManager", "initializePlayer called for playerId: $playerId")

        // Initialize synchronously on main thread to avoid timing issues with platform view creation
        if (Looper.myLooper() == Looper.getMainLooper()) {
            disposeExistingPlayer(playerId)
            val playerInstance = MediaPlayerInstance(
                context, playerId, methodChannel, config, this::acquireSharedAdaptiveCache
            )
            wirePipListener(playerId, playerInstance)
            players[playerId] = playerInstance
            android.util.Log.d("MediaPlayerManager", "Player instance created synchronously")
        } else {
            mainHandler.post {
                disposeExistingPlayer(playerId)
                val playerInstance = MediaPlayerInstance(
                    context, playerId, methodChannel, config, this::acquireSharedAdaptiveCache
                )
                wirePipListener(playerId, playerInstance)
                players[playerId] = playerInstance
                android.util.Log.d("MediaPlayerManager", "Player instance created via handler post")
            }
        }
    }

    fun loadMediaItem(playerId: String, mediaItem: Map<String, Any>, config: Map<String, Any>? = null) {
        requirePlayer(playerId)
        mainHandler.post {
            crashHandler.wrapOperation("loadMediaItem", playerId, mapOf("url" to (mediaItem["url"] ?: "unknown"))) {
                players[playerId]?.loadMediaItem(mediaItem, config)
            }
        }
    }

    fun setPlaylist(
        playerId: String,
        playlist: Map<String, Any>,
        startIndex: Int,
        config: Map<String, Any>? = null
    ) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setPlaylist(playlist, startIndex, config)
        }
    }

    fun play(playerId: String) {
        requirePlayer(playerId)
        mainHandler.post {
            crashHandler.wrapOperation("play", playerId) {
                players[playerId]?.play()
            }
        }
    }

    fun pause(playerId: String) {
        requirePlayer(playerId)
        mainHandler.post {
            crashHandler.wrapOperation("pause", playerId) {
                players[playerId]?.pause()
            }
        }
    }

    fun stop(playerId: String) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.stop()
        }
    }

    fun seekTo(playerId: String, position: Int) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.seekTo(position)
        }
    }

    fun setVolume(playerId: String, volume: Float) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setVolume(volume)
        }
    }

    fun setPlaybackSpeed(playerId: String, speed: Float) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setPlaybackSpeed(speed)
        }
    }

    fun setMuted(playerId: String, muted: Boolean) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setMuted(muted)
        }
    }

    fun setBoxFit(playerId: String, boxFit: String) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setBoxFit(boxFit)
        }
    }

    fun setSubtitleTrack(playerId: String, subtitleTrack: Map<String, Any>?) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setSubtitleTrack(subtitleTrack)
        }
    }

    fun setQualityTrack(playerId: String, qualityTrack: Map<String, Any>) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setQualityTrack(qualityTrack)
        }
    }

    fun setAudioTrack(playerId: String, audioTrack: Map<String, Any>) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.setAudioTrack(audioTrack)
        }
    }

    fun enableAutoQuality(playerId: String) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.enableAutoQuality()
        }
    }

    fun skipToIndex(playerId: String, index: Int, config: Map<String, Any>? = null) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.skipToIndex(index, config)
        }
    }

    fun updateConfig(playerId: String, config: Map<String, Any>) {
        requirePlayer(playerId)
        mainHandler.post {
            players[playerId]?.updateConfig(config)
        }
    }

    fun getPlayerView(playerId: String): MediaPlayerView? {
        android.util.Log.d("MediaPlayerManager", "getPlayerView called for playerId: $playerId, player exists: ${players.containsKey(playerId)}")

        // If player doesn't exist yet, wait for it to be initialized
        val playerInstance = players[playerId]
        if (playerInstance == null) {
            android.util.Log.e("MediaPlayerManager", "Player instance not found for $playerId - ensure initialize() was called first")
            return null
        }

        return playerInstance.getPlayerView()
    }

    fun reclaimVideoSurface(playerId: String) {
        android.util.Log.d("MediaPlayerManager", "reclaimVideoSurface: re-attaching player for $playerId")
        players[playerId]?.reclaimVideoSurface()
    }

    fun getBufferHealth(playerId: String): Map<String, Any> {
        return players[playerId]?.getBufferHealth() ?: mapOf(
            "bufferedDurationMs" to 0,
            "currentPositionMs" to 0,
            "totalDurationMs" to 0,
            "downloadSpeed" to 0
        )
    }

    /**
     * Issue #139: symmetric with [initializePlayer]. Method-channel handlers
     * already run on the main looper, where `initializePlayer` takes its
     * synchronous branch; if this always posted, Dart's `dispose(id)` followed
     * by `initialize(id)` (a reused-playerId replacement) would run as
     * initialize -> posted dispose, and the late dispose would kill the NEW
     * player. So on the main looper this runs synchronously, in call order.
     * Off the main looper the post captures the instance at call time and only
     * disposes/removes it if it is still the registered one, so a late post can
     * never dispose a replacement.
     */
    fun disposePlayer(playerId: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            players.remove(playerId)?.dispose()
        } else {
            val captured = players[playerId]
            mainHandler.post {
                if (captured != null && players[playerId] === captured) {
                    players.remove(playerId)
                    captured.dispose()
                }
            }
        }
    }

    fun dispose() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            disposeAllPlayers()
        } else {
            mainHandler.post { disposeAllPlayers() }
        }
    }

    private fun disposeAllPlayers() {
        players.values.forEach { it.dispose() }
        players.clear()
    }

    fun shutdown() {
        dispose()
        // C-03b: release this manager's reference (if any was ever acquired)
        // on the process-wide shared adaptive-stream cache. Pairs 1:1 with
        // acquireSharedAdaptiveCache() — see AdaptiveCacheHolder for why this
        // is reference-counted rather than a hard release.
        if (sharedAdaptiveCache != null) {
            AdaptiveCacheHolder.release()
            sharedAdaptiveCache = null
        }
    }
}

class MediaPlayerInstance(
    private val context: Context,
    private val playerId: String,
    private val methodChannel: MethodChannel,
    private var config: Map<String, Any>?,
    // C-03b: lazily acquires (idempotently, at the MediaPlayerManager level)
    // the process-wide shared adaptive-stream SimpleCache. Only invoked when
    // this instance's config opts into adaptive caching for the item
    // currently being loaded — see loadMediaItem().
    private val acquireAdaptiveCache: (Long) -> SimpleCache
) {
    companion object {
        // C-03b: fallback only — normally the Dart side always sends
        // maxCacheSizeBytes alongside adaptiveCacheConfig.enabled (see
        // AdaptiveCacheConfig's default in lib/src/core/media_config.dart,
        // which matches this value).
        private const val DEFAULT_ADAPTIVE_CACHE_MAX_SIZE_BYTES = 250L * 1024 * 1024

        // Issue #87: the wire values of Dart's `StreamingFormat` enum, as
        // sent in the `streamingFormat` key of the `mediaItem` payload
        // (`MediaItem.streamingFormat?.name`). Kept as plain strings so an
        // unknown/absent value can degrade to URL inference rather than
        // failing to decode — see [streamingFormatOf].
        internal const val FORMAT_HLS = "hls"
        internal const val FORMAT_DASH = "dash"
        internal const val FORMAT_PROGRESSIVE = "progressive"
    }

    private var exoPlayer: ExoPlayer? = null

    /** Set by [MediaPlayerManager]; fired when video size or isPlaying changes. */
    internal var onPipRelevantChange: (() -> Unit)? = null

    // Live host views of this player; the newest survivor is the active one
    // (issue #162). Main thread only.
    private val viewTracker = PlayerViewTracker<MediaPlayerView>()
    private val activeView: MediaPlayerView? get() = viewTracker.active
    // Shared bandwidth meter — passed to ExoPlayer.Builder so that ExoPlayer
    // uses it for adaptive track selection AND we can read its bitrateEstimate
    // (measured bits/sec) at any time.  This replaces the previous approach of
    // reading format.bitrate (declared bitrate of the current track), which
    // never reflects actual network throughput.
    // NOTE: requires device verification — bitrateEstimate returns 0 until the
    // meter has observed at least one download chunk.
    private val bandwidthMeter: DefaultBandwidthMeter =
        DefaultBandwidthMeter.getSingletonInstance(context)
    private val dataSourceFactory: DefaultDataSource.Factory
    private val bufferingHandler: BufferingHandler = BufferingHandler()
    private var currentMediaSource: MediaSource? = null
    private var currentPlaylist: List<Map<String, Any>>? = null
    private var currentIndex = 0
    private var positionUpdateHandler: Handler? = null
    private var positionUpdateRunnable: Runnable? = null
    private var bandwidthUpdateHandler: Handler? = null
    private var bandwidthUpdateRunnable: Runnable? = null
    private var originalVolume: Float = 1f
    // Tracks whether this instance is currently muted (via setMuted() or the initial
    // config's "startMuted"). Used to decide whether this instance should participate in
    // Android audio focus / becoming-noisy handling — see updateAudioFocusHandling().
    private var isMuted: Boolean = false
    private var currentMediaItem: Map<String, Any>? = null
    // DRM handler — non-null only when the current media item has a drmConfig.
    private var drmHandler: DrmHandler? = null

    // Issue #110: whether [currentLiveEdgeOffsetMs] has already logged its
    // one-time "manifest time anchor is inconsistent with its segment
    // timeline" diagnostic for the item currently loaded. Reset alongside
    // [currentMediaItem] in [loadMediaItem] so a new item (including a
    // reload of a *different* item with the same defect) gets its own
    // warning, while [notifyPositionChanged]'s 500ms tick does not spam the
    // log for the item that's already been flagged.
    private var liveOffsetAnchorWarningLogged: Boolean = false

    // H-01 / issue #126: reason for the most recent playWhenReady change, so
    // that when onIsPlayingChanged subsequently reports isPlaying == false we
    // can tell an explicit user/API pause apart from one the OS forced —
    // revoked audio focus, headphones unplugged (AUDIO_BECOMING_NOISY), or a
    // remote/media-session controller. onIsPlayingChanged alone cannot
    // distinguish any of these — all drive playWhenReady to false — which
    // previously made every non-focus-loss pause indistinguishable from a
    // user pause on the Dart side. Mirrors, in spirit, how Phase 2
    // disambiguated stall-vs-pause on iOS via
    // timeControlStatus/reasonForWaitingToPlay.
    private var lastPlayWhenReadyChangeReason: Int =
        Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

    // Issue #137: whether the item currently loaded has already started
    // playback (isPlaying became true, or it reached STATE_ENDED) since the
    // last [loadMediaItem]/[stop]. "ready" means loaded-but-not-yet-started;
    // once this is true, STATE_READY with playWhenReady == false is a
    // paused item coming back from a seek/rebuffer, and is reported "paused".
    private var hasStartedPlayback: Boolean = false

    /**
     * Wire name for `STATE_READY` (issue #137): "playing" when
     * playWhenReady, otherwise "paused" if the item has already started
     * playback (a paused seek/rebuffer must return to the state the viewer
     * left it in, matching iOS) and "ready" only for the first ready after
     * load, before anything has played.
     */
    private fun readyStateName(playWhenReady: Boolean): String = when {
        playWhenReady -> "playing"
        hasStartedPlayback -> "paused"
        else -> "ready"
    }

    private val playerListener = object : Player.Listener {
        /**
         * Issue #125: whether ExoPlayer is currently sitting in a reported
         * error, in which case any state/isPlaying transition it emits is
         * error-derived noise rather than an ordinary transition worth
         * reporting to Dart.
         *
         * Media3 queues `EVENT_PLAYER_ERROR` BEFORE
         * `EVENT_PLAYBACK_STATE_CHANGED` (and before `onIsPlayingChanged`) —
         * see `ExoPlayerImpl.updatePlaybackInfo` in Media3 1.11.0 — so on a
         * failure Dart correctly receives `onError` first and then, a beat
         * later, the `STATE_IDLE` ("idle") the failure itself caused, or a
         * "paused" if the failure interrupted real playback. Applied as an
         * ordinary transition, that trailing event overwrote
         * `PlayerState.error` on the Dart side, making a failed load
         * indistinguishable from a viewer pause.
         *
         * `Player.getPlayerError()` is non-null from the moment the error is
         * raised until the next `prepare()`, which is exactly the window in
         * which those trailing events must be suppressed: a real recovery
         * always goes through `prepare()` (loadMediaItem/retry), which clears
         * it and re-opens reporting. Dart additionally latches the error
         * state itself, so an older cached native build without this
         * suppression still behaves correctly — see
         * `MediaPlayer._handleStateChanged`.
         */
        private fun isInReportedError(): Boolean = exoPlayer?.playerError != null

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Issue #125 — see isInReportedError().
            if (isInReportedError()) {
                android.util.Log.d(
                    "MediaPlayerInstance",
                    "Suppressing post-error playback state $playbackState (error already reported)"
                )
                return
            }

            val stateName = when (playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> "UNKNOWN"
            }
            android.util.Log.d("MediaPlayerInstance", "ExoPlayer state: $stateName, playWhenReady: ${exoPlayer?.playWhenReady}")

            val state = when (playbackState) {
                Player.STATE_IDLE -> "idle"
                Player.STATE_BUFFERING -> "buffering"
                Player.STATE_READY -> readyStateName(exoPlayer?.playWhenReady == true)
                Player.STATE_ENDED -> {
                    hasStartedPlayback = true
                    "completed"
                }
                else -> "idle"
            }

            // Issue #137: a "paused" derived from STATE_READY is a re-report
            // of an existing pause, never a new one, so it carries no
            // pauseReason (Dart's fromWireValue(null) -> null emits nothing on
            // pauseReasonStream).
            notifyStateChanged(state, playbackState == Player.STATE_BUFFERING)

            // Notify duration when player is ready
            if (playbackState == Player.STATE_READY) {
                notifyDurationChanged()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            lastPlayWhenReadyChangeReason = reason
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            onPipRelevantChange?.invoke()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            android.util.Log.d("MediaPlayerInstance", "IsPlaying changed: $isPlaying")
            onPipRelevantChange?.invoke()

            // Issue #125 — see isInReportedError(). A failure that interrupts
            // real playback drives isPlaying to false; reporting that as a
            // plain "paused" is what made a dead stream look like a viewer
            // pause.
            if (isInReportedError()) {
                android.util.Log.d(
                    "MediaPlayerInstance",
                    "Suppressing post-error isPlaying=$isPlaying (error already reported)"
                )
                return
            }

            // Issue #132: reaching STATE_ENDED drives isPlaying to false a few
            // milliseconds after onPlaybackStateChanged reported "completed".
            // Reporting that as "paused" overwrote the terminal state, so
            // PlayerState.completed never persisted. While the player sits in
            // STATE_ENDED a plain pause is not a fact worth reporting; the
            // state stays "completed" until seek/play/load moves it on.
            if (!isPlaying && exoPlayer?.playbackState == Player.STATE_ENDED) {
                android.util.Log.d(
                    "MediaPlayerInstance",
                    "Suppressing post-completion isPlaying=false (STATE_ENDED already reported)"
                )
                return
            }

            if (isPlaying) hasStartedPlayback = true
            val state = if (isPlaying) "playing" else "paused"

            // Issue #126: attribute the pause using ExoPlayer's own
            // PlayWhenReadyChangeReason, which onPlayWhenReadyChanged has
            // already captured into lastPlayWhenReadyChangeReason. Every
            // constant Media3 defines is mapped, and the wire strings must
            // stay identical to PlayerPauseReason.wireValue in
            // lib/src/core/media_player.dart —
            // test/native_contract/pause_reason_vocabulary_test.dart parses
            // this file as text and fails if they drift.
            //
            // Previously only AUDIO_FOCUS_LOSS was mapped and everything else
            // collapsed to null, which had two costs: USER_REQUEST — literally
            // PlayerPauseReason.user, already sitting in this field — never
            // reached Dart at all, and AUDIO_BECOMING_NOISY (headphones
            // unplugged; ExoPlayer pauses itself via
            // setHandleAudioBecomingNoisy(true), so it never round-trips
            // through Dart) arrived unattributed and read as a viewer pause.
            //
            // The two remaining Media3 constants are deliberately left
            // unmapped: END_OF_MEDIA_ITEM (5) is not a pause at all (the
            // player reaches STATE_ENDED, reported as "completed"), and
            // SUPPRESSED_TOO_LONG (6) is an ExoPlayer-internal suppression
            // with no consumer-meaningful cause. Both, like any unrecognized
            // future reason, map to null: Dart treats a missing reason as
            // "not attributed" and emits nothing, which is the safe failure
            // mode. Guessing "user" would be worse than silence, since that
            // is what a host keys "don't auto-recover" on.
            val pauseReason = if (isPlaying) {
                null
            } else {
                when (lastPlayWhenReadyChangeReason) {
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "user"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "audioFocusLoss"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "audioBecomingNoisy"
                    Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
                    else -> null
                }
            }
            notifyStateChanged(state, false, pauseReason)
        }

        override fun onPlayerError(error: PlaybackException) {
            // error.message frequently embeds the failing request URI (HttpDataSource /
            // manifest fetch failures), which may carry signed-cookie or DRM token query
            // params. Log.e is not stripped from release builds (see H-03), so redact it.
            android.util.Log.e(
                "MediaPlayerInstance",
                "Player error: ${LogSanitizer.redactUrls(error.message)} " +
                    "(errorCode=${error.errorCode}/${error.errorCodeName})"
            )
            val category = categorizeExoPlayerError(error.errorCode)
            val httpStatusCode = extractHttpStatusCode(error)
            notifyError(
                message = error.message ?: "Unknown playback error",
                category = category,
                nativeErrorCode = error.errorCodeName,
                httpStatusCode = httpStatusCode
            )
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            android.util.Log.d("MediaPlayerInstance", "Media metadata changed")
            notifyDurationChanged()
        }

        /**
         * Issue #134: a seek issued while paused (or otherwise not playing)
         * moved the player but produced no position event at all, because the
         * periodic tick in [startPositionUpdates] is deliberately silent
         * unless `isPlaying` or a stalled-but-intending-to-play buffer. The
         * Dart-side `PlaybackState.position` therefore stayed at its old
         * value until playback resumed.
         *
         * Emit exactly one `onPositionChanged` (same payload builder as the
         * tick, so `liveEdgeOffset`/`positionBasis` ride along) per seek,
         * regardless of play state. `DISCONTINUITY_REASON_SEEK_ADJUSTMENT` is
         * the follow-up when the renderer snaps to a sync point, so the final
         * position is the one reported. The periodic tick stays silent while
         * paused; this is a one-off, so it cannot look like a live "stall
         * watchdog" heartbeat.
         */
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                exoPlayer?.let { notifyPositionChanged(it.currentPosition) }
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // Wave E (DVR window duration): a live window's durationUs can
            // grow (or, once known, change) independently of a
            // playbackState/mediaMetadata transition -- e.g. as more
            // segments become available in the DVR window. Re-derive and
            // report it here too so a long-idle-in-STATE_READY live stream
            // doesn't get stuck reporting the window length it had at the
            // moment playback became ready. See notifyDurationChanged's doc.
            notifyDurationChanged()
        }

        override fun onTracksChanged(tracks: Tracks) {
            android.util.Log.d("MediaPlayerInstance", "Tracks changed")
            extractAndNotifyQualityTracks()
            extractAndNotifyAudioTracks()
            extractAndNotifySubtitleTracks()
        }
    }

    init {
        // Initialize data source factory with custom headers support
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Flutter Media Player")
        dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)

        initializeExoPlayer()
    }

    private fun initializeExoPlayer() {
        // Get buffer configuration from config
        val bufferConfig = config?.get("bufferConfig") as? Map<String, Any>
        val loadControl = BufferingHandler.createFromDartConfig(bufferConfig)

        exoPlayer = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .build()
            .apply {
                addListener(playerListener)
                // Apply initial configuration
                config?.let { applyConfig(it) }
            }

        // Apply audio attributes / focus / becoming-noisy handling. Must run after
        // applyConfig() (above) so that isMuted already reflects "startMuted" from the
        // initial config, and must also run when config is null (applyConfig only runs
        // when config != null, but every instance still needs its attributes set).
        updateAudioFocusHandling()

        // Start position updates
        startPositionUpdates()

        // Start bandwidth monitoring
        startBandwidthMonitoring()
    }

    /**
     * Config staleness fix: [newConfig], when present, is the current
     * top-level (per-player) config snapshot from `MediaPlayer.load()` on
     * the Dart side -- the same wire shape `initialize`/`updateConfig`
     * already send (see [updateConfig]). Replaces [config] wholesale
     * *before* any of the config-dependent work below runs
     * ([activeStreamingConfig] for [applyStreamingTrackSelectionConstraints]
     * and [buildMediaItem]'s liveLatency, the `adaptiveCacheConfig` read,
     * and the `autoPlay` read at the bottom of this method), so all of them
     * see the item currently being loaded's actual config rather than
     * whatever was current at `initialize()`/the last explicit
     * `updateConfig()` call.
     *
     * Deliberately does NOT call [applyConfig] (unlike [updateConfig], which
     * does) -- `applyConfig`'s volume/speed/looping/`startMuted` writes are
     * meant for an explicit, intentional config change, not an implicit
     * side effect of every single item load. In particular, re-applying
     * `startMuted` here would silently undo a runtime `setMuted()` call:
     * `config`'s `startMuted` key is never updated when
     * [MediaPlayerManager.setMuted] runs (only [isMuted] is), unlike
     * `volume`/`speed`/`boxFit`, which the *Dart* `_config` field this map
     * is serialized from IS kept in sync with by `setVolume`/`setSpeed`/
     * `setBoxFit` (see those methods in media_player.dart) -- so
     * reapplying only the config-derived reads below, and leaving
     * `applyConfig`'s runtime-state-affecting writes untouched here, is
     * what keeps a user's in-progress mute state (or any other
     * `applyConfig`-driven state this config snapshot doesn't authoritatively
     * own) intact across a reload.
     *
     * Every Dart entry point that reaches this method now carries that
     * snapshot: `load`, and -- as of the playlist-path fix -- `setPlaylist`
     * and `skipToIndex` too (the latter being what `skipToNext`,
     * `skipToPrevious` and playlist auto-advance funnel through). [newConfig]
     * is therefore only `null` when an older cached Dart build, predating
     * that wiring, is talking to this native build; in that case [config]
     * (whatever it already was) is left untouched, exactly as before.
     */
    fun loadMediaItem(mediaItem: Map<String, Any>, newConfig: Map<String, Any>? = null) {
        if (newConfig != null) {
            config = newConfig
        }

        val url = mediaItem["url"] as? String ?: return
        val httpHeaders = mediaItem["httpHeaders"] as? Map<String, String>

        // Store current media item (for live stream detection)
        currentMediaItem = mediaItem
        // Issue #110: a new load gets its own chance to log the manifest-anchor
        // diagnostic (see currentLiveEdgeOffsetMs) — this item may or may not
        // share the previous one's defect.
        liveOffsetAnchorWarningLogged = false
        // Issue #137: a new item has not started playback yet.
        hasStartedPlayback = false

        android.util.Log.d("MediaPlayerInstance", "Loading media: $url")

        // Release any previous DRM handler before loading new media.
        drmHandler = null

        // Clear previous track data immediately to prevent stale UI
        notifyQualityTracksChanged(emptyList())
        notifyAudioTracksChanged(emptyList())
        notifySubtitleTracksChanged(emptyList())

        val uri = Uri.parse(url)

        // Wave D: HlsConfig/DashConfig wiring. Whichever config applies to
        // this item (HlsConfig when its resolved streaming format is HLS,
        // DashConfig when DASH — the item's explicit `streamingFormat` hint
        // if it carries one, else path-based inference; same resolution as
        // the media-source selection a few lines below) drives the
        // ExoPlayer track-selector's bitrate constraints regardless of
        // media-source type.
        applyStreamingTrackSelectionConstraints(activeStreamingConfig(mediaItem))

        // Determine which DataSource.Factory to use (custom headers or default).
        //
        // Issue #127: the whole header map must be handed to
        // `setDefaultRequestProperties` in ONE call. That method REPLACES the
        // factory's default request properties -- it delegates to
        // `HttpDataSource.RequestProperties.clearAndSet`, which is
        // `Map.clear()` followed by `Map.putAll()` -- it does NOT merge. The
        // previous implementation called it once per entry from inside a
        // `forEach`, so every call wiped the preceding ones and only the LAST
        // header of the map ever reached the wire (e.g. an item carrying both
        // `Authorization` and `Referer` sent whichever iterated last, and
        // which one that was depended on the map's iteration order). This is
        // also why `DrmHandler.buildRequestHeaders` accumulates into a single
        // map before its own single `setDefaultRequestProperties` call, and
        // why `DrmHandler`'s per-key `setKeyRequestProperty(key, value)` --
        // which IS additive -- is safe to call in a loop.
        val activeDataSourceFactory: androidx.media3.datasource.DataSource.Factory =
            if (httpHeaders != null && httpHeaders.isNotEmpty()) {
                val customHttpFactory = DefaultHttpDataSource.Factory()
                    .setUserAgent("Flutter Media Player")
                    .setDefaultRequestProperties(httpHeaders)
                DefaultDataSource.Factory(context, customHttpFactory)
            } else {
                dataSourceFactory
            }

        // If the media item carries a drmConfig, create a DrmHandler and obtain a
        // DrmSessionManager so that ExoPlayer can decrypt the content. Read here
        // (ahead of the C-03b block below) because the caching decision itself
        // depends on drmConfig being absent.
        @Suppress("UNCHECKED_CAST")
        val drmConfig = mediaItem["drmConfig"] as? Map<String, Any>

        // --- C-03b: transparent adaptive-stream segment caching (Android only) ---
        // Wraps activeDataSourceFactory in a CacheDataSource.Factory backed by the
        // shared, process-wide SimpleCache — but ONLY when ALL of: this player's
        // config opted in (AdaptiveCacheConfig.enabled), the URL is HLS/DASH, and
        // the item carries no drmConfig. A DRM-configured item must never have its
        // segments written to the plaintext on-disk cache — see
        // AdaptiveCacheConfig's dartdoc for the full rationale — so drmConfig !=
        // null short-circuits this entirely (the shared cache isn't even
        // acquired). Progressive (non-HLS/DASH) media is intentionally excluded
        // too: C-03a already covers progressive caching via explicit
        // download-then-play through CacheService, and mixing that with a second,
        // transparent caching path for the same file would be confusing and
        // redundant.
        @Suppress("UNCHECKED_CAST")
        val adaptiveCacheConfig = config?.get("adaptiveCacheConfig") as? Map<String, Any>
        val adaptiveCachingEnabled = adaptiveCacheConfig?.get("enabled") as? Boolean ?: false
        val cacheAwareDataSourceFactory: androidx.media3.datasource.DataSource.Factory =
            if (adaptiveCachingEnabled && drmConfig == null && isAdaptiveStreamItem(mediaItem)) {
                try {
                    val maxSizeBytes = (adaptiveCacheConfig?.get("maxCacheSizeBytes") as? Number)
                        ?.toLong() ?: DEFAULT_ADAPTIVE_CACHE_MAX_SIZE_BYTES
                    val simpleCache = acquireAdaptiveCache(maxSizeBytes)
                    CacheDataSource.Factory()
                        .setCache(simpleCache)
                        .setUpstreamDataSourceFactory(activeDataSourceFactory)
                        // A corrupt/unreadable cache entry falls back to the
                        // upstream factory rather than failing playback outright —
                        // this is an opt-in performance/offline convenience, not a
                        // feature playback correctness should ever depend on.
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                } catch (e: Exception) {
                    android.util.Log.e(
                        "MediaPlayerInstance",
                        "Failed to enable adaptive segment cache, falling back to " +
                            "uncached playback: ${e.message}",
                        e
                    )
                    activeDataSourceFactory
                }
            } else {
                activeDataSourceFactory
            }

        // --- DRM wiring ---
        val mediaSource: MediaSource

        if (drmConfig != null) {
            android.util.Log.d("MediaPlayerInstance", "DRM config found, initializing DrmHandler")
            val handler = DrmHandler(context, playerId, methodChannel)
            val drmSessionManager = handler.createDrmSessionManager(drmConfig)

            if (drmSessionManager != null) {
                // Attach the DRM session manager directly to the per-format factory so that
                // HlsMediaSource / DashMediaSource / ProgressiveMediaSource all acquire a
                // Widevine or ClearKey license automatically during prepare().
                mediaSource = when (streamingFormatOf(mediaItem)) {
                    FORMAT_HLS ->
                        androidx.media3.exoplayer.hls.HlsMediaSource.Factory(
                            activeDataSourceFactory
                        ).setDrmSessionManagerProvider { _ -> drmSessionManager }
                            .createMediaSource(buildMediaItem(uri))

                    FORMAT_DASH ->
                        androidx.media3.exoplayer.dash.DashMediaSource.Factory(
                            activeDataSourceFactory
                        ).setDrmSessionManagerProvider { _ -> drmSessionManager }
                            .createMediaSource(buildMediaItem(uri))

                    else ->
                        androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                            activeDataSourceFactory
                        ).setDrmSessionManagerProvider { _ -> drmSessionManager }
                            .createMediaSource(buildMediaItem(uri))
                }

                drmHandler = handler
                android.util.Log.d("MediaPlayerInstance", "DRM media source created successfully")
            } else {
                // Fail-closed (wave 2 security hardening): a DRM-configured item
                // whose DrmSessionManager could not be created — invalid config,
                // unsupported scheme, or the minWidevineSecurityLevel policy
                // rejecting this device (see DrmHandler.createDrmSessionManager /
                // validateDrmConfig) — must never fall back to unprotected
                // playback. DrmHandler has already emitted
                // onDrmSessionUpdate(state=error) via notifyDrmError(), so the
                // Dart-side errorStream/drmSessionStream already knows why.
                // Refuse to build ANY media source and stop whatever was
                // previously loaded so nothing plays.
                android.util.Log.e(
                    "MediaPlayerInstance",
                    "Failed to create DRM session manager - refusing to load DRM-configured media without protection"
                )
                currentMediaItem = null
                exoPlayer?.apply {
                    stop()
                    clearMediaItems()
                }
                currentMediaSource = null
                return
            }
        } else {
            // Non-DRM path. cacheAwareDataSourceFactory is either
            // activeDataSourceFactory unchanged (adaptive caching off, not an
            // HLS/DASH URL, or wrapping failed) or that same factory wrapped in
            // the shared CacheDataSource — see the C-03b block above.
            mediaSource = createMediaSource(uri, cacheAwareDataSourceFactory)
        }

        exoPlayer?.apply {
            // Stop current playback if any
            stop()
            clearMediaItems()

            // Set new media source
            setMediaSource(mediaSource)
            prepare()

            android.util.Log.d("MediaPlayerInstance", "Media prepared, autoPlay: ${config?.get("autoPlay")}")

            // Set playWhenReady based on autoPlay - explicitly set false if not auto-playing
            playWhenReady = config?.get("autoPlay") as? Boolean ?: false
        }

        // Ensure the active PlayerView has the (possibly freshly created) ExoPlayer
        // attached.  If getPlayerView() was called by a new host (e.g. fullscreen)
        // after the player was created, playerView.setPlayer(exoPlayer) may not yet
        // have been called on the new view — re-attach here to be safe.
        activeView?.setPlayer(exoPlayer)

        currentMediaSource = mediaSource
    }

    /**
     * True when [candidate] is, key for key, the item this instance already
     * has loaded ([currentMediaItem]) AND that item is still live in the
     * player (prepared, not stopped, not finished) -- i.e. there is real
     * in-progress playback that a reload would destroy.
     *
     * Issue #79: [setPlaylist] used to call [loadMediaItem] unconditionally,
     * so a consumer that keeps the native playlist populated incrementally
     * (a sliding window of "current + next few", re-issued as the viewer
     * advances -- the only workable shape when playback authorisation is
     * scoped per item and pre-authorising a 40-item playlist would mean ~80
     * round-trips before the first frame) restarted the item under the
     * viewer on every extension. Re-issuing a playlist purely to change
     * `mode`/`repeatMode` had the same cost. This is the guard that makes
     * those calls free.
     *
     * The comparison is whole-map structural equality, deliberately NOT an
     * `id` check:
     *
     *  - An `id` match is not sufficient. A consumer may legitimately
     *    re-issue the same `id` *expecting* a real reload: refreshed
     *    signed-cookie / `Authorization` values in `httpHeaders`, a rotated
     *    token or rotated `headers` inside `drmConfig`, or a re-signed `url`
     *    for the same logical episode. Each of those changes some key of
     *    this map, so whole-map equality lets them through as the genuine
     *    reloads they are. (This also covers every key [loadMediaItem]
     *    actually reads -- `url`, `httpHeaders`, `drmConfig` -- plus
     *    `isLive`, which is read later, without an enumerated list that
     *    could go stale as new keys are added.)
     *  - An `id` match is not necessary either, and a missing/null `id` must
     *    never be self-identifying: two items are not "the same item" merely
     *    by virtue of both being anonymous. Under whole-map equality a null
     *    `id` only ever matches another null `id` while the rest of the map
     *    still has to match -- and the `url` guard below makes sure that
     *    "rest of the map" always contains real, non-null content, since
     *    [loadMediaItem] returns before assigning [currentMediaItem] when
     *    `url` is absent.
     *
     * Note that the *config* plays no part in this comparison: a changed
     * per-player config never by itself makes an unchanged item "different"
     * and so never forces a reload (see [setPlaylist]).
     *
     * Values here are MethodChannel-decoded primitives / Lists / Maps, all
     * of which implement structural `equals`, so `==` is a deep compare.
     *
     * The playback-state condition matters as much as the item comparison:
     * [stop] leaves [currentMediaItem] set but puts ExoPlayer in
     * `STATE_IDLE` with no media items, and a finished item sits in
     * `STATE_ENDED`. In both cases there is nothing in progress to preserve
     * and the caller means "start this", so those states fall through to a
     * normal reload exactly as before this fix.
     */
    private fun isAlreadyLoadedAndInProgress(candidate: Map<String, Any>): Boolean {
        val loaded = currentMediaItem ?: return false
        if (candidate["url"] as? String == null) return false

        val playbackState = exoPlayer?.playbackState ?: return false
        if (playbackState != Player.STATE_READY && playbackState != Player.STATE_BUFFERING) {
            return false
        }

        return candidate == loaded
    }

    /**
     * Re-emits the events a load would have produced, for the case where
     * [setPlaylist] skipped the load because the target item is already
     * playing (issue #79).
     *
     * The Dart side's `setPlaylist()` historically assumed a load always
     * follows: it clears its cached quality/audio/subtitle track lists and
     * moves to `buffering`, then waits for native to repopulate them.
     * `MediaPlayer._isPlaylistReloadSkipped` now mirrors the guard above and
     * skips that reset when it can tell the item is unchanged, but the two
     * comparisons are made independently on either side of the channel -- so
     * this re-emit is the safety net that keeps Dart coherent if they ever
     * disagree (an older cached Dart build talking to a newer native build,
     * most obviously). Sends current playback state, current duration and
     * the current track lists: everything a consumer could be waiting on
     * after a `setPlaylist` call.
     *
     * Deliberately does not touch playback itself -- position, playWhenReady
     * and speed are exactly what the skipped reload was protecting.
     */
    private fun notifyCurrentStateAfterSkippedLoad() {
        val player = exoPlayer ?: return

        val state = when (player.playbackState) {
            Player.STATE_IDLE -> "idle"
            Player.STATE_BUFFERING -> "buffering"
            Player.STATE_READY -> readyStateName(player.playWhenReady)
            Player.STATE_ENDED -> "completed"
            else -> "idle"
        }
        notifyStateChanged(state, player.playbackState == Player.STATE_BUFFERING)
        notifyDurationChanged()
        extractAndNotifyQualityTracks()
        extractAndNotifyAudioTracks()
        extractAndNotifySubtitleTracks()
    }

    /**
     * Declares (or refreshes) the native playlist, points it at
     * [startIndex], and loads that item -- unless it is already the item
     * playing right now.
     *
     * Config staleness fix (playlist path): [newConfig], when present, is
     * the current top-level (per-player) config snapshot sent by
     * `MediaPlayer.setPlaylist()` on the Dart side -- the same wire shape
     * `initialize`/`updateConfig`/`load` already send. It replaces [config]
     * wholesale *before* any config-dependent work runs (see the inline
     * comment below), and is forwarded to [loadMediaItem], which -- exactly
     * as on the `load` path -- deliberately does NOT re-run [applyConfig]:
     * see [loadMediaItem]'s doc for why reapplying volume/speed/`startMuted`
     * on every item load would undo an in-progress runtime [setMuted] call.
     * It is `null` when an older cached Dart build (that sends only
     * playerId/playlist/startIndex) is talking to this native build; in that
     * case [config] is left untouched, exactly as before that fix.
     *
     * Issue #79: the playlist contents and the position pointer ALWAYS
     * refresh -- that is the whole point of re-issuing a playlist (extending
     * a sliding window, changing `mode`/`repeatMode`). Only the *load* is
     * conditional: when the item at [startIndex] is byte-for-byte the item
     * already loaded and genuinely in progress
     * ([isAlreadyLoadedAndInProgress]), playback is left running untouched
     * and Dart is re-synced through [notifyCurrentStateAfterSkippedLoad]
     * instead of being restarted.
     *
     * The two behaviours compose deliberately: storing [newConfig] never by
     * itself forces a reload. A `setPlaylist` that carries a *changed*
     * config for an unchanged, in-progress item stores that config -- so the
     * next real load (a skip, an auto-advance, an explicit `load`) uses it
     * -- but does NOT restart the item under the viewer. `updateConfig` is
     * the API for applying config to live playback immediately; `load` is
     * the API for applying it *and* reloading.
     */
    fun setPlaylist(
        playlist: Map<String, Any>,
        startIndex: Int,
        newConfig: Map<String, Any>? = null
    ) {
        // Replace the stored config first, unconditionally, so it is in
        // place before ANY config-dependent work below -- including the
        // early-return paths (malformed/empty payload) and the issue-#79
        // skip path, where silently dropping the caller's freshest snapshot
        // would reintroduce exactly the staleness this fix exists to remove.
        // [loadMediaItem] performs the same replacement itself from
        // [newConfig] (that is where the contract is documented); doing it
        // here too is an idempotent no-op on the normal path, not a second,
        // divergent way to apply config.
        if (newConfig != null) {
            config = newConfig
        }

        val items = playlist["items"] as? List<Map<String, Any>> ?: return

        // The playlist contents and the position pointer ALWAYS refresh --
        // that is the whole point of re-issuing a playlist (extending the
        // window, changing mode/repeatMode). Only the load below is
        // conditional (issue #79).
        currentPlaylist = items
        currentIndex = startIndex.coerceIn(0, items.size - 1)

        if (items.isEmpty()) return

        val target = items[currentIndex]
        if (isAlreadyLoadedAndInProgress(target)) {
            android.util.Log.d(
                "MediaPlayerInstance",
                "setPlaylist(): item at index $currentIndex is already loaded and playing - " +
                    "keeping playback and re-syncing Dart state instead of reloading"
            )
            notifyCurrentStateAfterSkippedLoad()
            return
        }

        loadMediaItem(target, newConfig)
    }

    fun play() {
        exoPlayer?.playWhenReady = true
    }

    fun pause() {
        exoPlayer?.playWhenReady = false
    }

    fun stop() {
        // Issue #137: stop() unloads the item (STATE_IDLE, no media items);
        // the next thing to be loaded has not started.
        hasStartedPlayback = false
        exoPlayer?.apply {
            stop()
            clearMediaItems()
        }
    }

    fun seekTo(position: Int) {
        exoPlayer?.seekTo(position.toLong())
    }

    fun setVolume(volume: Float) {
        val clampedVolume = volume.coerceIn(0f, 1f)
        originalVolume = clampedVolume
        exoPlayer?.volume = clampedVolume
    }

    fun setPlaybackSpeed(speed: Float) {
        exoPlayer?.setPlaybackSpeed(speed.coerceIn(0.25f, 4f))
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        exoPlayer?.volume = if (muted) 0f else originalVolume
        // Re-evaluate audio focus / becoming-noisy handling now that mute state changed:
        // muting drops focus handling (see updateAudioFocusHandling()), unmuting restores it.
        updateAudioFocusHandling()
    }

    fun setBoxFit(boxFit: String) {
        val resizeMode = when (boxFit.lowercase()) {
            "cover" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            "fitwidth" -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
            "fitheight" -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
            "none" -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            "scaledown" -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT // "contain" and default
        }

        activeView?.setResizeMode(resizeMode)
    }

    fun setSubtitleTrack(subtitleTrack: Map<String, Any>?) {
        if (subtitleTrack == null) {
            // Disable subtitles
            exoPlayer?.let { player ->
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .build()
                android.util.Log.d("MediaPlayerInstance", "Subtitles disabled")
            }
            return
        }

        val trackId = subtitleTrack["id"] as? String ?: return
        android.util.Log.d("MediaPlayerInstance", "Setting subtitle track: ${subtitleTrack["title"]}, id: $trackId")

        exoPlayer?.let { player ->
            val currentTracks = player.currentTracks
            var targetGroup: Tracks.Group? = null
            var targetTrackIndex = -1

            // Find the text track group and index matching the requested subtitle
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_TEXT) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        val formatId = format.id ?: "subtitle_$i"
                        if (formatId == trackId) {
                            targetGroup = group
                            targetTrackIndex = i
                            break
                        }
                    }
                    if (targetGroup != null) break
                }
            }

            if (targetGroup != null && targetTrackIndex >= 0) {
                // Override track selection to the specific subtitle
                val override = TrackSelectionOverride(
                    targetGroup.mediaTrackGroup,
                    listOf(targetTrackIndex)
                )

                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(override)
                    .build()

                android.util.Log.d("MediaPlayerInstance", "Subtitle track override applied")
            } else {
                android.util.Log.w("MediaPlayerInstance", "Subtitle track not found: $trackId")
            }
        }
    }

    fun setQualityTrack(qualityTrack: Map<String, Any>) {
        val trackId = qualityTrack["id"] as? String ?: return
        android.util.Log.d("MediaPlayerInstance", "Setting quality track: ${qualityTrack["name"]}, id: $trackId")

        exoPlayer?.let { player ->
            val currentTracks = player.currentTracks
            var targetGroup: Tracks.Group? = null
            var targetTrackIndex = -1

            // Find the video track group and index matching the requested quality
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        val formatId = "${format.width}x${format.height}_${format.bitrate}"
                        if (formatId == trackId) {
                            targetGroup = group
                            targetTrackIndex = i
                            break
                        }
                    }
                    if (targetGroup != null) break
                }
            }

            if (targetGroup != null && targetTrackIndex >= 0) {
                // Override track selection to the specific quality
                val override = TrackSelectionOverride(
                    targetGroup.mediaTrackGroup,
                    listOf(targetTrackIndex)
                )

                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(override)
                    .build()

                android.util.Log.d("MediaPlayerInstance", "Quality track override applied")
            } else {
                android.util.Log.w("MediaPlayerInstance", "Quality track not found: $trackId")
            }
        }
    }

    fun setAudioTrack(audioTrack: Map<String, Any>) {
        val trackId = audioTrack["id"] as? String ?: return
        android.util.Log.d("MediaPlayerInstance", "Setting audio track: ${audioTrack["name"]}, id: $trackId")

        exoPlayer?.let { player ->
            val currentTracks = player.currentTracks
            var targetGroup: Tracks.Group? = null
            var targetTrackIndex = -1

            // Find the audio track group and index matching the requested audio track
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_AUDIO) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        val formatId = format.id ?: "audio_$i"
                        if (formatId == trackId) {
                            targetGroup = group
                            targetTrackIndex = i
                            break
                        }
                    }
                    if (targetGroup != null) break
                }
            }

            if (targetGroup != null && targetTrackIndex >= 0) {
                // Override track selection to the specific audio track
                val override = TrackSelectionOverride(
                    targetGroup.mediaTrackGroup,
                    listOf(targetTrackIndex)
                )

                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(override)
                    .build()

                android.util.Log.d("MediaPlayerInstance", "Audio track override applied")
            } else {
                android.util.Log.w("MediaPlayerInstance", "Audio track not found: $trackId")
            }
        }
    }

    fun enableAutoQuality() {
        android.util.Log.d("MediaPlayerInstance", "Enabling auto quality (ABR)")

        exoPlayer?.let { player ->
            // Clear all track overrides to enable adaptive bitrate selection
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .build()

            android.util.Log.d("MediaPlayerInstance", "Auto quality enabled - track overrides cleared")
        }
    }

    /**
     * Restarts playback at [index] -- including when [index] is the index
     * already playing.
     *
     * Config staleness fix (playlist path): [newConfig] carries the current
     * config snapshot sent by `MediaPlayer.skipToIndex()` on the Dart side
     * (which is also what `skipToNext`/`skipToPrevious`/playlist auto-advance
     * route through) and is forwarded to [loadMediaItem] on exactly the same
     * terms as [setPlaylist] -- see that method's and [loadMediaItem]'s docs.
     * `null` from an older cached Dart build leaves [config] untouched.
     *
     * Issue #79: this method deliberately does NOT carry the "already
     * loaded, skip the reload" guard [setPlaylist] gained, even when [index]
     * is the current index.
     *
     * The two methods mean different things. `setPlaylist` declares/refreshes
     * the queue, and "the item at startIndex happens to be the one playing"
     * is incidental to that. `skipToIndex` means "(re)start the item at this
     * index" -- and skipping to the index you are already on is a documented
     * restart. Dart depends on exactly that: `Playlist.nextIndex` returns
     * `currentIndex` under [MediaRepeatMode.single] (and under
     * [MediaRepeatMode.all] for a single-item playlist), and
     * `MediaPlayer._handlePlaybackCompleted` implements repeat-one by
     * calling `skipToIndex(nextIndex)` on completion. Guarding this method
     * would silently break repeat-one, and would also break the plain
     * "replay the item I just finished" case.
     *
     * `skipToNext`/`skipToPrevious` are Dart-side wrappers over this method
     * and inherit the same semantics.
     */
    fun skipToIndex(index: Int, newConfig: Map<String, Any>? = null) {
        currentPlaylist?.let { playlist ->
            if (index in 0 until playlist.size) {
                currentIndex = index
                loadMediaItem(playlist[index], newConfig)
            }
        }
    }

    /**
     * Config staleness fix: shares one source of truth with the `config`
     * parameter [loadMediaItem] now also accepts (see that method's doc) --
     * both simply overwrite [config] wholesale. There is nothing to
     * reconcile between "the config sent with the last `load()`" and "the
     * config sent via the last explicit `updateConfig()` call": whichever
     * happened most recently is what [config] holds, exactly mirroring the
     * Dart-side `MediaPlayer._config` field both wire payloads are
     * serialized from (a call to either one, on the Dart side, is what
     * updates `_config` in the first place). Unlike [loadMediaItem],
     * this DOES call [applyConfig] -- an explicit `updateConfig()` call is
     * exactly the "intentional config change, apply it now" case that
     * method's doc says [loadMediaItem] deliberately avoids.
     */
    fun updateConfig(newConfig: Map<String, Any>) {
        config = newConfig
        applyConfig(newConfig)
    }

    fun getPlayerView(): MediaPlayerView {
        // Always create a NEW MediaPlayerView for the requesting host so that
        // each UiKitView / AndroidView host gets its own PlayerView wired to the
        // same ExoPlayer instance.  ExoPlayer supports rendering to multiple
        // PlayerViews as long as only one is active at a time: we detach the
        // previous view's player reference before returning the new view so the
        // old host shows a black frame instead of contending for the surface.
        //
        // This mirrors the iOS approach where MediaPlayerInstance.getPlayerView()
        // creates a new AVPlayerLayer per host and AVPlayer supports multiple
        // layers simultaneously.  ExoPlayer does NOT support multiple PlayerViews
        // simultaneously, so we must detach the old one.
        android.util.Log.d(
            "MediaPlayerInstance",
            "getPlayerView(): creating new PlayerView for host; detaching previous view (had player: ${activeView?.let { true } ?: false})"
        )

        // Detach the ExoPlayer from whichever PlayerView is the current live
        // host.  This prevents the "single View parent" crash and ensures the
        // old inline host goes black cleanly while the new host (e.g. fullscreen)
        // renders immediately.
        activeView?.setPlayer(null)

        val newView = MediaPlayerView(context, exoPlayer)
        newView.onDisposed = { disposed -> onPlayerViewDisposed(disposed) }
        viewTracker.add(newView)
        return newView
    }

    /**
     * A host view was disposed (main thread). If it was the active one, hand
     * the player to the newest surviving host so it does not stay black until
     * a remount; if it was not active, it is simply dropped. Mirrors iOS
     * `onDeinit` -> `activateTopmostView()` (issue #162). The disposed view has
     * already detached its own player. After [dispose] the tracker is empty, so
     * a late callback is a no-op; [reclaimVideoSurface] keeps working because
     * it just re-attaches to whichever view is active.
     */
    private fun onPlayerViewDisposed(disposed: MediaPlayerView) {
        val promoted = viewTracker.remove(disposed)
        val player = exoPlayer
        if (promoted != null && player != null) {
            android.util.Log.d(
                "MediaPlayerInstance",
                "onPlayerViewDisposed(): active host disposed; re-attaching player to surviving host (${viewTracker.size} live)"
            )
            promoted.setPlayer(player)
        }
    }

    fun isPlaying(): Boolean {
        return exoPlayer?.isPlaying ?: false
    }

    /** Decoded video size as (width, height) with pixel aspect applied to width; null until known. */
    fun videoSize(): Pair<Int, Int>? {
        val size = exoPlayer?.videoSize ?: return null
        if (size.width <= 0 || size.height <= 0) return null
        return Pair((size.width * size.pixelWidthHeightRatio).toInt().coerceAtLeast(1), size.height)
    }

    /// Re-attach the ExoPlayer to the most recently created PlayerView.
    /// Called when the Dart side sends `reclaimVideoSurface` (i.e. when a new
    /// AndroidView host mounts and [_onPlatformViewCreated] fires).  The latest
    /// [getPlayerView()] call already created a fresh [MediaPlayerView] and stored
    /// it as the active view; here we just ensure ExoPlayer is re-wired to it.
    fun reclaimVideoSurface() {
        android.util.Log.d(
            "MediaPlayerInstance",
            "reclaimVideoSurface: (re)attaching exoPlayer to current playerView (view=${activeView != null}, player=${exoPlayer != null})"
        )
        activeView?.setPlayer(exoPlayer)
    }

    fun getBufferHealth(): Map<String, Any> {
        return bufferingHandler.getBufferHealth(exoPlayer, bandwidthMeter)
    }

    fun dispose() {
        // Stop position updates
        stopPositionUpdates()

        // Stop bandwidth monitoring
        stopBandwidthMonitoring()

        // Detach the player from the active view before releasing ExoPlayer so
        // the PlayerView surface is cleanly released and does not hold a dangling
        // player reference.
        activeView?.setPlayer(null)

        exoPlayer?.apply {
            removeListener(playerListener)
            release()
        }
        exoPlayer = null
        viewTracker.clear()
        currentMediaItem = null

        // Release DRM resources.
        drmHandler = null
    }

    /**
     * C-03b: true when the item currently being loaded is an adaptive-manifest
     * format (HLS or DASH — see [streamingFormatOf]); progressive media is the
     * only case this returns false for. These are the only formats the shared
     * segment cache is wired for.
     */
    private fun isAdaptiveStreamItem(mediaItem: Map<String, Any>?): Boolean {
        val format = streamingFormatOf(mediaItem)
        return format == FORMAT_HLS || format == FORMAT_DASH
    }

    /**
     * Issue #87: resolves the streaming format of [mediaItem] — the explicit
     * `streamingFormat` hint the Dart layer sends (`MediaItem.streamingFormat`,
     * one of `"hls"`/`"dash"`/`"progressive"`) when present, otherwise
     * inference from the URL. An unknown/absent hint falls back to inference,
     * so an older Dart build that never sends the key behaves exactly as
     * before.
     *
     * Mirrors `MediaItem.resolvedStreamingFormat` on the Dart side and
     * `MediaPlayerManager.swift`'s `streamingFormat(of:)` on iOS — all three
     * MUST stay in lockstep, since Dart decides `isSeekable`/`dvrEnabled` from
     * its answer while native decides the media-source type and which of
     * hlsConfig/dashConfig applies from this one.
     */
    private fun streamingFormatOf(mediaItem: Map<String, Any>?): String {
        when ((mediaItem?.get("streamingFormat") as? String)?.lowercase()) {
            FORMAT_HLS -> return FORMAT_HLS
            FORMAT_DASH -> return FORMAT_DASH
            FORMAT_PROGRESSIVE -> return FORMAT_PROGRESSIVE
        }
        val url = mediaItem?.get("url") as? String ?: return FORMAT_PROGRESSIVE
        return inferStreamingFormat(url)
    }

    /**
     * Issue #87: infers the streaming format from [url]'s PATH only —
     * query string and fragment are stripped first, and the test is
     * `endsWith` (case-insensitive), not `contains`. A signed URL such as
     * `…/manifest.mpd?token=…` is therefore DASH, and a rewritten path such
     * as `/hls.m3u8-archive/eu/manifest.mpd` is DASH rather than being
     * captured by the HLS branch as it was before this fix. Never throws:
     * `Uri.parse` is lenient on Android, and a null/blank path degrades to a
     * plain truncation at the first `?`/`#`.
     */
    private fun inferStreamingFormat(url: String): String {
        val path = (
            try {
                Uri.parse(url).path
            } catch (e: Exception) {
                null
            } ?: url.substringBefore('?').substringBefore('#')
            ).lowercase()
        return when {
            path.endsWith(".m3u8") -> FORMAT_HLS
            path.endsWith(".mpd") -> FORMAT_DASH
            else -> FORMAT_PROGRESSIVE
        }
    }

    /**
     * Wave D / issue #87: returns the top-level (per-player) HlsConfig/
     * DashConfig map that applies to [mediaItem] — HlsConfig when its
     * resolved format is HLS, DashConfig when it is DASH, `null` for
     * progressive media (which has no streaming config). Configs are never
     * cross-applied: a player configured with only `hlsConfig` that loads a
     * DASH item gets `null` here, exactly as if neither were configured
     * (Dart emits a debug-only diagnostic for that case — see
     * `MediaPlayer._warnMissingStreamingConfig`). Both configs are
     * serialized unconditionally by MediaPlayer._configToMap on the Dart
     * side (see streaming_config.dart's toMap()); this mirrors that same
     * format -> config resolution on the native side.
     */
    private fun activeStreamingConfig(mediaItem: Map<String, Any>?): Map<String, Any>? {
        val topConfig = config ?: return null
        return when (streamingFormatOf(mediaItem)) {
            FORMAT_HLS -> {
                @Suppress("UNCHECKED_CAST")
                topConfig["hlsConfig"] as? Map<String, Any>
            }
            FORMAT_DASH -> {
                @Suppress("UNCHECKED_CAST")
                topConfig["dashConfig"] as? Map<String, Any>
            }
            else -> null
        }
    }

    /**
     * Wave E (DVR window duration): whether DVR is enabled for the item
     * currently loaded ([currentMediaItem]'s `url`), i.e.
     * `HlsConfig.enableDvr`/`DashConfig.enableDvr` — whichever config
     * applies, via [activeStreamingConfig]. `false` (and therefore "not
     * seekable") for anything without a loaded item or without a matching
     * streaming config, matching every other DVR-gated default in this file
     * and in `NotificationHandler.kt`'s `isSeekable`.
     *
     * Used by [notifyDurationChanged] to decide whether a live window's
     * duration may be reported at all — see that method's doc for why this
     * must be re-derived from the same config both [applyStreamingTrackSelectionConstraints]
     * and `NotificationHandler.isSeekable` already read, rather than
     * invented as a new source of truth.
     */
    private fun currentDvrEnabled(): Boolean {
        val mediaItem = currentMediaItem ?: return false
        val streamingConfig = activeStreamingConfig(mediaItem)
        return streamingConfig?.get("enableDvr") as? Boolean ?: false
    }

    /**
     * Wave D: builds the Media3 [MediaItem] for [uri], applying
     * `HlsConfig.liveLatency`/`DashConfig.liveLatency` (whichever applies —
     * see [activeStreamingConfig]) as a [MediaItem.LiveConfiguration] target
     * offset when present. Used in place of a bare `MediaItem.fromUri(uri)`
     * everywhere a media source is built (both the DRM and non-DRM paths in
     * [loadMediaItem]) so the live-latency target applies regardless of
     * whether the item is DRM-protected.
     */
    private fun buildMediaItem(uri: Uri): MediaItem {
        // currentMediaItem is assigned at the top of loadMediaItem(), before
        // any media source is built, so it is always the item this URI
        // belongs to — which is what carries the explicit `streamingFormat`
        // hint that decides which streaming config applies.
        val streamingConfig = activeStreamingConfig(currentMediaItem)
        val liveLatencyMs = (streamingConfig?.get("liveLatencyMs") as? Number)?.toLong()

        val builder = MediaItem.Builder().setUri(uri)
        if (liveLatencyMs != null) {
            builder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(liveLatencyMs)
                    .build()
            )
        }
        return builder.build()
    }

    /**
     * Wave D: applies `StreamingConfig.enableAdaptiveBitrate`/`maxBitrate`/
     * `minBitrate` (from whichever of HlsConfig/DashConfig [streamingConfig]
     * is) to the player's [DefaultTrackSelector]. When adaptive bitrate is
     * disabled, `forceHighestSupportedBitrate` locks selection onto a single
     * fixed video track (the highest bitrate within the configured bounds)
     * instead of letting ExoPlayer adapt between renditions — there is no
     * dedicated Media3 API to "disable ABR" directly, so this is the standard
     * technique for it. No-op when the player's track selector is not a
     * [DefaultTrackSelector] (should not happen — ExoPlayer.Builder creates
     * one by default and this instance never overrides it).
     */
    private fun applyStreamingTrackSelectionConstraints(streamingConfig: Map<String, Any>?) {
        val trackSelector = exoPlayer?.trackSelector as? DefaultTrackSelector ?: return

        val enableAdaptiveBitrate = streamingConfig?.get("enableAdaptiveBitrate") as? Boolean ?: true
        val maxBitrate = (streamingConfig?.get("maxBitrate") as? Number)?.toInt()
        val minBitrate = (streamingConfig?.get("minBitrate") as? Number)?.toInt()

        val parameters = trackSelector.buildUponParameters()
            .setMaxVideoBitrate(maxBitrate ?: Int.MAX_VALUE)
            .setMinVideoBitrate(minBitrate ?: 0)
            .setForceHighestSupportedBitrate(!enableAdaptiveBitrate)
            .build()

        trackSelector.setParameters(parameters)
        android.util.Log.d(
            "MediaPlayerInstance",
            "applyStreamingTrackSelectionConstraints: enableAdaptiveBitrate=$enableAdaptiveBitrate " +
                "maxBitrate=$maxBitrate minBitrate=$minBitrate"
        )
    }

    /**
     * Builds the Media3 [MediaSource] for [uri]. The source type follows the
     * currently-loading item's resolved streaming format ([streamingFormatOf]
     * on [currentMediaItem]) — the host's explicit `MediaItem.streamingFormat`
     * when it set one, else path-based inference — so a DASH manifest behind
     * an HLS-looking path, or an extension-less manifest endpoint, is loaded
     * with the right source instead of being sniffed out of the raw URL
     * string (issue #87).
     */
    private fun createMediaSource(uri: Uri, dataSourceFactory: DataSource.Factory = this.dataSourceFactory): MediaSource {
        return when (streamingFormatOf(currentMediaItem)) {
            FORMAT_HLS -> {
                HlsMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(buildMediaItem(uri))
            }
            FORMAT_DASH -> {
                DashMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(buildMediaItem(uri))
            }
            else -> {
                ProgressiveMediaSource.Factory(dataSourceFactory)
                    .createMediaSource(buildMediaItem(uri))
            }
        }
    }

    private fun applyConfig(config: Map<String, Any>) {
        exoPlayer?.apply {
            // Apply volume
            (config["volume"] as? Double)?.let {
                val vol = it.toFloat()
                originalVolume = vol
                volume = vol
            }

            // Apply playback speed
            (config["speed"] as? Double)?.let { setPlaybackSpeed(it.toFloat()) }

            // Apply muted state
            (config["startMuted"] as? Boolean)?.let {
                isMuted = it
                if (it) volume = 0f
            }

            // Apply looping
            (config["looping"] as? Boolean)?.let {
                repeatMode = if (it) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
        }

        // Apply BoxFit
        (config["boxFit"] as? String)?.let { setBoxFit(it) }

        // Enable ExoPlayer wake-lock and wi-fi lock so playback continues when the
        // screen is off.  Full background-audio support on Android additionally
        // requires the host app to run a foreground service with a media notification
        // (ExoPlayer's MediaSessionService or a custom Service); this flag is the
        // minimum necessary player-side configuration.
        val allowBackground = config["allowBackgroundPlayback"] as? Boolean ?: false
        exoPlayer?.setWakeMode(
            if (allowBackground) C.WAKE_MODE_NETWORK else C.WAKE_MODE_NONE
        )
        android.util.Log.d("MediaPlayerInstance", "allowBackgroundPlayback=$allowBackground, wakeMode=${if (allowBackground) "NETWORK" else "NONE"}")
    }

    /**
     * (Re)applies ExoPlayer's audio attributes, audio-focus handling, and
     * becoming-noisy handling based on the current [isMuted] state.
     *
     * - [AudioAttributes] with `USAGE_MEDIA` / `CONTENT_TYPE_MOVIE` tell Android (and other
     *   apps) what kind of audio stream this is, which is required for the system to make
     *   correct ducking/interruption decisions. This is the same classification ExoPlayer's
     *   own demo app uses for a general-purpose media player handling both audio and video.
     * - `handleAudioFocus = true` (ExoPlayer's `setAudioAttributes(attrs, handleAudioFocus)`)
     *   is what makes ExoPlayer request audio focus on play(), duck/pause on transient loss,
     *   and pause on permanent loss, per the standard `AudioManager` contract. ExoPlayer does
     *   NOT do any of this by default — `ExoPlayer.Builder` defaults to no focus handling
     *   unless this is explicitly opted into (documented ExoPlayer behavior, unchanged across
     *   2.x releases including 2.19.1); ExoPlayer.Builder.setAudioAttributes() was never
     *   called at all in this file previously (see initializeExoPlayer()), so prior to this
     *   change focus was not handled at all.
     * - `setHandleAudioBecomingNoisy` is gated the same way: a muted instance has no audible
     *   output, so pausing it when headphones are unplugged serves no purpose and would be a
     *   surprising side effect (e.g. for a muted autoplay preview that should keep advancing).
     *
     * When [isMuted] is true we pass `handleAudioFocus = false` and disable becoming-noisy
     * handling: a silent player has nothing to lose by not holding focus, and — because
     * Android audio focus is granted to one listener at a time system-wide, not scoped per
     * app — this also prevents a muted preview instance from stealing focus away from (or
     * being paused by focus loss from) another *audible* instance of this same plugin, e.g.
     * a real player elsewhere in the same app. Multiple concurrent *audible* instances of
     * this plugin will still contend for focus with each other exactly as they would with any
     * other app, since each MediaPlayerInstance owns an independent ExoPlayer with its own
     * focus request; this is a known, accepted limitation of per-instance focus handling and
     * is not addressed by this change (see report).
     */
    private fun updateAudioFocusHandling() {
        val handleAudioFocus = !isMuted
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.CONTENT_TYPE_MOVIE)
            .build()
        exoPlayer?.setAudioAttributes(audioAttributes, handleAudioFocus)
        exoPlayer?.setHandleAudioBecomingNoisy(handleAudioFocus)
        android.util.Log.d(
            "MediaPlayerInstance",
            "updateAudioFocusHandling: isMuted=$isMuted handleAudioFocus=$handleAudioFocus"
        )
    }

    private fun startPositionUpdates() {
        stopPositionUpdates() // Ensure we don't have multiple runnables

        positionUpdateHandler = Handler(Looper.getMainLooper())
        positionUpdateRunnable = object : Runnable {
            override fun run() {
                exoPlayer?.let { player ->
                    // Issue #88: previously gated on `player.isPlaying` alone,
                    // which is false the moment playback rebuffers
                    // (STATE_BUFFERING) — so a stall produced NO position
                    // events at all and `liveEdgeOffset` froze at its last
                    // value instead of visibly growing away from the live
                    // edge, defeating the stall signal this event now carries.
                    // Also sampling while the host still WANTS to play
                    // (playWhenReady) but is stalled fixes that. Deliberately
                    // still silent while genuinely paused (playWhenReady
                    // false) and while idle/ended — unchanged behaviour for
                    // every non-stall case.
                    val stalledButIntendingToPlay = player.playWhenReady &&
                        player.playbackState == Player.STATE_BUFFERING
                    if (player.isPlaying || stalledButIntendingToPlay) {
                        notifyPositionChanged(player.currentPosition)
                    }
                }
                positionUpdateHandler?.postDelayed(this, 500)
            }
        }
        positionUpdateHandler?.post(positionUpdateRunnable!!)
    }

    private fun stopPositionUpdates() {
        positionUpdateRunnable?.let { runnable ->
            positionUpdateHandler?.removeCallbacks(runnable)
        }
        positionUpdateRunnable = null
        positionUpdateHandler = null
    }

    private fun startBandwidthMonitoring() {
        stopBandwidthMonitoring() // Ensure we don't have multiple runnables

        bandwidthUpdateHandler = Handler(Looper.getMainLooper())
        bandwidthUpdateRunnable = object : Runnable {
            override fun run() {
                exoPlayer?.let { player ->
                    // Get current bandwidth estimate from ExoPlayer
                    val currentBandwidth = getCurrentBandwidthEstimate(player)
                    if (currentBandwidth > 0) {
                        notifyBandwidthChanged(currentBandwidth)
                    }
                }
                // Update every 2 seconds
                bandwidthUpdateHandler?.postDelayed(this, 2000)
            }
        }
        bandwidthUpdateHandler?.post(bandwidthUpdateRunnable!!)
    }

    private fun stopBandwidthMonitoring() {
        bandwidthUpdateRunnable?.let { runnable ->
            bandwidthUpdateHandler?.removeCallbacks(runnable)
        }
        bandwidthUpdateRunnable = null
        bandwidthUpdateHandler = null
    }

    private fun getCurrentBandwidthEstimate(@Suppress("UNUSED_PARAMETER") player: ExoPlayer): Long {
        // Read measured network throughput from the DefaultBandwidthMeter that
        // was supplied to ExoPlayer.Builder.  bitrateEstimate is in bits/sec,
        // which matches what the Dart side expects (onBandwidthChanged delivers
        // bits/sec and StreamingService.updateBandwidth() stores it as-is).
        //
        // The estimate returns 0 until the meter has observed at least one
        // download; that is expected and matches previous behaviour.
        //
        // DEVICE VERIFICATION REQUIRED: confirm bitrateEstimate tracks actual
        // network changes (e.g. simulate throttling) on a real device.
        return try {
            bandwidthMeter.bitrateEstimate
        } catch (e: Exception) {
            android.util.Log.e("MediaPlayerInstance", "Error getting bandwidth estimate: ${e.message}")
            0L
        }
    }

    private fun notifyStateChanged(state: String, isBuffering: Boolean, pauseReason: String? = null) {
        try {
            android.util.Log.d("MediaPlayerInstance", "State changed: $state, isBuffering: $isBuffering, pauseReason: $pauseReason")
            val arguments = mutableMapOf<String, Any>(
                "playerId" to playerId,
                "state" to state,
                "isBuffering" to isBuffering,
                "bufferPercentage" to (exoPlayer?.bufferedPercentage ?: 0)
            )
            // Issue #126: attached for any "paused" event ExoPlayer
            // attributes — "user", "audioFocusLoss", "audioBecomingNoisy" or
            // "remote". Omitted entirely (never sent as null) when the pause
            // has no confident attribution, so Dart's
            // PlayerPauseReason.fromWireValue returns null and
            // pauseReasonStream stays silent rather than guessing. See
            // onIsPlayingChanged/onPlayWhenReadyChanged above and
            // MediaPlayer._handleStateChanged / pauseReasonStream on the Dart
            // side. iOS mirrors this key in
            // MediaPlayerManager.swift's notifyStateChanged.
            pauseReason?.let { arguments["pauseReason"] = it }
            methodChannel.invokeMethod("onStateChanged", arguments)
        } catch (e: Exception) {
            // Handle potential exceptions when invoking method channel
            android.util.Log.e("MediaPlayerInstance", "Error notifying state change", e)
            e.printStackTrace()
        }
    }

    /**
     * Issue #88 (no live-edge signal): the offset of the playhead from the
     * live edge in milliseconds, or `null` when the question does not apply
     * (VOD) or ExoPlayer cannot answer it yet.
     *
     * Primary source is [Player.getCurrentLiveOffset], ExoPlayer's own answer
     * to exactly this question — it already accounts for the manifest's
     * live-edge definition and the current `Timeline.Window`'s live offset
     * bookkeeping, so there is no reason to hand-roll the arithmetic when the
     * platform exposes it directly. It returns [C.TIME_UNSET] when the current
     * item is not live or the offset is not yet known.
     *
     * Documented fallback for the `C.TIME_UNSET` case: for a live window whose
     * length is known, "distance from the playhead to the end of the currently
     * known window" is the same quantity, because [Player.getCurrentPosition]
     * and [Timeline.Window.durationUs] are both window-relative and share one
     * zero point (see [notifyDurationChanged]'s doc) — so
     * `window.durationMs - player.currentPosition` is the distance from the
     * playhead to the live edge. Coerced to >= 0: the two values are sampled a
     * few instructions apart and the window end can legitimately be observed
     * slightly behind the playhead.
     *
     * `null` (rather than 0) when neither source can answer, so Dart reports
     * `liveEdgeOffset == null` / `isAtLiveEdge == false` instead of the far
     * more dangerous "0ms behind the edge".
     *
     * Deliberately NOT gated on [currentDvrEnabled], unlike
     * [notifyDurationChanged]: the DVR gate there exists to avoid handing a
     * consumer a scrubbable *range* it has no permission to seek within, and
     * that reasoning does not apply to a read-only health signal. A live
     * stream without DVR is exactly as prone to the frozen-playhead ambiguity
     * this value resolves, so it gets the value too.
     *
     * Issue #109 — [Player.getCurrentLiveOffset] is NOT trusted unconditionally
     * any more; it is sanity-checked against the known window duration first.
     * `BasePlayer.getCurrentLiveOffset()` (media3-common 1.11.0) computes
     * `window.getCurrentUnixTimeMs() - window.windowStartTimeMs -
     * getContentPosition()` — i.e. it derives the live edge from the
     * manifest's unix-time anchor (`windowStartTimeMs`, which for DASH is
     * `manifest.availabilityStartTimeMs` plus the window's offset into the
     * period), not from the window's own segment timeline. Those two are
     * *usually* consistent, but nothing enforces it: a packager that
     * anchors `availabilityStartTimeMs` to broadcast start while re-basing
     * the segment timeline to a rolling window produces a
     * `getCurrentLiveOffset()` that reports broadcast age, not distance from
     * the edge — and it is a real, finite number, not [C.TIME_UNSET], so the
     * old "unconditional trust, `C.TIME_UNSET`-only fallback" logic below
     * could never catch it. Observed on a real manifest (issue #109):
     * `liveEdgeOffset=1973165ms` (~33 min) reported against a `duration`
     * (window length) of `61466ms`, while the playhead (`position=57732ms`)
     * was genuinely ~3.7s from the edge — the bounded fallback computes that
     * correct value from the exact same window at the exact same instant.
     *
     * The gate: for a live window whose length is known
     * (`window.durationUs != C.TIME_UNSET`), an offset *larger than the
     * window itself* is impossible by construction — the live edge cannot be
     * further from the playhead than the window is long — so a `reported`
     * value that fails `reported <= window.durationMs` is provably wrong and
     * the bounded fallback is used instead. When the window length is NOT
     * known, `reported` is trusted as-is: there is no bound to check it
     * against, and rejecting an answer we cannot actually disprove would
     * throw away real signal (e.g. very early after a live item loads,
     * before the window's duration has been established) for no evidence of
     * a fault.
     *
     * Reject-and-fall-back rather than clamp-to-window: clamping an invalid
     * `reported` to `window.durationMs` would report "playhead is exactly at
     * the start of the window", which is its own fabrication — the fallback
     * (`window.durationMs - player.currentPosition`) is a genuinely
     * independent, correct computation of the same quantity from data that
     * is not derived from the poisoned unix-time anchor, so preferring it
     * costs nothing and is actually right rather than merely bounded.
     *
     * See [warnLiveOffsetAnchorInconsistentOnce] for the one-time diagnostic
     * this rejection also triggers (issue #110): the same poisoned anchor is
     * why `liveLatency` has no effect on affected streams, and that failure
     * is otherwise silent and unattributable.
     */
    private fun currentLiveEdgeOffsetMs(player: ExoPlayer): Long? {
        return try {
            val timeline = player.currentTimeline
            if (timeline.isEmpty) return null
            val window = Timeline.Window()
            timeline.getWindow(player.currentMediaItemIndex, window)

            val windowDurationKnown = window.durationUs != C.TIME_UNSET
            // Issue #120: the #109 sanity guard lives in
            // [trustedPublishedLiveOffsetMs] so `publishedLiveEdgeOffset`
            // shares it; a rejected value falls through to the bounded
            // fallback below (and was flagged once, issue #110).
            val trusted = trustedPublishedLiveOffsetMs(player, window)
            if (trusted != null) return trusted.coerceAtLeast(0L)

            if (!window.isLive() || !windowDurationKnown) return null
            (window.durationMs - player.currentPosition).coerceAtLeast(0L)
        } catch (e: Exception) {
            android.util.Log.e("MediaPlayerInstance", "Error computing live edge offset", e)
            null
        }
    }

    /**
     * Issue #109 sanity guard, shared by [currentLiveEdgeOffsetMs] and
     * [currentPublishedLiveEdgeOffsetMs] (issue #120) so the two can never
     * disagree about what counts as a trustworthy
     * [Player.getCurrentLiveOffset]. Returns the raw (signed, unclamped)
     * reported value, or `null` when it is [C.TIME_UNSET] (not live / not yet
     * known) or provably wrong: for a window whose length is known, an offset
     * larger than the window itself is impossible, so it is rejected and
     * flagged once per item via [warnLiveOffsetAnchorInconsistentOnce]
     * (issue #110). With an unknown window length there is no bound to
     * disprove it against, so it is trusted. The caller decides what to do on
     * `null`: the legacy field falls back to a bounded computation, the
     * published field reports `null`.
     */
    private fun trustedPublishedLiveOffsetMs(player: ExoPlayer, window: Timeline.Window): Long? {
        val reported = player.currentLiveOffset
        if (reported == C.TIME_UNSET) return null
        val windowDurationKnown = window.durationUs != C.TIME_UNSET
        if (!windowDurationKnown || reported <= window.durationMs) return reported
        // reported > window.durationMs: provably wrong (issue #109).
        warnLiveOffsetAnchorInconsistentOnce(reported, window.durationMs)
        return null
    }

    /**
     * Issue #120: `publishedLiveEdgeOffset` -- distance from the *published*
     * live edge, the quantity Dart's `PlaybackState.publishedLiveEdgeOffset`
     * documents as comparable across platforms. This is
     * [Player.getCurrentLiveOffset] after the shared #109 guard
     * ([trustedPublishedLiveOffsetMs]), and deliberately NOT the bounded
     * window-length fallback [currentLiveEdgeOffsetMs] uses: that fallback
     * measures distance to the end of the *loaded* window, a different
     * quantity, so substituting it would make the value mean two things.
     * Unknowable -> `null` (not live, unknown, rejected by the guard, or an
     * exception).
     *
     * Signed and NOT clamped to >= 0, unlike [currentLiveEdgeOffsetMs]: the
     * point of this field is to report the truth, and a small negative is
     * genuine jitter while the edge advances between samples.
     */
    private fun currentPublishedLiveEdgeOffsetMs(player: ExoPlayer): Long? {
        return try {
            val timeline = player.currentTimeline
            if (timeline.isEmpty) return null
            val window = Timeline.Window()
            timeline.getWindow(player.currentMediaItemIndex, window)
            if (!window.isLive()) return null
            trustedPublishedLiveOffsetMs(player, window)
        } catch (e: Exception) {
            android.util.Log.e("MediaPlayerInstance", "Error computing published live edge offset", e)
            null
        }
    }

    /**
     * Issue #110: one-time-per-item diagnostic logged when
     * [currentLiveEdgeOffsetMs] rejects an out-of-window
     * [Player.getCurrentLiveOffset] value (issue #109's fault). This method
     * is called from [notifyPositionChanged]'s 500ms tick, so it is guarded
     * by [liveOffsetAnchorWarningLogged] (reset per-item in [loadMediaItem])
     * to log at most once per loaded item rather than twice a second for as
     * long as the stream plays — mirroring the tone and once-per-key
     * mechanism of the Dart-side
     * `MediaPlayer._warnMissingStreamingConfig`/[MediaItem.resolvedStreamingFormat]
     * diagnostic, adapted here to a plain (non-debug-gated) `Log.w`: unlike
     * that diagnostic this is a native-only, production-relevant signal with
     * no Dart-side equivalent to assert-gate it behind, and it is
     * unconditionally cheap (one log line per item, not per tick).
     *
     * What this implies for the stream, spelled out in the message because
     * it is not obvious from the numbers alone: [Player.getCurrentLiveOffset]
     * derives the live edge from the manifest's unix-time anchor
     * (`windowStartTimeMs`/`availabilityStartTimeMs`), and ExoPlayer's live
     * *join* position (`MediaItem.LiveConfiguration.targetOffsetMs`, i.e.
     * this package's `liveLatency` config) is computed from that exact same
     * anchor (`windowDefaultStartPositionUs`, derived from the same
     * `nowInWindowUs` this diagnostic proves is wrong). A manifest whose
     * anchor disagrees with its own segment timeline therefore also breaks
     * `liveLatency`: the requested join offset is computed against a live
     * edge that is minutes away from where the segment timeline actually
     * is, so ExoPlayer clamps the join to the real live edge regardless of
     * the configured target — see issue #110, which this diagnostic exists
     * to make attributable rather than silently ignored.
     */
    private fun warnLiveOffsetAnchorInconsistentOnce(reportedMs: Long, windowDurationMs: Long) {
        if (liveOffsetAnchorWarningLogged) return
        liveOffsetAnchorWarningLogged = true
        android.util.Log.w(
            "MediaPlayerInstance",
            "Live stream's reported live-edge offset (${reportedMs}ms) exceeds its own " +
                "DVR window duration (${windowDurationMs}ms) — impossible by construction, " +
                "so it is being discarded in favor of a bounded fallback computation. This " +
                "means the manifest's time anchor (availabilityStartTime for DASH) is " +
                "inconsistent with its segment timeline: Player.getCurrentLiveOffset() is " +
                "reporting broadcast age, not distance from the live edge. Consequence: " +
                "MediaConfig's liveLatency (HlsConfig/DashConfig.liveLatency) will NOT take " +
                "effect on this stream, because ExoPlayer derives the live join position from " +
                "this same anchor and clamps it to the real live edge regardless of the " +
                "configured target offset. This is a manifest/packaging defect, not something " +
                "this package can correct — see " +
                "https://github.com/zionmedianetwork/zmedia_player/issues/110."
        )
    }

    /**
     * Issue #88 (position basis flag): which timeline the `position` reported
     * by [notifyPositionChanged] is measured against, as the wire strings the
     * Dart `PositionBasis` enum parses (`"absolute"` / `"liveWindow"`).
     *
     * `"liveWindow"` for ANY live item on Android, DVR enabled or not:
     * [Player.getCurrentPosition] is documented as the position within the
     * *current window*, and for a live item that window's start slides forward
     * in wall-clock time. This is derived from [Timeline.Window.isLive] —
     * ExoPlayer's own manifest-derived detection, the same source
     * [notifyDurationChanged] reports `isLive` from — rather than from the
     * Dart-supplied `MediaItem.isLive` flag or the app-level `enableDvr`
     * config, because what is being described here is a property of the
     * timeline ExoPlayer actually built, not of what the host asked for.
     *
     * Note this legitimately differs from iOS, which reports `"absolute"` for
     * a live item *without* DVR (there, position is the `AVPlayerItem`'s own
     * absolute timeline and only gets translated to window-relative when the
     * DVR window is in play — see `MediaPlayerManager.swift`). Reporting each
     * platform's actual basis is the entire point of the field; normalising it
     * to a lie on one platform would defeat it.
     */
    private fun currentPositionBasis(player: ExoPlayer): String {
        return try {
            val timeline = player.currentTimeline
            if (timeline.isEmpty) return "absolute"
            val window = Timeline.Window()
            timeline.getWindow(player.currentMediaItemIndex, window)
            if (window.isLive()) "liveWindow" else "absolute"
        } catch (e: Exception) {
            android.util.Log.e("MediaPlayerInstance", "Error computing position basis", e)
            "absolute"
        }
    }

    /**
     * Issue #88: `liveEdgeOffset` and `positionBasis` ride this existing
     * 500ms event (see [startPositionUpdates]) rather than getting a channel
     * event of their own — they are sampled from the same tick that produces
     * `position` and are only ever meaningful alongside it, so a second
     * high-frequency event would be pure overhead.
     *
     * `liveEdgeOffset` is omitted from the map entirely (rather than sent as
     * a sentinel) when unknown; `MediaPlayer._handlePositionChanged` on the
     * Dart side reads a missing key as `null`, the same as it does for an
     * older native build that never sends it.
     */
    private fun notifyPositionChanged(position: Long) {
        try {
            val player = exoPlayer
            val arguments = mutableMapOf<String, Any>(
                "playerId" to playerId,
                "position" to position.toInt(),
                "positionBasis" to (player?.let { currentPositionBasis(it) } ?: "absolute")
            )
            player?.let { p ->
                currentLiveEdgeOffsetMs(p)?.let { arguments["liveEdgeOffset"] = it.toInt() }
                // Issue #120: omitted when unknowable, like `liveEdgeOffset`.
                currentPublishedLiveEdgeOffsetMs(p)?.let { arguments["publishedLiveEdgeOffset"] = it.toInt() }
            }
            methodChannel.invokeMethod("onPositionChanged", arguments)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Wave E (DVR window duration): for VOD, `player.duration` (the total
     * media duration) is reported unchanged from before this change. For a
     * live item, `player.duration`/the current [Timeline.Window]'s
     * `durationUs` is ExoPlayer's own notion of the *currently known
     * seekable span* — buffer start to live edge — not the total elapsed
     * time the stream has been broadcasting, which is unbounded/unknowable
     * for a genuine live source and would be misleading to report as
     * "duration". That span is exactly the DVR window: reporting it here is
     * what lets `PlaybackState.duration` (and, downstream,
     * `NotificationHandler`'s `METADATA_KEY_DURATION`) carry a real
     * scrubber range instead of staying unknown for the lifetime of a live
     * item — the bug this method exists to fix.
     *
     * Deliberately gated on [currentDvrEnabled] even though the window's
     * `durationUs` is a native ExoPlayer property independent of that app
     * config flag: reporting *any* duration for a live-without-DVR item
     * would hand `NotificationHandler` (and any other consumer of
     * `PlaybackState.duration`) a scrubbable range while
     * `MediaPlayer.isSeekable`/`ACTION_SEEK_TO` still (correctly) withhold
     * seek permission — precisely the half-wired "permission without a
     * range, or a range without permission" defect class this fix removes.
     * `NotificationHandler.isSeekable` independently re-derives and
     * enforces the same gate from `isLive`/`dvrEnabled` before trusting
     * whatever is sent here, so this is belt-and-braces, not the only
     * guard — but there is no reason to *originate* a value that must then
     * be suppressed downstream.
     *
     * `durationUs` can be `C.TIME_UNSET` (nothing known yet, e.g. the
     * playlist has only just loaded) or can legitimately grow across
     * repeated calls as more of the DVR window becomes available. This
     * method makes no attempt to predict or estimate a not-yet-known
     * value — it simply reports whatever is currently known, and is
     * invoked again on every `onTimelineChanged` (see `playerListener`
     * below) as well as the existing `onPlaybackStateChanged`/
     * `onMediaMetadataChanged` triggers, so a live window's duration is
     * kept current as it grows. `NotificationHandler`'s anti-regression
     * guard (see its `updateState` doc) means a later, larger value is
     * always accepted; a transient unknown (0) is not.
     *
     * Position remains window-relative already — `player.currentPosition`
     * (see `notifyPositionChanged`/`startPositionUpdates`) is documented by
     * ExoPlayer as the position within the *current window*, i.e. the same
     * offset-from-window-start basis as `durationUs` — so no separate
     * position translation is needed for a DVR window: position and
     * duration already share the same zero point.
     *
     * That window-relative basis has a cost this doc used to leave unstated
     * (issue #88): because the window START also slides forward for a live
     * item, a playhead healthily riding the live edge reports a roughly
     * CONSTANT position — indistinguishable, from position alone, from a
     * genuinely frozen playhead. `notifyPositionChanged` therefore also
     * reports `positionBasis` (so a host knows which basis it is reading)
     * and `liveEdgeOffset` (which, unlike position, grows without bound
     * against a frozen playhead) on the same event. See
     * [currentLiveEdgeOffsetMs] / [currentPositionBasis].
     *
     * The `isLive` value in the reported event now comes from
     * [Timeline.Window.isLive] (ExoPlayer's own manifest-derived
     * detection) rather than the Dart-supplied [MediaItem.isLive] flag this
     * method previously echoed back unchanged. The two should agree for any
     * correctly configured live item; where they don't (e.g. a live URL
     * loaded without `MediaItem.isLive: true`), the native value is the
     * more trustworthy source for a *duration* event specifically, since
     * it's what actually decided whether `durationUs` means "total media
     * duration" or "current DVR window length" a few lines above.
     */
    private fun notifyDurationChanged() {
        try {
            val player = exoPlayer ?: return
            val timeline = player.currentTimeline
            if (timeline.isEmpty) return

            val window = Timeline.Window()
            timeline.getWindow(player.currentMediaItemIndex, window)
            val isLive = window.isLive()

            val durationMs: Long = when {
                !isLive ->
                    if (player.duration != C.TIME_UNSET) player.duration else 0L
                isLive && window.isSeekable && window.durationUs != C.TIME_UNSET &&
                    currentDvrEnabled() ->
                    window.durationMs
                else -> 0L
            }

            if (durationMs > 0) {
                val arguments = mapOf(
                    "playerId" to playerId,
                    "duration" to durationMs.toInt(),
                    "isLive" to isLive
                )
                methodChannel.invokeMethod("onDurationChanged", arguments)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun notifyBandwidthChanged(bandwidth: Long) {
        try {
            val arguments = mapOf(
                "playerId" to playerId,
                "bandwidth" to bandwidth
            )
            methodChannel.invokeMethod("onBandwidthChanged", arguments)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun extractAndNotifyQualityTracks() {
        exoPlayer?.let { player ->
            val qualityTracks = mutableListOf<Map<String, Any>>()
            val currentTracks = player.currentTracks

            // Extract video tracks
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_VIDEO && group.length > 0) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)

                        // Skip if format doesn't have valid dimensions or bitrate
                        if (format.width <= 0 || format.height <= 0 || format.bitrate <= 0) {
                            continue
                        }

                        val trackId = "${format.width}x${format.height}_${format.bitrate}"
                        val trackName = "${format.height}p (${(format.bitrate / 1000)}kbps)"

                        qualityTracks.add(mapOf(
                            "id" to trackId,
                            "name" to trackName,
                            "bitrate" to format.bitrate,
                            "width" to format.width,
                            "height" to format.height,
                            "frameRate" to (format.frameRate.takeIf { it > 0 } ?: 30.0),
                            "isSelected" to group.isTrackSelected(i),
                            "isAvailable" to true,
                            "codec" to (format.codecs ?: "unknown")
                        ))
                    }
                }
            }

            // Sort by bitrate (highest first for better UX)
            qualityTracks.sortByDescending { it["bitrate"] as Int }

            if (qualityTracks.isNotEmpty()) {
                android.util.Log.d("MediaPlayerInstance", "Found ${qualityTracks.size} quality tracks")
                notifyQualityTracksChanged(qualityTracks)
            }
        }
    }

    private fun notifyQualityTracksChanged(tracks: List<Map<String, Any>>) {
        try {
            val arguments = mapOf(
                "playerId" to playerId,
                "tracks" to tracks
            )
            methodChannel.invokeMethod("onQualityTracksChanged", arguments)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun extractAndNotifyAudioTracks() {
        exoPlayer?.let { player ->
            val audioTracks = mutableListOf<Map<String, Any>>()
            val currentTracks = player.currentTracks

            // Extract audio tracks
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_AUDIO && group.length > 0) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)

                        // Build track ID
                        val trackId = format.id ?: "audio_$i"

                        // Build track name from label or language
                        val trackName = format.label
                            ?: format.language?.let { getLanguageName(it) }
                            ?: "Audio Track ${i + 1}"

                        audioTracks.add(mapOf(
                            "id" to trackId,
                            "name" to trackName,
                            "language" to (format.language ?: ""),
                            "codec" to (format.codecs ?: "unknown"),
                            "channels" to (format.channelCount.takeIf { it > 0 } ?: 2),
                            "sampleRate" to (format.sampleRate.takeIf { it > 0 } ?: 48000),
                            "bitrate" to format.bitrate,
                            "isSelected" to group.isTrackSelected(i),
                            "isAvailable" to true
                        ))
                    }
                }
            }

            // ALWAYS notify, even with empty list (to clear UI when switching videos)
            android.util.Log.d("MediaPlayerInstance", "Found ${audioTracks.size} audio tracks")
            notifyAudioTracksChanged(audioTracks)
        }
    }

    private fun notifyAudioTracksChanged(tracks: List<Map<String, Any>>) {
        try {
            val arguments = mapOf(
                "playerId" to playerId,
                "tracks" to tracks
            )
            methodChannel.invokeMethod("onAudioTracksChanged", arguments)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun extractAndNotifySubtitleTracks() {
        exoPlayer?.let { player ->
            val subtitleTracks = mutableListOf<Map<String, Any>>()
            val currentTracks = player.currentTracks

            // Extract text/subtitle tracks
            for (group in currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_TEXT && group.length > 0) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)

                        // Build track ID
                        val trackId = format.id ?: "subtitle_$i"

                        // Build track title from label or language
                        val trackTitle = format.label
                            ?: format.language?.let { getLanguageName(it) }
                            ?: "Subtitle ${i + 1}"

                        // Detect subtitle format from MIME type
                        val subtitleFormat = when (format.sampleMimeType) {
                            "application/x-subrip", "text/x-ssa" -> "srt"
                            "text/vtt" -> "webvtt"
                            "text/x-ass" -> "ass"
                            "text/x-ssa" -> "ssa"
                            "application/ttml+xml" -> "ttml"
                            else -> "srt"
                        }

                        subtitleTracks.add(mapOf(
                            "id" to trackId,
                            "title" to trackTitle,
                            "language" to (format.language ?: ""),
                            "format" to subtitleFormat,
                            "isSelected" to group.isTrackSelected(i),
                            "isDefault" to ((format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0)
                        ))
                    }
                }
            }

            // ALWAYS notify, even with empty list (to clear UI when switching to video without subtitles)
            android.util.Log.d("MediaPlayerInstance", "Found ${subtitleTracks.size} subtitle tracks")
            notifySubtitleTracksChanged(subtitleTracks)
        }
    }

    private fun notifySubtitleTracksChanged(tracks: List<Map<String, Any>>) {
        try {
            val arguments = mapOf(
                "playerId" to playerId,
                "tracks" to tracks
            )
            methodChannel.invokeMethod("onSubtitleTracksChanged", arguments)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun getLanguageName(languageCode: String): String {
        return when (languageCode.lowercase()) {
            "en" -> "English"
            "es" -> "Spanish"
            "fr" -> "French"
            "de" -> "German"
            "it" -> "Italian"
            "pt" -> "Portuguese"
            "ru" -> "Russian"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese"
            "ar" -> "Arabic"
            "hi" -> "Hindi"
            "tr" -> "Turkish"
            "nl" -> "Dutch"
            "pl" -> "Polish"
            "sv" -> "Swedish"
            "da" -> "Danish"
            "fi" -> "Finnish"
            "no" -> "Norwegian"
            "cs" -> "Czech"
            else -> languageCode.uppercase()
        }
    }

    /**
     * H-01: maps ExoPlayer's [PlaybackException.errorCode] onto the small,
     * cross-platform error-category vocabulary shared with the Dart mapper
     * (see `MediaErrorCategory` in lib/src/core/exceptions.dart) and mirrored
     * on iOS by `MediaPlayerInstance.categorize(_:)` in MediaPlayerManager.swift.
     * All three call sites must stay in lockstep — the Dart test suite
     * (test/exceptions/error_category_vocabulary_test.dart) parses this
     * file's category string literals as text and fails if they drift from
     * the Dart vocabulary, since ExoPlayer's Kotlin constants can't be
     * introspected from a pure-Dart test.
     *
     * Range groupings below follow ExoPlayer 2.19's documented
     * PlaybackException error-code space (general: 1000s, I/O: 2000s,
     * parsing/content: 3000s, decoder: 4000s, audio track: 5000s,
     * DRM: 6000s). NEEDS BUILD/ON-DEVICE VERIFICATION — this file is not
     * compiled as part of this change.
     */
    private fun categorizeExoPlayerError(errorCode: Int): String {
        return when {
            // Bad HTTP status / missing resource — the server responded, just
            // not with usable content.
            errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "HTTP"
            // Remaining 2000-2999 I/O errors: connection failures, timeouts,
            // permission/cleartext issues — could not reach/read the source.
            errorCode in 2000..2999 -> "NETWORK"
            // 3000-3999 container/manifest parsing errors, plus
            // BEHIND_LIVE_WINDOW (1002) and out-of-range reads: the source
            // itself is malformed/unsupported, not a network condition.
            errorCode in 3000..3999 ||
                errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
                errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> "SOURCE"
            // 4000-5999: decoder + audio track errors — codec/hardware cannot
            // play this content.
            errorCode in 4000..5999 -> "DECODER"
            // 6000-6999: DRM/license errors.
            errorCode in 6000..6999 -> "DRM"
            else -> "UNKNOWN"
        }
    }

    /**
     * Walks the error's cause chain looking for ExoPlayer's
     * [androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException]
     * to surface the actual HTTP status code to Dart (mirrors
     * `httpStatusCode` in the iOS notifyError payload). Bounded depth guards
     * against a pathological/cyclical cause chain.
     */
    private fun extractHttpStatusCode(error: Throwable): Int? {
        var cause: Throwable? = error
        var depth = 0
        while (cause != null && depth < 10) {
            if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return cause.responseCode
            }
            cause = cause.cause
            depth++
        }
        return null
    }

    private fun notifyError(
        message: String,
        category: String = "UNKNOWN",
        nativeErrorCode: String? = null,
        httpStatusCode: Int? = null
    ) {
        try {
            val arguments = mutableMapOf<String, Any>(
                "playerId" to playerId,
                "error" to message,
                "category" to category
            )
            nativeErrorCode?.let { arguments["nativeErrorCode"] = it }
            httpStatusCode?.let { arguments["httpStatusCode"] = it }
            methodChannel.invokeMethod("onError", arguments)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
