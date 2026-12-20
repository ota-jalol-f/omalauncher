package dev.omalauncher.wayland

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CroppedTest {
    @Test fun aWindowsShadowIsCutOffAllAround() =
        assertArrayEquals(intArrayOf(10, 10, 1162, 690, 0, 0, 1152, 680), cropped(-10, -10, 1172, 700, 1172, 700, 1152, 680))

    @Test fun aLayerInsideIsShownWhole() =
        assertArrayEquals(intArrayOf(0, 0, 100, 50, 20, 30, 120, 80), cropped(20, 30, 100, 50, 100, 50, 1152, 680))

    @Test fun aScaledLayerIsCutInItsOwnPixels() =
        assertArrayEquals(intArrayOf(20, 0, 200, 100, 0, 0, 90, 50), cropped(-10, 0, 100, 50, 200, 100, 1152, 680))

    @Test fun aLayerOutsideIsNotShown() = assertNull(cropped(-100, 0, 100, 50, 100, 50, 1152, 680))
}
