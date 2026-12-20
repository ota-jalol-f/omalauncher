package dev.omalauncher.dbus

import java.util.concurrent.Executors

data class Playing(
    val player: String,
    val name: String,
    val title: String,
    val artist: String,
    val album: String,
    val art: String?,
    val lengthMs: Long,
    val positionMs: Long,
    val on: Boolean,
    val next: Boolean,
    val previous: Boolean,
    val seeks: Boolean,
)

class Players(
    private val bus: Bus,
    private val changed: (Playing?) -> Unit,
) {
    private val work = Executors.newSingleThreadExecutor { Thread(it, "players").apply { isDaemon = true } }

    private fun later(task: () -> Unit) {
        if (!work.isShutdown) work.execute { runCatching(task) }
    }

    fun stop() {
        work.shutdownNow()
    }
    private val owners = LinkedHashMap<String, String>()
    private var front: String? = null

    fun start() {
        bus.listen("type='signal',sender='${Bus.DBUS}',interface='${Bus.DBUS}',member='NameOwnerChanged',arg0namespace='$PREFIX'") { m ->
            val name = m.body.firstOrNull() as? String ?: return@listen
            if (m.member == "NameOwnerChanged" && name.startsWith("$PREFIX.")) later { owned(name, m.body[2] as String) }
        }
        bus.listen("type='signal',path='$PATH',interface='${Bus.PROPERTIES}',member='PropertiesChanged'") { m ->
            if (m.path == PATH && m.member == "PropertiesChanged") later { heard(m.sender, (m.body[1] as Map<*, *>)["PlaybackStatus"] as Variant?) }
        }
        later { bus.names().filter { it.startsWith("$PREFIX.") }.forEach { owned(it, bus.owner(it).orEmpty()) } }
    }

    private fun owned(
        name: String,
        owner: String,
    ) {
        if (owner.isEmpty()) owners -= name else owners[name] = owner
        if (owner.isEmpty() && front == name) front = owners.keys.lastOrNull()
        if (front == null) front = name.takeIf { owner.isNotEmpty() }
        tell()
    }

    private fun heard(
        sender: String?,
        status: Variant?,
    ) {
        val name = owners.entries.firstOrNull { it.value == sender }?.key ?: return
        if (status?.value == "Playing") front = name
        if (name == front) tell()
    }

    private fun tell() = changed(front?.let(::read))

    private fun read(name: String): Playing? {
        val p = bus.properties(name, PATH, PLAYER)
        val status = p["PlaybackStatus"] as? String ?: return null
        val meta = (p["Metadata"] as? Map<*, *>).orEmpty().entries.associate { (k, v) -> k as String to (v as Variant).value }
        if (status == "Stopped" && meta["xesam:title"] == null) return null
        return Playing(
            player = name,
            name = bus.property(name, PATH, PREFIX, "Identity") as? String ?: name.removePrefix("$PREFIX.").substringBefore('.'),
            title = meta["xesam:title"]?.toString().orEmpty(),
            artist = (meta["xesam:artist"] as? List<*>)?.joinToString() ?: meta["xesam:artist"]?.toString().orEmpty(),
            album = meta["xesam:album"]?.toString().orEmpty(),
            art = meta["mpris:artUrl"]?.toString()?.takeIf { it.isNotEmpty() },
            lengthMs = (meta["mpris:length"] as? Number)?.toLong()?.div(1000) ?: 0,
            positionMs = (p["Position"] as? Number)?.toLong()?.div(1000) ?: 0,
            on = status == "Playing",
            next = p["CanGoNext"] == true,
            previous = p["CanGoPrevious"] == true,
            seeks = p["CanSeek"] == true,
        )
    }

    fun command(what: String) = later { front?.let { runCatching { bus.call(it, PATH, PLAYER, what) } } }

    fun seek(
        playing: Playing,
        toMs: Long,
    ) = later {
        val now = (bus.property(playing.player, PATH, PLAYER, "Position") as? Number)?.toLong() ?: return@later
        runCatching { bus.call(playing.player, PATH, PLAYER, "Seek", "x", toMs * 1000 - now) }
        tell()
    }

    private companion object {
        const val PREFIX = "org.mpris.MediaPlayer2"
        const val PLAYER = "org.mpris.MediaPlayer2.Player"
        const val PATH = "/org/mpris/MediaPlayer2"
    }
}
