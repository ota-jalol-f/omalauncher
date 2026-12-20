package dev.omalauncher.dbus

class Inhibitors(
    private val bus: Bus,
    private val changed: (Boolean) -> Unit,
) {
    private val held = HashMap<Int, String>()
    private var last = 0

    private val xml =
        "<method name=\"Inhibit\"><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"u\" direction=\"out\"/></method>" +
            "<method name=\"UnInhibit\"><arg type=\"u\" direction=\"in\"/></method>"

    fun start() {
        val saver = BusInterface("$xml<method name=\"SimulateUserActivity\"/><method name=\"GetActive\"><arg type=\"b\" direction=\"out\"/></method>", call = ::call)
        val power = BusInterface("$xml<method name=\"HasInhibit\"><arg type=\"b\" direction=\"out\"/></method>", call = ::call)
        for (path in listOf("/org/freedesktop/ScreenSaver", "/ScreenSaver")) bus.export(path, single(SAVER, saver))
        bus.export("/org/freedesktop/PowerManagement/Inhibit", single("$POWER.Inhibit", power))
        bus.listen("type='signal',sender='${Bus.DBUS}',interface='${Bus.DBUS}',member='NameOwnerChanged'") { m ->
            if (m.member == "NameOwnerChanged" && (m.body.getOrNull(2) as? String).isNullOrEmpty()) update { values.removeAll { it == m.body[0] } }
        }
        bus.request(SAVER)
        bus.request(POWER)
    }

    private fun single(
        name: String,
        iface: BusInterface,
    ) = object : BusObject {
        override val interfaces = mapOf(name to iface)
    }

    private fun call(m: Message): Reply? =
        when (m.member) {
            "Inhibit" -> {
                val cookie = synchronized(held) { ++last }
                update { put(cookie, m.sender.orEmpty()) }
                Reply.of("u", cookie)
            }
            "UnInhibit" -> Reply.NOTHING.also { update { remove((m.body[0] as Long).toInt()) } }
            "HasInhibit" -> Reply.of("b", synchronized(held) { held.isNotEmpty() })
            "GetActive" -> Reply.of("b", false)
            "SimulateUserActivity" -> Reply.NOTHING
            else -> null
        }

    private fun update(change: HashMap<Int, String>.() -> Unit) {
        val (before, after) =
            synchronized(held) {
                val was = held.isNotEmpty()
                held.change()
                was to held.isNotEmpty()
            }
        if (before != after) changed(after)
    }

    private companion object {
        const val SAVER = "org.freedesktop.ScreenSaver"
        const val POWER = "org.freedesktop.PowerManagement"
    }
}
