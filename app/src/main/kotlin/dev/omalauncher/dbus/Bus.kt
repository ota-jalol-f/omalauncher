package dev.omalauncher.dbus

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

interface Wire : Closeable {
    val input: InputStream
    val output: OutputStream

    fun attach(fds: List<java.io.FileDescriptor>) {
        if (fds.isNotEmpty()) throw IOException("this connection carries no descriptors")
    }
}

class BusError(
    val name: String,
    message: String,
) : IOException(message)

class Reply(
    val signature: String,
    val values: List<Any>,
    val fds: List<java.io.FileDescriptor> = emptyList(),
) {
    companion object {
        val NOTHING = Reply("", emptyList())
        val LATER = Reply("", emptyList())

        fun of(
            signature: String,
            vararg values: Any,
        ) = Reply(signature, values.toList())
    }
}

interface BusObject {
    val interfaces: Map<String, BusInterface>
}

class BusInterface(
    val members: String,
    val properties: () -> Map<String, Variant> = { emptyMap() },
    val set: (String, Any) -> Boolean = { _, _ -> false },
    val call: (Message) -> Reply? = { null },
)

class Bus(
    private val wire: Wire,
    private val failed: (Throwable) -> Unit = {},
) : Closeable {
    private val serial = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<Message>>()
    private val objects = ConcurrentHashMap<String, BusObject>()
    private val managers = ConcurrentHashMap<String, String>()
    private val listeners = CopyOnWriteArrayList<(Message) -> Unit>()

    @Volatile var open = true
        private set

    private val input: InputStream

    init {
        wire.output.run {
            write(0)
            write("AUTH EXTERNAL\r\n".toByteArray())
            flush()
        }
        var answer = line(wire.input)
        if (answer.startsWith("DATA")) {
            wire.output.run {
                write("DATA\r\n".toByteArray())
                flush()
            }
            answer = line(wire.input)
        }
        if (!answer.startsWith("OK")) throw IOException("the bus refused: $answer")
        wire.output.run {
            write("NEGOTIATE_UNIX_FD\r\n".toByteArray())
            flush()
            line(wire.input)
            write("BEGIN\r\n".toByteArray())
            flush()
        }
        input = BufferedInputStream(wire.input)
        thread(name = "dbus", isDaemon = true) { read() }
    }

    val name: String = call(DBUS, DBUS_PATH, DBUS, "Hello")[0] as String

    private fun line(from: InputStream): String {
        val text = StringBuilder()
        while (true) {
            val c = from.read()
            if (c < 0) throw IOException("the bus closed")
            if (c == '\n'.code) return text.toString().trimEnd('\r')
            text.append(c.toChar())
        }
    }

    private fun read() {
        try {
            while (open) handle(decode(input))
        } catch (e: Throwable) {
            val ended = open
            close()
            waiting.values.forEach { it.completeExceptionally(e) }
            if (ended) failed(e)
        }
    }

    override fun close() {
        open = false
        runCatching { wire.close() }
    }

    private fun send(
        m: Message,
        fds: List<java.io.FileDescriptor> = emptyList(),
    ): Int =
        synchronized(wire) {
            val n = serial.getAndIncrement()
            val bytes = encode(m, n)
            if (fds.isNotEmpty()) wire.attach(fds)
            wire.output.write(bytes)
            wire.output.flush()
            n
        }

    private fun handle(m: Message) {
        when (m.type) {
            Message.RETURN, Message.ERROR -> waiting.remove(m.replyTo)?.complete(m)
            Message.CALL -> answer(m)
            Message.SIGNAL -> for (l in listeners) runCatching { l(m) }.onFailure(failed)
        }
    }

    private fun answer(m: Message) {
        val result = runCatching { serve(m) }
        if (!m.wantsReply) return
        result
            .onSuccess { r ->
                if (r == null) return refuse(m, UNKNOWN_METHOD, "no ${m.iface}.${m.member} at ${m.path}")
                if (r !== Reply.LATER) reply(m, r)
            }.onFailure { e -> refuse(m, (e as? BusError)?.name ?: FAILED, e.message ?: e.toString()) }
    }

    fun reply(
        m: Message,
        r: Reply,
    ) {
        val made = Message(Message.RETURN, replyTo = m.serial, destination = m.sender, signature = r.signature, body = r.values, fds = r.fds.size)
        val encoded = runCatching { encode(made, 0) }
        if (encoded.isFailure) return refuse(m, FAILED, "can't encode the answer to ${m.member}: ${encoded.exceptionOrNull()}")
        quietly { send(made, r.fds) }
    }

    fun refuse(
        m: Message,
        name: String,
        text: String,
    ) {
        quietly { send(Message(Message.ERROR, error = name, replyTo = m.serial, destination = m.sender, signature = "s", body = listOf(text))) }
    }

    private fun serve(m: Message): Reply? {
        val path = m.path ?: return null
        val target = objects[path]
        when (m.iface) {
            PEER -> return if (m.member == "Ping") Reply.NOTHING else null
            INTROSPECT -> return Reply.of("s", describe(path, target))
            PROPERTIES -> return target?.let { properties(it, m) }
            OBJECT_MANAGER -> return if (m.member == "GetManagedObjects" && managers.containsKey(path)) Reply.of(MANAGED, managed(path)) else null
        }
        target ?: return null
        val iface = m.iface?.let { target.interfaces[it] ?: return null }
        return iface?.call?.invoke(m) ?: if (m.iface == null) target.interfaces.values.firstNotNullOfOrNull { it.call(m) } else null
    }

    private fun properties(
        target: BusObject,
        m: Message,
    ): Reply? {
        val iface = target.interfaces[m.body.firstOrNull()] ?: if (m.member == "GetAll") return Reply.of("a{sv}", emptyMap<String, Variant>()) else throw BusError(UNKNOWN_INTERFACE, "no interface ${m.body.firstOrNull()}")
        return when (m.member) {
            "Get" -> Reply.of("v", iface.properties()[m.body[1]] ?: throw BusError(UNKNOWN_PROPERTY, "no property ${m.body[1]}"))
            "GetAll" -> Reply.of("a{sv}", iface.properties())
            "Set" -> if (iface.set(m.body[1] as String, (m.body[2] as Variant).value)) Reply.NOTHING else throw BusError(READ_ONLY, "${m.body[1]} can't be set")
            else -> null
        }
    }

    private fun describe(
        path: String,
        target: BusObject?,
    ): String {
        val below = if (path == "/") "/" else "$path/"
        val children = objects.keys.filter { it.startsWith(below) && it != path }.map { it.removePrefix(below).substringBefore('/') }.distinct()
        return buildString {
            append("<node>")
            target?.interfaces?.forEach { (name, i) -> append("<interface name=\"$name\">${i.members}</interface>") }
            if (target != null || managers.containsKey(path)) append(STANDARD_XML)
            if (managers.containsKey(path)) append(MANAGER_XML)
            for (c in children) append("<node name=\"$c\"/>")
            append("</node>")
        }
    }

    fun export(
        path: String,
        target: BusObject,
    ) {
        objects[path] = target
        managerOf(path)?.let { root -> emit(root, OBJECT_MANAGER, "InterfacesAdded", "oa{sa{sv}}", path, contents(target)) }
    }

    fun unexport(path: String) {
        val gone = objects.remove(path) ?: return
        managerOf(path)?.let { root -> emit(root, OBJECT_MANAGER, "InterfacesRemoved", "oas", path, gone.interfaces.keys.toList()) }
    }

    fun manage(
        root: String,
        under: String = root,
    ) {
        managers[root] = under
    }

    private fun managerOf(path: String) = managers.entries.firstOrNull { (root, under) -> path != root && (path == under || path.startsWith(if (under == "/") "/" else "$under/")) }?.key

    private fun contents(target: BusObject) = target.interfaces.mapValues { (_, i) -> i.properties() }

    private fun managed(root: String) = objects.filterKeys { managerOf(it) == root }.mapValues { (_, o) -> contents(o) }

    fun request(name: String): Boolean = (call(DBUS, DBUS_PATH, DBUS, "RequestName", "su", name, REPLACE or DONT_QUEUE)[0] as Long).toInt() in 1..4 && owner(name) == this.name

    fun owner(name: String): String? = runCatching { call(DBUS, DBUS_PATH, DBUS, "GetNameOwner", "s", name)[0] as String }.getOrNull()

    fun names(): List<String> = (call(DBUS, DBUS_PATH, DBUS, "ListNames")[0] as List<*>).map { it as String }

    fun listen(
        rule: String,
        heard: (Message) -> Unit,
    ) {
        listeners += heard
        call(DBUS, DBUS_PATH, DBUS, "AddMatch", "s", rule)
    }

    fun emit(
        path: String,
        iface: String,
        member: String,
        signature: String = "",
        vararg values: Any,
    ) {
        if (open) quietly { send(Message(Message.SIGNAL, path, iface, member, signature = signature, body = values.toList())) }
    }

    private fun quietly(write: () -> Unit) {
        try {
            write()
        } catch (e: IOException) {
            close()
        }
    }

    fun changed(
        path: String,
        iface: String,
        properties: Map<String, Variant>,
    ) = emit(path, PROPERTIES, "PropertiesChanged", "sa{sv}as", iface, properties, emptyList<String>())

    fun call(
        destination: String,
        path: String,
        iface: String,
        member: String,
        signature: String = "",
        vararg values: Any,
    ): List<Any> {
        val answer = CompletableFuture<Message>()
        val id =
            synchronized(wire) {
                val id = serial.get()
                waiting[id] = answer
                send(Message(Message.CALL, path, iface, member, destination = destination, signature = signature, body = values.toList()))
                id
            }
        val m =
            try {
                answer.get(ANSWER_SECONDS, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                throw IOException("$destination didn't answer $member", e)
            } catch (e: ExecutionException) {
                throw IOException(e.cause ?: e)
            } finally {
                waiting.remove(id)
            }
        if (m.type == Message.ERROR) throw BusError(m.error ?: FAILED, m.body.firstOrNull()?.toString() ?: m.error.orEmpty())
        return m.body
    }

    fun tell(
        destination: String,
        path: String,
        iface: String,
        member: String,
        signature: String = "",
        vararg values: Any,
    ) {
        if (open) quietly { send(Message(Message.CALL, path, iface, member, destination = destination, signature = signature, body = values.toList(), flags = Message.NO_REPLY)) }
    }

    fun property(
        destination: String,
        path: String,
        iface: String,
        name: String,
    ): Any? = runCatching { (call(destination, path, PROPERTIES, "Get", "ss", iface, name)[0] as Variant).value }.getOrNull()

    fun properties(
        destination: String,
        path: String,
        iface: String,
    ): Map<String, Any> =
        runCatching { call(destination, path, PROPERTIES, "GetAll", "s", iface)[0] as Map<*, *> }
            .getOrDefault(emptyMap<String, Any>())
            .entries
            .associate { (k, v) -> k as String to (v as Variant).value }

    companion object {
        const val DBUS = "org.freedesktop.DBus"
        const val DBUS_PATH = "/org/freedesktop/DBus"
        const val PROPERTIES = "org.freedesktop.DBus.Properties"
        private const val PEER = "org.freedesktop.DBus.Peer"
        private const val OBJECT_MANAGER = "org.freedesktop.DBus.ObjectManager"
        private const val MANAGED = "a{oa{sa{sv}}}"
        private const val MANAGER_XML =
            "<interface name=\"$OBJECT_MANAGER\"><method name=\"GetManagedObjects\"><arg type=\"$MANAGED\" direction=\"out\"/></method>" +
                "<signal name=\"InterfacesAdded\"><arg type=\"o\"/><arg type=\"a{sa{sv}}\"/></signal><signal name=\"InterfacesRemoved\"><arg type=\"o\"/><arg type=\"as\"/></signal></interface>"
        private const val INTROSPECT = "org.freedesktop.DBus.Introspectable"
        private const val FAILED = "org.freedesktop.DBus.Error.Failed"
        private const val UNKNOWN_METHOD = "org.freedesktop.DBus.Error.UnknownMethod"
        private const val UNKNOWN_INTERFACE = "org.freedesktop.DBus.Error.UnknownInterface"
        private const val UNKNOWN_PROPERTY = "org.freedesktop.DBus.Error.UnknownProperty"
        private const val READ_ONLY = "org.freedesktop.DBus.Error.PropertyReadOnly"
        private const val REPLACE = 2
        private const val DONT_QUEUE = 4
        private const val ANSWER_SECONDS = 10L
        private const val STANDARD_XML =
            "<interface name=\"$INTROSPECT\"><method name=\"Introspect\"><arg type=\"s\" direction=\"out\"/></method></interface>" +
                "<interface name=\"$PEER\"><method name=\"Ping\"/></interface>" +
                "<interface name=\"$PROPERTIES\"><method name=\"Get\"><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"v\" direction=\"out\"/></method>" +
                "<method name=\"GetAll\"><arg type=\"s\" direction=\"in\"/><arg type=\"a{sv}\" direction=\"out\"/></method>" +
                "<method name=\"Set\"><arg type=\"s\" direction=\"in\"/><arg type=\"s\" direction=\"in\"/><arg type=\"v\" direction=\"in\"/></method>" +
                "<signal name=\"PropertiesChanged\"><arg type=\"s\"/><arg type=\"a{sv}\"/><arg type=\"as\"/></signal></interface>"
    }
}
