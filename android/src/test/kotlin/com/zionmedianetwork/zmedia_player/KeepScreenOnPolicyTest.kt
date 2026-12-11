package com.zionmedianetwork.zmedia_player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepScreenOnPolicyTest {
    @Test
    fun onlyWhilePlayingAndAttached() {
        assertTrue(KeepScreenOnPolicy.shouldKeepScreenOn(isPlaying = true, attached = true))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(isPlaying = false, attached = true))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(isPlaying = true, attached = false))
        assertFalse(KeepScreenOnPolicy.shouldKeepScreenOn(isPlaying = false, attached = false))
    }
}
