package com.zionmedianetwork.zmedia_player

/**
 * Ordered set of the live host views of one player (issue #162), with the
 * "active" one being the most recently created survivor.
 *
 * ExoPlayer can drive only one PlayerView at a time, so [MediaPlayerInstance]
 * attaches it to [active] only. Mirrors iOS (`playerViews` +
 * `activateTopmostView()` in MediaPlayerManager.swift): when the active host
 * goes away, the newest surviving host is promoted instead of leaving the
 * player unbound (black surface).
 *
 * Pure bookkeeping with no Android dependency so it is unit-testable on the
 * JVM. Not thread safe: call it from the main thread only, like every
 * PlatformView create/dispose.
 */
internal class PlayerViewTracker<V : Any> {
    private val live = ArrayList<V>()

    /** The most recently created live view, or null when there is none. */
    val active: V? get() = live.lastOrNull()

    val size: Int get() = live.size

    /** Registers a freshly created host; it becomes [active]. */
    fun add(view: V) {
        live.remove(view)
        live.add(view)
    }

    /**
     * Drops a disposed host. Returns the surviving view that has just been
     * promoted to [active] when [view] was the active one, so the caller can
     * re-attach the player to it; returns null when [view] was not active
     * (nothing to re-attach) or no view survives.
     */
    fun remove(view: V): V? {
        val wasActive = active === view
        live.remove(view)
        return if (wasActive) active else null
    }

    fun clear() = live.clear()
}
