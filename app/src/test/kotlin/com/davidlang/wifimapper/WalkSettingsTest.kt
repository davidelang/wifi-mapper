package com.davidlang.wifimapper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkSettingsTest {
    @Test
    fun unsetSourceFollowsThePhoneAndAStoredValueWins() {
        assertTrue(locationSourceOn(saved = null, available = true))
        assertFalse(locationSourceOn(saved = null, available = false))
        assertFalse(locationSourceOn(saved = false, available = true))
        assertTrue(locationSourceOn(saved = true, available = false))
        assertTrue(locationSourceOn(saved = true, available = true))
    }
}
