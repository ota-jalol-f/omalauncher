package dev.omalauncher.dbus

class RawImage(
    val width: Int,
    val height: Int,
    val stride: Int,
    val alpha: Boolean,
    val channels: Int,
    val pixels: ByteArray,
)

class LinuxNotification(
    val id: Int,
    val app: String,
    val desktopEntry: String?,
    val icon: String?,
    val title: String,
    val text: String,
    val actions: List<Pair<String, String>>,
    val urgent: Boolean,
    val silent: Boolean,
    val stays: Boolean,
    val image: RawImage?,
    val timeoutMs: Int,
    val replaces: Boolean = false,
)

interface NotificationHost {
    fun show(n: LinuxNotification)

    fun hide(id: Int)
}

private val ids = java.util.concurrent.atomic.AtomicInteger()

class Notifications(
    private val bus: Bus,
    private val host: NotificationHost,
) {
    private val shown = HashSet<Int>()

    private val xml =
        "<method name=\"Notify\"><arg type=\"s\" direction=\"in\"/><arg type=\"u\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/>" +
            "<arg type=\"s\" direction=\"in\"/><arg type=\"as\" direction=\"in\"/><arg type=\"a{sv}\" direction=\"in\"/><arg type=\"i\" direction=\"in\"/><arg type=\"u\" direction=\"out\"/></method>" +
            "<method name=\"CloseNotification\"><arg type=\"u\" direction=\"in\"/></method><method name=\"GetCapabilities\"><arg type=\"as\" direction=\"out\"/></method>" +
            "<method name=\"GetServerInformation\"><arg type=\"s\" direction=\"out\"/><arg type=\"s\" direction=\"out\"/><arg type=\"s\" direction=\"out\"/><arg type=\"s\" direction=\"out\"/></method>" +
            "<signal name=\"NotificationClosed\"><arg type=\"u\"/><arg type=\"u\"/></signal><signal name=\"ActionInvoked\"><arg type=\"u\"/><arg type=\"s\"/></signal>"

    fun start() {
        bus.export(
            PATH,
            object : BusObject {
                override val interfaces = mapOf(NAME to BusInterface(xml, call = ::call))
            },
        )
        bus.request(NAME)
    }

    private fun call(m: Message): Reply? =
        when (m.member) {
            "Notify" -> Reply.of("u", notify(m.body))
            "CloseNotification" -> Reply.NOTHING.also { close((m.body[0] as Long).toInt(), BY_CALL) }
            "GetCapabilities" -> Reply.of("as", listOf("actions", "body", "icon-static", "persistence"))
            "GetServerInformation" -> Reply.of("ssss", "omalauncher", "omalauncher", "1", "1.2")
            else -> null
        }

    private fun notify(body: List<Any>): Int {
        val hints = (body[6] as Map<*, *>).entries.associate { (k, v) -> k as String to (v as Variant).value }
        val replaced = (body[1] as Long).toInt()
        val replaces = synchronized(shown) { replaced in shown }
        val id = synchronized(shown) { (if (replaces) replaced else ids.incrementAndGet()).also { shown += it } }
        val actions = (body[5] as List<*>).map { it as String }.chunked(2).filter { it.size == 2 }.map { (key, label) -> key to label }
        val image = (hints["image-data"] ?: hints["image_data"] ?: hints["icon_data"]) as? List<*>
        host.show(
            LinuxNotification(
                id = id,
                app = body[0] as String,
                desktopEntry = hints["desktop-entry"] as? String,
                icon = (hints["image-path"] as? String ?: body[2] as String).takeIf { it.isNotEmpty() },
                title = body[3] as String,
                text = plain(body[4] as String),
                actions = actions,
                urgent = (hints["urgency"] as? Int) == CRITICAL,
                silent = hints["suppress-sound"] == true,
                stays = hints["resident"] == true || (hints["urgency"] as? Int) == CRITICAL,
                image = image?.let { RawImage(it[0] as Int, it[1] as Int, it[2] as Int, it[3] as Boolean, it[5] as Int, it[6] as ByteArray) },
                timeoutMs = body[7] as Int,
                replaces = replaces,
            ),
        )
        return id
    }

    fun invoke(
        id: Int,
        action: String,
        stays: Boolean,
    ) {
        if (!synchronized(shown) { id in shown }) return
        bus.emit(PATH, NAME, "ActionInvoked", "us", id, action)
        if (!stays) close(id, DISMISSED)
    }

    fun dismissed(id: Int) = close(id, DISMISSED)

    private fun close(
        id: Int,
        reason: Int,
    ) {
        if (!synchronized(shown) { shown.remove(id) }) return
        host.hide(id)
        bus.emit(PATH, NAME, "NotificationClosed", "uu", id, reason)
    }

    companion object {
        private const val NAME = "org.freedesktop.Notifications"
        private const val PATH = "/org/freedesktop/Notifications"
        private const val CRITICAL = 2
        private const val DISMISSED = 2
        private const val BY_CALL = 3
        private val TAGS = Regex("</?(b|i|u|a|img|span)(\\s[^>]*)?/?>", RegexOption.IGNORE_CASE)

        fun plain(markup: String) =
            markup
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(TAGS, "")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&amp;", "&")
    }
}
