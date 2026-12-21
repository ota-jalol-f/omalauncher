package dev.omalauncher.dbus

import java.util.concurrent.ConcurrentHashMap

class ScreenStream(
    val node: Int,
    val width: Int,
    val height: Int,
)

interface ScreenHost {
    fun share(
        session: String,
        app: String,
        answer: (ScreenStream?) -> Unit,
    )

    fun stop(session: String)
}

class ScreenCast(
    private val bus: Bus,
    private val host: ScreenHost,
) {
    private val sessions = ConcurrentHashMap<String, String>()

    private val xml =
        "<method name=\"CreateSession\"><arg type=\"o\" direction=\"in\"/><arg type=\"o\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"a{sv}\" direction=\"in\"/>" +
            "<arg type=\"u\" direction=\"out\"/><arg type=\"a{sv}\" direction=\"out\"/></method>" +
            "<method name=\"SelectSources\"><arg type=\"o\" direction=\"in\"/><arg type=\"o\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"a{sv}\" direction=\"in\"/>" +
            "<arg type=\"u\" direction=\"out\"/><arg type=\"a{sv}\" direction=\"out\"/></method>" +
            "<method name=\"Start\"><arg type=\"o\" direction=\"in\"/><arg type=\"o\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"a{sv}\" direction=\"in\"/>" +
            "<arg type=\"u\" direction=\"out\"/><arg type=\"a{sv}\" direction=\"out\"/></method>" +
            "<property name=\"AvailableSourceTypes\" type=\"u\" access=\"read\"/><property name=\"AvailableCursorModes\" type=\"u\" access=\"read\"/><property name=\"version\" type=\"u\" access=\"read\"/>"

    fun start() {
        val cast =
            BusInterface(
                xml,
                properties = { mapOf("AvailableSourceTypes" to Variant("u", MONITOR), "AvailableCursorModes" to Variant("u", EMBEDDED), "version" to Variant("u", VERSION)) },
                call = ::call,
            )
        bus.export(
            PATH,
            object : BusObject {
                override val interfaces = mapOf(IFACE to cast)
            },
        )
        bus.request(NAME)
    }

    private fun call(m: Message): Reply? =
        when (m.member) {
            "CreateSession" -> created(m.body[1].toString(), m.body[2] as String)
            "SelectSources" -> Reply.of("ua{sv}", if (sessions.containsKey(m.body[1].toString())) SUCCESS else OTHER, emptyMap<String, Variant>())
            "Start" -> started(m, m.body[1].toString(), m.body[2] as String)
            else -> null
        }

    private fun created(
        session: String,
        app: String,
    ): Reply {
        sessions[session] = app
        val closing =
            BusInterface(
                "<method name=\"Close\"/><signal name=\"Closed\"/>",
                call = { m -> if (m.member == "Close") Reply.NOTHING.also { closed(session) } else null },
            )
        bus.export(
            session,
            object : BusObject {
                override val interfaces = mapOf(SESSION to closing)
            },
        )
        return Reply.of("ua{sv}", SUCCESS, mapOf("session_id" to Variant("s", session.substringAfterLast('/'))))
    }

    private fun started(
        m: Message,
        session: String,
        app: String,
    ): Reply {
        if (!sessions.containsKey(session)) return Reply.of("ua{sv}", OTHER, emptyMap<String, Variant>())
        host.share(session, app) { stream ->
            if (stream == null) return@share bus.reply(m, Reply.of("ua{sv}", CANCELLED, emptyMap<String, Variant>()))
            val properties =
                mapOf(
                    "source_type" to Variant("u", MONITOR),
                    "size" to Variant("(ii)", listOf(stream.width, stream.height)),
                    "position" to Variant("(ii)", listOf(0, 0)),
                )
            bus.reply(m, Reply.of("ua{sv}", SUCCESS, mapOf("streams" to Variant("a(ua{sv})", listOf(listOf(stream.node, properties))))))
        }
        return Reply.LATER
    }

    private fun closed(session: String) {
        if (sessions.remove(session) == null) return
        host.stop(session)
        bus.unexport(session)
    }

    fun ended(session: String) {
        if (!sessions.containsKey(session)) return
        bus.emit(session, SESSION, "Closed")
        closed(session)
    }

    companion object {
        const val NAME = "org.freedesktop.impl.portal.desktop.omalauncher"
        const val PATH = "/org/freedesktop/portal/desktop"
        const val IFACE = "org.freedesktop.impl.portal.ScreenCast"
        const val SESSION = "org.freedesktop.impl.portal.Session"
        private const val MONITOR = 1
        private const val EMBEDDED = 2
        private const val VERSION = 5
        private const val SUCCESS = 0
        private const val CANCELLED = 1
        private const val OTHER = 2
    }
}
