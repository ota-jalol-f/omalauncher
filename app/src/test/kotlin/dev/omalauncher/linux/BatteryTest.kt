package dev.omalauncher.linux

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryTest {
    private fun battery(
        percent: Int = 80,
        charge: Int = 4_000_000,
    ) = Battery(percent, BatteryManager.BATTERY_STATUS_DISCHARGING, false, 4100, 312, "Li-poly", -850_000, charge).files()

    @Test fun readsLikeALaptops() {
        val files = battery()
        assertEquals("Discharging", files["BAT0/status"])
        assertEquals("80", files["BAT0/capacity"])
        assertEquals("4100000", files["BAT0/voltage_now"])
        assertEquals("850000", files["BAT0/current_now"])
        assertEquals("5000000", files["BAT0/charge_full"])
        assertEquals("0", files["ACAD/online"])
        assertTrue("POWER_SUPPLY_STATUS=Discharging" in files.getValue("BAT0/uevent").lines())
    }

    @Test fun aPhoneThatTellsNoChargeHasNoChargeFiles() = assertFalse("BAT0/charge_now" in battery(charge = 0))
}
