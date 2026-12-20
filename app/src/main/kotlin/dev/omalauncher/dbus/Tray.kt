package dev.omalauncher.dbus

import java.util.concurrent.Executors

class TrayItem(
    val key: String,
    val bus: String,
    val path: String,
    val title: String,
    val iconName: String?,
    val iconDir: String?,
    val pixmap: RawImage?,
    val menu: String?,
    val menuOnly: Boolean,
    val hidden: Boolean,
)

class TrayMenuItem(
    val id: Int,
    val label: String,
    val enabled: Boolean,
    val checked: Boolean,
    val separator: Boolean,
    val children: List<TrayMenuItem>,
)

class Tray(
    private val bus: Bus,
    private val changed: (List<TrayItem>) -> Unit,
) {
    private val items = LinkedHashMap<String, TrayItem>()
    private val work = Executors.newSingleThreadExecutor { Thread(it, "tray").apply { isDaemon = true } }

    private fun later(task: () -> Unit) {
        if (!work.isShutdown) work.execute { runCatching(task) }
    }

    fun stop() {
        work.shutdownNow()
    }

    private val xml =
        "<method name=\"RegisterStatusNotifierItem\"><arg type=\"s\" direction=\"in\"/></method><method name=\"RegisterStatusNotifierHost\"><arg type=\"s\" direction=\"in\"/></method>" +
            "<property name=\"RegisteredStatusNotifierItems\" type=\"as\" access=\"read\"/><property name=\"IsStatusNotifierHostRegistered\" type=\"b\" access=\"read\"/>" +
            "<property name=\"ProtocolVersion\" type=\"i\" access=\"read\"/><signal name=\"StatusNotifierItemRegistered\"><arg type=\"s\"/></signal>" +
            "<signal name=\"StatusNotifierItemUnregistered\"><arg type=\"s\"/></signal><signal name=\"StatusNotifierHostRegistered\"/>"

    fun start() {
        val watcher =
            BusInterface(
                xml,
                properties = {
                    mapOf(
                        "RegisteredStatusNotifierItems" to Variant("as", synchronized(items) { items.keys.toList() }),
                        "IsStatusNotifierHostRegistered" to Variant("b", true),
                        "ProtocolVersion" to Variant("i", 0),
                    )
                },
                call = { m ->
                    when (m.member) {
                        "RegisterStatusNotifierItem" -> Reply.NOTHING.also { register(m.sender.orEmpty(), m.body[0] as String) }
                        "RegisterStatusNotifierHost" -> Reply.NOTHING
                        else -> null
                    }
                },
            )
        bus.export(
            PATH,
            object : BusObject {
                override val interfaces = mapOf(WATCHER to watcher)
            },
        )
        bus.listen("type='signal',interface='$ITEM'") { m ->
            if (m.iface == ITEM) synchronized(items) { items.values.firstOrNull { it.bus == m.sender && it.path == m.path }?.key }?.let { read(it) }
        }
        bus.listen("type='signal',sender='${Bus.DBUS}',interface='${Bus.DBUS}',member='NameOwnerChanged'") { m ->
            if (m.member == "NameOwnerChanged" && (m.body.getOrNull(2) as? String).isNullOrEmpty()) left(m.body[0] as String)
        }
        bus.request(WATCHER)
        bus.emit(PATH, WATCHER, "StatusNotifierHostRegistered")
    }

    private fun register(
        sender: String,
        given: String,
    ) {
        val key = if (given.startsWith("/")) sender + given else "$given$ITEM_PATH"
        read(key, joins = true)
    }

    private val pending = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun read(
        key: String,
        joins: Boolean = false,
    ) {
        if (!pending.add(key) && !joins) return
        later { reread(key, joins) }
    }

    private fun reread(
        key: String,
        joins: Boolean,
    ) {
        pending.remove(key)
        run {
            val at = key.indexOf('/')
            val given = key.substring(0, at)
            val owner = if (given.startsWith(":")) given else bus.owner(given) ?: return
            val path = key.substring(at)
            val p = bus.properties(owner, path, ITEM)
            val attention = p["Status"] == "NeedsAttention"
            val name = ((if (attention) p["AttentionIconName"] else null) ?: p["IconName"]) as? String
            val item =
                TrayItem(
                    key,
                    owner,
                    path,
                    title = listOf(tip(p["ToolTip"]), p["Title"] as? String, p["Id"] as? String).firstOrNull { !it.isNullOrBlank() }.orEmpty(),
                    iconName = name?.takeIf { it.isNotEmpty() },
                    iconDir = (p["IconThemePath"] as? String)?.takeIf { it.isNotEmpty() },
                    pixmap = largest((if (attention) p["AttentionIconPixmap"] else null) ?: p["IconPixmap"]) ?: largest(p["IconPixmap"]),
                    menu = p["Menu"]?.toString()?.takeIf { it.length > 1 },
                    menuOnly = p["ItemIsMenu"] == true,
                    hidden = p["Status"] == "Passive",
                )
            synchronized(items) {
                if (!joins && key !in items) return
                items[key] = item
            }
            if (joins) bus.emit(PATH, WATCHER, "StatusNotifierItemRegistered", "s", key)
            publish()
        }
    }

    private fun tip(value: Any?) = (value as? List<*>)?.getOrNull(2) as? String

    private fun largest(value: Any?): RawImage? =
        (value as? List<*>)
            .orEmpty()
            .map { it as List<*> }
            .maxByOrNull { it[0] as Int }
            ?.let { (w, h, bytes) -> RawImage(w as Int, h as Int, w * 4, true, 4, argbToRgba(bytes as ByteArray)) }
            ?.takeIf { it.pixels.size >= it.stride * it.height }

    private fun argbToRgba(from: ByteArray): ByteArray {
        val to = ByteArray(from.size)
        for (i in 0 until from.size - 3 step 4) {
            to[i] = from[i + 1]
            to[i + 1] = from[i + 2]
            to[i + 2] = from[i + 3]
            to[i + 3] = from[i]
        }
        return to
    }

    private fun left(name: String) {
        val gone = synchronized(items) { items.values.filter { it.bus == name || it.key.startsWith("$name/") }.map { it.key }.onEach(items::remove) }
        if (gone.isEmpty()) return
        for (key in gone) bus.emit(PATH, WATCHER, "StatusNotifierItemUnregistered", "s", key)
        publish()
    }

    private fun publish() = changed(synchronized(items) { items.values.filter { !it.hidden } })

    fun activate(
        item: TrayItem,
        x: Int,
        y: Int,
        second: Boolean = false,
    ) = later { runCatching { bus.call(item.bus, item.path, ITEM, if (second) "SecondaryActivate" else "Activate", "ii", x, y) } }

    fun menu(
        item: TrayItem,
        ready: (List<TrayMenuItem>) -> Unit,
    ) = later {
        val path = item.menu ?: return@later ready(emptyList())
        runCatching {
            runCatching { bus.call(item.bus, path, MENU, "AboutToShow", "i", 0) }
            val root = bus.call(item.bus, path, MENU, "GetLayout", "iias", 0, -1, emptyList<String>())[1] as List<*>
            ready(entry(root).children)
        }.onFailure { ready(emptyList()) }
    }

    fun choose(
        item: TrayItem,
        entry: TrayMenuItem,
    ) = later { runCatching { item.menu?.let { bus.tell(item.bus, it, MENU, "Event", "isvu", entry.id, "clicked", Variant("s", ""), 0) } } }

    private fun entry(node: List<*>): TrayMenuItem {
        val p = (node[1] as Map<*, *>).entries.associate { (k, v) -> k as String to (v as Variant).value }
        val children = (node[2] as List<*>).map { entry((it as Variant).value as List<*>) }.filterNotNull()
        return TrayMenuItem(
            id = node[0] as Int,
            label = mnemonic((p["label"] as? String).orEmpty()),
            enabled = p["enabled"] != false,
            checked = p["toggle-state"] == 1,
            separator = p["type"] == "separator",
            children = children.filter { it.label.isNotEmpty() || it.separator },
        ).takeIf { p["visible"] != false } ?: TrayMenuItem(node[0] as Int, "", false, false, false, emptyList())
    }

    companion object {
        private const val WATCHER = "org.kde.StatusNotifierWatcher"
        private const val PATH = "/StatusNotifierWatcher"
        private const val ITEM = "org.kde.StatusNotifierItem"
        private const val ITEM_PATH = "/StatusNotifierItem"
        private const val MENU = "com.canonical.dbusmenu"

        fun mnemonic(label: String) = label.replace("__", "\u0000").replace("_", "").replace('\u0000', '_')
    }
}
