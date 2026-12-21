package dev.omalauncher.ui.home

import dev.omalauncher.theme.SwipeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeZoneTest {
    @Test fun thirdsOfTheWidth() {
        assertEquals(SwipeZone.LEFT, swipeZone(0f, 900))
        assertEquals(SwipeZone.LEFT, swipeZone(299f, 900))
        assertEquals(SwipeZone.CENTER, swipeZone(300f, 900))
        assertEquals(SwipeZone.CENTER, swipeZone(599f, 900))
        assertEquals(SwipeZone.RIGHT, swipeZone(600f, 900))
        assertEquals(SwipeZone.RIGHT, swipeZone(900f, 900))
        assertEquals(SwipeZone.LEFT, swipeZone(-20f, 900))
        assertEquals(SwipeZone.CENTER, swipeZone(10f, 0))
    }
}
