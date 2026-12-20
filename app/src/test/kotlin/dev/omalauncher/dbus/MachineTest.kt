package dev.omalauncher.dbus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MachineTest {
    private val host =
        object : MachineHost {
            override val user = "xiaomi"
            override val uid = 1000
            override val hostname = "xiaomi-17-ultra"
            override val model = "Xiaomi 17 Ultra"
            override val timeZone = "Asia/Taipei"

            override fun battery() = BatteryNow(83.0, charging = true, full = false, plugged = true, watts = 20.0, volts = 4.1, energyWh = 20.0, fullWh = 24.0, celsius = 30.0, secondsToFull = 700)

            override fun network() = NetworkNow(online = true, NetworkNow.Kind.WIFI, metered = false, name = "Home")

            override fun inhibit(
                what: String,
                who: String,
                why: String,
            ) = null
        }

    @Test fun systemToolsSeeAnOrdinaryComputer() {
        TestBus().use { t ->
            Machine(t.connect(), host).start()

            fun get(
                service: String,
                path: String,
                iface: String,
                name: String,
            ) = t.run("busctl", "--address=${t.address}", "get-property", service, path, iface, name).trim()
            assertEquals("d 83", get("org.freedesktop.UPower", "/org/freedesktop/UPower/devices/DisplayDevice", "org.freedesktop.UPower.Device", "Percentage"))
            assertEquals("u 70", get("org.freedesktop.NetworkManager", "/org/freedesktop/NetworkManager", "org.freedesktop.NetworkManager", "State"))
            assertEquals("s \"laptop\"", get("org.freedesktop.hostname1", "/org/freedesktop/hostname1", "org.freedesktop.hostname1", "Chassis"))
            val sessions = t.run("busctl", "--address=${t.address}", "call", "org.freedesktop.login1", "/org/freedesktop/login1", "org.freedesktop.login1.Manager", "ListSessions")
            assertTrue(sessions, "a(susso) 1 \"1\" 1000 \"xiaomi\" \"seat0\" \"/org/freedesktop/login1/session/_31\"" in sessions)
            for ((service, path) in listOf("org.freedesktop.UPower" to "/org/freedesktop/UPower", "org.freedesktop.login1" to "/org/freedesktop/login1", "org.freedesktop.NetworkManager" to "/org/freedesktop/NetworkManager")) {
                assertTrue("introspect $service", t.run("busctl", "--address=${t.address}", "introspect", service, path).contains(service))
            }
        }
    }
}
