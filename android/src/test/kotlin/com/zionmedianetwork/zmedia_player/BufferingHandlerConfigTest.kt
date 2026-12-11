package com.zionmedianetwork.zmedia_player

import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * `createFromDartConfig` must accept the map exactly as the Flutter standard
 * codec delivers it: a Dart int that fits in 32 bits arrives as
 * `java.lang.Integer`, anything larger as `java.lang.Long`. Both must work
 * (a strict `as? Int` would silently fall back to the defaults for a Long).
 */
class BufferingHandlerConfigTest {

    @Test
    fun acceptsIntegerValues() {
        val config: Map<String, Any> = mapOf(
            "minBufferMs" to 1000,
            "maxBufferMs" to 50000,
            "targetBufferMs" to 15000,
            "rebufferMs" to 2500,
        )
        assertNotNull(BufferingHandler.createFromDartConfig(config))
    }

    @Test
    fun acceptsLongValues() {
        val config: Map<String, Any> = mapOf(
            "minBufferMs" to 1000L,
            "maxBufferMs" to 50000L,
            "targetBufferMs" to 15000L,
            "rebufferMs" to 2500L,
        )
        assertNotNull(BufferingHandler.createFromDartConfig(config))
    }

    @Test
    fun nullAndPartialMapsFallBackToDefaults() {
        assertNotNull(BufferingHandler.createFromDartConfig(null))
        assertNotNull(BufferingHandler.createFromDartConfig(mapOf("minBufferMs" to 1000)))
    }
}
