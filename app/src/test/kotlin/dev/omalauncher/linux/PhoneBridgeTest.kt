package dev.omalauncher.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneBridgeTest {
    @Test
    fun allowsTheFirstCallAndDeniesAnEarlyRepeat() {
        val calls = HashMap<String, Long>()
        assertTrue(allowedCall(calls, "location", 2_000L, 1_000L))
        assertFalse(allowedCall(calls, "location", 2_000L, 2_000L))
        assertFalse(allowedCall(calls, "location", 2_000L, 2_999L))
        assertTrue(allowedCall(calls, "location", 2_000L, 3_000L))
    }

    @Test
    fun eachKeyIsLimitedOnItsOwn() {
        val calls = HashMap<String, Long>()
        assertTrue(allowedCall(calls, "location", 2_000L, 1_000L))
        assertTrue(allowedCall(calls, "calendar", 2_000L, 1_000L))
        assertFalse(allowedCall(calls, "location", 2_000L, 1_200L))
    }

    @Test
    fun aDeniedCallDoesNotResetTheClock() {
        val calls = HashMap<String, Long>()
        assertTrue(allowedCall(calls, "calendar", 2_000L, 1_000L))
        assertFalse(allowedCall(calls, "calendar", 2_000L, 1_500L))
        assertFalse(allowedCall(calls, "calendar", 2_000L, 2_900L))
        assertTrue(allowedCall(calls, "calendar", 2_000L, 3_000L))
    }
}
