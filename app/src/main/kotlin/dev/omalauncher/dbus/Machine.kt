package dev.omalauncher.dbus

import java.io.FileDescriptor

data class BatteryNow(
    val percent: Double,
    val charging: Boolean,
    val full: Boolean,
    val plugged: Boolean,
    val watts: Double,
    val volts: Double,
    val energyWh: Double,
    val fullWh: Double,
    val celsius: Double,
    val secondsToFull: Long,
)

data class NetworkNow(
    val online: Boolean,
    val kind: Kind,
    val metered: Boolean,
    val name: String,
) {
    enum class Kind(
        val nm: String,
        val device: Int,
    ) {
        NONE("", 0),
        WIFI("802-11-wireless", 2),
        WIRED("802-3-ethernet", 1),
        MOBILE("gsm", 8),
        OTHER("generic", 14),
    }
}

interface MachineHost {
    val user: String
    val uid: Int
    val hostname: String
    val model: String
    val timeZone: String

    fun battery(): BatteryNow

    fun network(): NetworkNow

    fun installedVersion(pkg: String): String? = null

    fun inhibit(
        what: String,
        who: String,
        why: String,
    ): FileDescriptor?
}

class Machine(
    private val bus: Bus,
    private val host: MachineHost,
) {
    private fun s(v: String) = Variant("s", v)

    private fun u(v: Int) = Variant("u", v)

    private fun b(v: Boolean) = Variant("b", v)

    private fun d(v: Double) = Variant("d", v)

    private fun o(v: String) = Variant("o", v)

    private fun x(v: Long) = Variant("x", v)

    private fun objectOf(vararg interfaces: Pair<String, BusInterface>) =
        object : BusObject {
            override val interfaces = mapOf(*interfaces)
        }

    fun start() {
        power()
        session()
        identity()
        network()
        permissions()
    }

    private fun power() {
        val manager =
            BusInterface(
                describe("OnBattery" to "b", "LidIsClosed" to "b", "LidIsPresent" to "b", "DaemonVersion" to "s") +
                    "<method name=\"EnumerateDevices\"><arg type=\"ao\" direction=\"out\"/></method><method name=\"GetDisplayDevice\"><arg type=\"o\" direction=\"out\"/></method>" +
                    "<method name=\"GetCriticalAction\"><arg type=\"s\" direction=\"out\"/></method>",
                { mapOf("OnBattery" to b(!host.battery().plugged), "LidIsClosed" to b(false), "LidIsPresent" to b(false), "DaemonVersion" to s(host.installedVersion("upower") ?: "1.90.0")) },
            ) { m ->
                when (m.member) {
                    "EnumerateDevices" -> Reply.of("ao", listOf(CHARGER, BATTERY))
                    "GetDisplayDevice" -> Reply.of("o", DISPLAY)
                    "GetCriticalAction" -> Reply.of("s", "PowerOff")
                    else -> null
                }
            }
        bus.export("/org/freedesktop/UPower", objectOf(UPOWER to manager))
        for (path in listOf(BATTERY, DISPLAY)) bus.export(path, objectOf(UPOWER_DEVICE to BusInterface(DEVICE_XML, ::batteryProperties) { if (it.member == "Refresh") Reply.NOTHING else null }))
        bus.export(
            CHARGER,
            objectOf(
                UPOWER_DEVICE to
                    BusInterface(DEVICE_XML, { mapOf("Type" to u(1), "Online" to b(host.battery().plugged), "PowerSupply" to b(true), "NativePath" to s("ACAD"), "IconName" to s("ac-adapter-symbolic")) }) {
                        if (it.member == "Refresh") Reply.NOTHING else null
                    },
            ),
        )
        bus.request(UPOWER)
    }

    private fun batteryProperties(): Map<String, Variant> {
        val now = host.battery()
        val state = if (now.full) FULL else if (now.charging) CHARGING else DISCHARGING
        val left = if (now.charging || now.watts <= 0) 0L else (now.energyWh / now.watts * 3600).toLong()
        val icon = "battery-level-${(now.percent / 10).toInt() * 10}${if (now.charging) "-charging" else ""}-symbolic"
        return mapOf(
            "Type" to u(2),
            "State" to u(state),
            "Percentage" to d(now.percent),
            "IsPresent" to b(true),
            "IsRechargeable" to b(true),
            "PowerSupply" to b(true),
            "Energy" to d(now.energyWh),
            "EnergyEmpty" to d(0.0),
            "EnergyFull" to d(now.fullWh),
            "EnergyFullDesign" to d(now.fullWh),
            "EnergyRate" to d(now.watts),
            "Voltage" to d(now.volts),
            "Temperature" to d(now.celsius),
            "TimeToEmpty" to x(left),
            "TimeToFull" to x(now.secondsToFull),
            "Technology" to u(1),
            "Capacity" to d(100.0),
            "WarningLevel" to u(if (!now.charging && now.percent <= 5) 4 else if (!now.charging && now.percent <= 15) 3 else 1),
            "BatteryLevel" to u(1),
            "IconName" to s(icon),
            "Model" to s(host.model),
            "Vendor" to s(""),
            "Serial" to s(""),
            "NativePath" to s("BAT0"),
            "HasHistory" to b(false),
            "HasStatistics" to b(false),
            "Online" to b(false),
            "UpdateTime" to Variant("t", System.currentTimeMillis() / 1000),
        )
    }

    fun batteryChanged() {
        val now = batteryProperties()
        for (path in listOf(BATTERY, DISPLAY)) bus.changed(path, UPOWER_DEVICE, now)
        bus.changed("/org/freedesktop/UPower", UPOWER, mapOf("OnBattery" to b(!host.battery().plugged)))
    }

    private fun session() {
        val sessionPath = "$LOGIN_PATH/session/_31"
        val userPath = "$LOGIN_PATH/user/_${host.uid}"
        val seatPath = "$LOGIN_PATH/seat/seat0"
        val no = setOf("CanSuspend", "CanHibernate", "CanHybridSleep", "CanSuspendThenHibernate", "CanPowerOff", "CanReboot", "CanHalt")
        val manager =
            BusInterface(
                describe("IdleHint" to "b", "BlockInhibited" to "s", "PreparingForSleep" to "b", "PreparingForShutdown" to "b", "Docked" to "b", "LidClosed" to "b") + LOGIN_XML,
                {
                    mapOf(
                        "IdleHint" to b(false), "BlockInhibited" to s(""), "DelayInhibited" to s(""), "PreparingForSleep" to b(false), "PreparingForShutdown" to b(false),
                        "Docked" to b(true), "LidClosed" to b(false), "OnExternalPower" to b(host.battery().plugged), "NCurrentSessions" to Variant("t", 1L),
                    )
                },
            ) { m ->
                when (m.member) {
                    "GetSession", "GetSessionByPID" -> Reply.of("o", sessionPath)
                    "GetUser", "GetUserByPID" -> Reply.of("o", userPath)
                    "GetSeat" -> Reply.of("o", seatPath)
                    "ListSessions" -> Reply.of("a(susso)", listOf(listOf("1", host.uid, host.user, "seat0", sessionPath)))
                    "ListUsers" -> Reply.of("a(uso)", listOf(listOf(host.uid, host.user, userPath)))
                    "ListSeats" -> Reply.of("a(so)", listOf(listOf("seat0", seatPath)))
                    "ListInhibitors" -> Reply.of("a(ssssuu)", emptyList<Any>())
                    "Inhibit" -> {
                        val fd = host.inhibit(m.body[0] as String, m.body[1] as String, m.body[2] as String) ?: throw BusError("org.freedesktop.DBus.Error.NotSupported", "can't hold ${m.body[0]}")
                        Reply("h", listOf(0), listOf(fd))
                    }
                    in no -> Reply.of("s", "na")
                    "LockSession", "LockSessions", "ActivateSession" -> Reply.NOTHING
                    else -> null
                }
            }
        bus.export(LOGIN_PATH, objectOf("$LOGIN.Manager" to manager))
        val session =
            BusInterface(
                describe("Id" to "s", "Type" to "s", "Class" to "s", "Active" to "b", "State" to "s", "Remote" to "b", "LockedHint" to "b", "Name" to "s", "Desktop" to "s") +
                    "<signal name=\"Lock\"/><signal name=\"Unlock\"/>",
                {
                    mapOf(
                        "Id" to s("1"), "Type" to s("wayland"), "Class" to s("user"), "Active" to b(true), "State" to s("active"), "Remote" to b(false), "LockedHint" to b(false), "IdleHint" to b(false),
                        "Name" to s(host.user), "Desktop" to s("omalauncher"), "Scope" to s("session-1.scope"), "Service" to s("omalauncher"), "TTY" to s(""), "Display" to s(":0"), "VTNr" to u(1), "Leader" to u(1),
                        "User" to Variant("(uo)", listOf(host.uid, userPath)), "Seat" to Variant("(so)", listOf("seat0", seatPath)),
                    )
                },
            ) { m -> if (m.member in setOf("SetIdleHint", "SetLockedHint", "Lock", "Unlock", "Activate", "SetType")) Reply.NOTHING else null }
        for (path in listOf(sessionPath, "$LOGIN_PATH/session/auto", "$LOGIN_PATH/session/self")) bus.export(path, objectOf("$LOGIN.Session" to session))
        val user =
            BusInterface(
                describe("UID" to "u", "Name" to "s", "RuntimePath" to "s", "State" to "s"),
                { mapOf("UID" to u(host.uid), "GID" to u(host.uid), "Name" to s(host.user), "RuntimePath" to s("/run/user/${host.uid}"), "State" to s("active"), "Display" to Variant("(so)", listOf("1", sessionPath)), "Sessions" to Variant("a(so)", listOf(listOf("1", sessionPath)))) },
            )
        for (path in listOf(userPath, "$LOGIN_PATH/user/self")) bus.export(path, objectOf("$LOGIN.User" to user))
        val seat = BusInterface(describe("Id" to "s", "CanGraphical" to "b"), { mapOf("Id" to s("seat0"), "CanGraphical" to b(true), "CanTTY" to b(false), "ActiveSession" to Variant("(so)", listOf("1", sessionPath)), "Sessions" to Variant("a(so)", listOf(listOf("1", sessionPath)))) })
        bus.export(seatPath, objectOf("$LOGIN.Seat" to seat))
        bus.request(LOGIN)
    }

    private fun identity() {
        val hostname =
            BusInterface(
                describe("Hostname" to "s", "StaticHostname" to "s", "PrettyHostname" to "s", "Chassis" to "s", "IconName" to "s", "HardwareModel" to "s", "OperatingSystemPrettyName" to "s", "KernelName" to "s"),
                {
                    mapOf(
                        "Hostname" to s(host.hostname), "StaticHostname" to s(host.hostname), "PrettyHostname" to s(host.model), "Chassis" to s("laptop"), "IconName" to s("computer-laptop"), "HardwareModel" to s(host.model),
                        "HardwareVendor" to s(""), "OperatingSystemPrettyName" to s("Arch Linux ARM"), "KernelName" to s("Linux"), "Deployment" to s(""), "Location" to s(""),
                    )
                },
            )
        bus.export("/org/freedesktop/hostname1", objectOf(HOSTNAME to hostname))
        bus.request(HOSTNAME)
        val time =
            BusInterface(
                describe("Timezone" to "s", "LocalRTC" to "b", "CanNTP" to "b", "NTP" to "b", "NTPSynchronized" to "b"),
                { mapOf("Timezone" to s(host.timeZone), "LocalRTC" to b(false), "CanNTP" to b(false), "NTP" to b(true), "NTPSynchronized" to b(true), "TimeUSec" to Variant("t", System.currentTimeMillis() * 1000)) },
            )
        bus.export("/org/freedesktop/timedate1", objectOf(TIME to time))
        bus.request(TIME)
    }

    private fun networkProperties(now: NetworkNow) =
        mapOf(
            "State" to u(if (now.online) 70 else 20),
            "Connectivity" to u(if (now.online) 4 else 1),
            "Metered" to u(if (now.metered) 1 else 2),
            "NetworkingEnabled" to b(true),
            "WirelessEnabled" to b(true),
            "WirelessHardwareEnabled" to b(true),
            "WwanEnabled" to b(true),
            "Version" to s(host.installedVersion("libnm") ?: "1.50.0"),
            "Startup" to b(false),
            "PrimaryConnectionType" to s(now.kind.nm),
            "PrimaryConnection" to o(if (now.online) CONNECTION else "/"),
            "ActivatingConnection" to o("/"),
            "ActiveConnections" to Variant("ao", if (now.online) listOf(CONNECTION) else emptyList<String>()),
            "Devices" to Variant("ao", if (now.online) listOf(LINK) else emptyList<String>()),
            "AllDevices" to Variant("ao", if (now.online) listOf(LINK) else emptyList<String>()),
        )

    private fun network() {
        bus.manage("/org/freedesktop", "/org/freedesktop/NetworkManager")
        val manager =
            BusInterface(
                describe("State" to "u", "Connectivity" to "u", "Metered" to "u", "PrimaryConnection" to "o", "PrimaryConnectionType" to "s", "ActiveConnections" to "ao", "Devices" to "ao", "NetworkingEnabled" to "b", "WirelessEnabled" to "b", "Version" to "s") +
                    "<method name=\"GetDevices\"><arg type=\"ao\" direction=\"out\"/></method><method name=\"GetAllDevices\"><arg type=\"ao\" direction=\"out\"/></method>" +
                    "<method name=\"CheckConnectivity\"><arg type=\"u\" direction=\"out\"/></method><method name=\"state\"><arg type=\"u\" direction=\"out\"/></method>" +
                    "<method name=\"GetPermissions\"><arg type=\"a{ss}\" direction=\"out\"/></method><signal name=\"StateChanged\"><arg type=\"u\"/></signal>",
                { networkProperties(host.network()) },
            ) { m ->
                val now = host.network()
                when (m.member) {
                    "GetDevices", "GetAllDevices" -> Reply.of("ao", if (now.online) listOf(LINK) else emptyList<String>())
                    "CheckConnectivity" -> Reply.of("u", if (now.online) 4 else 1)
                    "state" -> Reply.of("u", if (now.online) 70 else 20)
                    "GetPermissions" -> Reply.of("a{ss}", emptyMap<String, String>())
                    else -> null
                }
            }
        bus.export("/org/freedesktop/NetworkManager", objectOf(NETWORK to manager))
        val connection =
            BusInterface(
                describe("Id" to "s", "Type" to "s", "State" to "u", "Default" to "b", "Devices" to "ao"),
                {
                    val now = host.network()
                    mapOf(
                        "Id" to s(now.name), "Uuid" to s(""), "Type" to s(now.kind.nm), "State" to u(2), "Default" to b(true), "Default6" to b(true), "Vpn" to b(false), "Devices" to Variant("ao", listOf(LINK)),
                        "Connection" to o("/"), "SpecificObject" to o("/"), "Ip4Config" to o("/"), "Ip6Config" to o("/"), "Dhcp4Config" to o("/"), "Dhcp6Config" to o("/"), "Master" to o("/"),
                    )
                },
            )
        bus.export(CONNECTION, objectOf("$NETWORK.Connection.Active" to connection))
        val link =
            BusInterface(
                describe("DeviceType" to "u", "State" to "u", "Interface" to "s", "ActiveConnection" to "o"),
                {
                    val now = host.network()
                    mapOf(
                        "DeviceType" to u(now.kind.device), "State" to u(100), "StateReason" to Variant("(uu)", listOf(100, 0)), "Interface" to s("wlan0"), "IpInterface" to s("wlan0"), "Driver" to s("android"), "Managed" to b(true),
                        "Real" to b(true), "Capabilities" to u(3), "ActiveConnection" to o(CONNECTION), "Ip4Config" to o("/"), "Ip6Config" to o("/"), "Metered" to u(if (now.metered) 1 else 2), "Udi" to s(""), "AvailableConnections" to Variant("ao", emptyList<String>()),
                    )
                },
            )
        bus.export(LINK, objectOf("$NETWORK.Device" to link))
        bus.request(NETWORK)
    }

    fun networkChanged() {
        val now = host.network()
        bus.changed("/org/freedesktop/NetworkManager", NETWORK, networkProperties(now))
        bus.emit("/org/freedesktop/NetworkManager", NETWORK, "StateChanged", "u", if (now.online) 70 else 20)
    }

    private fun permissions() {
        val authority =
            BusInterface(
                describe("BackendName" to "s", "BackendVersion" to "s", "BackendFeatures" to "u") +
                    "<method name=\"CheckAuthorization\"><arg type=\"(sa{sv})\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"a{ss}\" direction=\"in\"/><arg type=\"u\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/>" +
                    "<arg type=\"(bba{ss})\" direction=\"out\"/></method>",
                { mapOf("BackendName" to s("sudo"), "BackendVersion" to s("1"), "BackendFeatures" to u(0)) },
            ) { m ->
                when (m.member) {
                    "CheckAuthorization" -> Reply.of("(bba{ss})", listOf(true, false, emptyMap<String, String>()))
                    "RegisterAuthenticationAgent", "UnregisterAuthenticationAgent", "CancelCheckAuthorization", "RegisterAuthenticationAgentWithOptions" -> Reply.NOTHING
                    "EnumerateActions" -> Reply.of("a(ssssssuuua{ss})", emptyList<Any>())
                    else -> null
                }
            }
        bus.export("/org/freedesktop/PolicyKit1/Authority", objectOf("$POLKIT.Authority" to authority))
        bus.request(POLKIT)
    }

    private fun describe(vararg properties: Pair<String, String>) = properties.joinToString("") { (name, type) -> "<property name=\"$name\" type=\"$type\" access=\"read\"/>" }

    private companion object {
        const val UPOWER = "org.freedesktop.UPower"
        const val UPOWER_DEVICE = "org.freedesktop.UPower.Device"
        const val BATTERY = "/org/freedesktop/UPower/devices/battery_BAT0"
        const val CHARGER = "/org/freedesktop/UPower/devices/line_power_ACAD"
        const val DISPLAY = "/org/freedesktop/UPower/devices/DisplayDevice"
        const val CHARGING = 1
        const val DISCHARGING = 2
        const val FULL = 4
        const val LOGIN = "org.freedesktop.login1"
        const val LOGIN_PATH = "/org/freedesktop/login1"
        const val HOSTNAME = "org.freedesktop.hostname1"
        const val TIME = "org.freedesktop.timedate1"
        const val NETWORK = "org.freedesktop.NetworkManager"
        const val CONNECTION = "/org/freedesktop/NetworkManager/ActiveConnection/1"
        const val LINK = "/org/freedesktop/NetworkManager/Devices/1"
        const val POLKIT = "org.freedesktop.PolicyKit1"

        val DEVICE_XML =
            listOf("Type" to "u", "State" to "u", "Percentage" to "d", "IsPresent" to "b", "PowerSupply" to "b", "Energy" to "d", "EnergyFull" to "d", "EnergyRate" to "d", "Voltage" to "d", "TimeToEmpty" to "x", "TimeToFull" to "x", "Online" to "b", "IconName" to "s", "Model" to "s", "NativePath" to "s", "WarningLevel" to "u")
                .joinToString("") { (name, type) -> "<property name=\"$name\" type=\"$type\" access=\"read\"/>" } + "<method name=\"Refresh\"/>"

        const val LOGIN_XML =
            "<method name=\"GetSession\"><arg type=\"s\" direction=\"in\"/><arg type=\"o\" direction=\"out\"/></method><method name=\"GetSessionByPID\"><arg type=\"u\" direction=\"in\"/><arg type=\"o\" direction=\"out\"/></method>" +
                "<method name=\"ListSessions\"><arg type=\"a(susso)\" direction=\"out\"/></method><method name=\"ListUsers\"><arg type=\"a(uso)\" direction=\"out\"/></method><method name=\"ListSeats\"><arg type=\"a(so)\" direction=\"out\"/></method>" +
                "<method name=\"Inhibit\"><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"h\" direction=\"out\"/></method>" +
                "<method name=\"CanSuspend\"><arg type=\"s\" direction=\"out\"/></method><method name=\"CanPowerOff\"><arg type=\"s\" direction=\"out\"/></method><method name=\"CanReboot\"><arg type=\"s\" direction=\"out\"/></method>" +
                "<signal name=\"PrepareForSleep\"><arg type=\"b\"/></signal><signal name=\"PrepareForShutdown\"><arg type=\"b\"/></signal>"
    }
}
