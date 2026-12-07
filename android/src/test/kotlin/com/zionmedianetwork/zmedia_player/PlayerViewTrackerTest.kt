package com.zionmedianetwork.zmedia_player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Issue #162: when the newest (active) host view of a player is disposed, the
 * newest surviving host must become active again so the player can be
 * re-attached to it. Views are plain strings here; the tracker is generic.
 */
class PlayerViewTrackerTest {

    @Test
    fun newestViewIsActive() {
        val t = PlayerViewTracker<String>()
        assertNull(t.active)
        t.add("inline")
        assertEquals("inline", t.active)
        t.add("fullscreen")
        assertEquals("fullscreen", t.active)
        assertEquals(2, t.size)
    }

    @Test
    fun disposingTheActiveViewPromotesTheOlderSurvivor() {
        val t = PlayerViewTracker<String>()
        t.add("inline")
        t.add("fullscreen")

        // Two hosts, the newer one disposed first: the older one must render.
        val promoted = t.remove("fullscreen")

        assertEquals("inline", promoted)
        assertEquals("inline", t.active)
        assertEquals(1, t.size)
    }

    @Test
    fun disposingANonActiveViewJustDropsIt() {
        val t = PlayerViewTracker<String>()
        t.add("inline")
        t.add("fullscreen")

        assertNull(t.remove("inline"))

        assertEquals("fullscreen", t.active)
        assertEquals(1, t.size)
    }

    @Test
    fun disposingTheLastViewLeavesNoActiveView() {
        val t = PlayerViewTracker<String>()
        t.add("only")
        assertNull(t.remove("only"))
        assertNull(t.active)
        assertEquals(0, t.size)
    }

    @Test
    fun promotionWalksBackThroughSeveralSurvivors() {
        val t = PlayerViewTracker<String>()
        t.add("inline")
        t.add("mini")
        t.add("fullscreen")

        assertEquals("mini", t.remove("fullscreen"))
        assertEquals("inline", t.remove("mini"))
        assertNull(t.remove("inline"))
    }

    @Test
    fun removingAnUnknownOrAlreadyRemovedViewIsHarmless() {
        val t = PlayerViewTracker<String>()
        t.add("inline")
        t.add("fullscreen")
        t.remove("fullscreen")

        // A duplicate dispose of the same host must not demote the survivor.
        assertNull(t.remove("fullscreen"))
        assertNull(t.remove("never-registered"))
        assertEquals("inline", t.active)
    }

    @Test
    fun clearEmptiesTheTrackerSoLateDisposesAreNoOps() {
        val t = PlayerViewTracker<String>()
        t.add("inline")
        t.add("fullscreen")
        t.clear()

        assertNull(t.active)
        assertNull(t.remove("fullscreen"))
    }

    @Test
    fun reAddingAViewMakesItActiveWithoutDuplicating() {
        val t = PlayerViewTracker<Any>()
        val a = Any()
        val b = Any()
        t.add(a)
        t.add(b)
        t.add(a)
        assertSame(a, t.active)
        assertEquals(2, t.size)
    }
}
