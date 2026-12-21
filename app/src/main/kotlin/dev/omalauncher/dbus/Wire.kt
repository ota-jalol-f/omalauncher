package dev.omalauncher.dbus

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Variant(
    val signature: String,
    val value: Any,
)

data class ObjectPath(
    val value: String,
) {
    override fun toString() = value
}

class Message(
    val type: Int,
    val path: String? = null,
    val iface: String? = null,
    val member: String? = null,
    val error: String? = null,
    val replyTo: Int = 0,
    val destination: String? = null,
    val sender: String? = null,
    val signature: String = "",
    val body: List<Any> = emptyList(),
    val serial: Int = 0,
    val flags: Int = 0,
    val fds: Int = 0,
) {
    val wantsReply get() = type == CALL && flags and NO_REPLY == 0

    companion object {
        const val CALL = 1
        const val RETURN = 2
        const val ERROR = 3
        const val SIGNAL = 4
        const val NO_REPLY = 1
    }
}

internal fun firstTypeLength(
    signature: String,
    at: Int = 0,
): Int =
    when (signature[at]) {
        'a' -> 1 + firstTypeLength(signature, at + 1)
        '(', '{' -> {
            var end = at + 1
            while (signature[end] != ')' && signature[end] != '}') end += firstTypeLength(signature, end)
            end + 1 - at
        }
        else -> 1
    }

internal fun types(signature: String): List<String> {
    val out = ArrayList<String>()
    var at = 0
    while (at < signature.length) {
        val n = firstTypeLength(signature, at)
        out += signature.substring(at, at + n)
        at += n
    }
    return out
}

private fun alignment(type: Char) =
    when (type) {
        'y', 'g', 'v' -> 1
        'n', 'q' -> 2
        'x', 't', 'd', '(', '{' -> 8
        else -> 4
    }

internal class Writer {
    private val out = ByteArrayOutputStream()

    val size get() = out.size()

    fun bytes(): ByteArray = out.toByteArray()

    fun align(to: Int) {
        while (out.size() % to != 0) out.write(0)
    }

    private fun number(
        size: Int,
        value: Long,
    ) {
        align(size)
        for (i in 0 until size) out.write((value ushr 8 * i).toInt())
    }

    private fun text(value: String) {
        val bytes = value.toByteArray()
        number(4, bytes.size.toLong())
        out.write(bytes)
        out.write(0)
    }

    fun all(
        signature: String,
        values: List<Any>,
    ) {
        val types = types(signature)
        require(types.size == values.size) { "$signature needs ${types.size} values, not ${values.size}" }
        types.forEachIndexed { i, type -> value(type, values[i]) }
    }

    private fun value(
        type: String,
        value: Any,
    ) {
        when (type[0]) {
            'y' -> out.write((value as Number).toInt())
            'b' -> number(4, if (value as Boolean) 1 else 0)
            'n', 'q' -> number(2, (value as Number).toLong())
            'i', 'u', 'h' -> number(4, (value as Number).toLong())
            'x', 't' -> number(8, (value as Number).toLong())
            'd' -> number(8, (value as Number).toDouble().toRawBits())
            's', 'o' -> text(value.toString())
            'g' -> signature(value.toString())
            'v' -> {
                value as Variant
                signature(value.signature)
                value(value.signature, value.value)
            }
            'a' -> array(type.substring(1), value)
            '(' -> {
                align(8)
                all(type.substring(1, type.length - 1), value as List<Any>)
            }
            else -> throw IOException("no D-Bus type $type")
        }
    }

    private fun signature(value: String) {
        out.write(value.length)
        out.write(value.toByteArray())
        out.write(0)
    }

    private fun array(
        element: String,
        value: Any,
    ) {
        val inner = Writer()
        align(4)
        val pad = (alignment(element[0]) - (size + 4) % alignment(element[0])) % alignment(element[0])
        repeat((size + 4 + pad) % 8) { inner.out.write(0) }
        val skip = inner.size
        when {
            value is ByteArray -> inner.out.write(value)
            element[0] == '{' -> {
                val (key, entry) = types(element.substring(1, element.length - 1))
                for ((k, v) in value as Map<*, *>) {
                    inner.align(8)
                    inner.value(key, k!!)
                    inner.value(entry, v!!)
                }
            }
            else -> for (v in value as Iterable<*>) inner.value(element, v!!)
        }
        number(4, (inner.size - skip).toLong())
        repeat(pad) { out.write(0) }
        out.write(inner.bytes(), skip, inner.size - skip)
    }
}

internal class Reader(
    private val data: ByteBuffer,
) {
    private fun align(to: Int) = data.position((data.position() + to - 1) / to * to)

    fun all(signature: String): List<Any> = types(signature).map(::value)

    private fun text(length: Int): String {
        val bytes = ByteArray(length)
        data.get(bytes)
        data.get()
        return String(bytes)
    }

    fun uint(): Int {
        align(4)
        return data.int
    }

    private fun value(type: String): Any {
        align(alignment(type[0]))
        return when (type[0]) {
            'y' -> data.get().toInt() and 0xff
            'b' -> data.int != 0
            'n' -> data.short.toInt()
            'q' -> data.short.toInt() and 0xffff
            'i', 'h' -> data.int
            'u' -> data.int.toLong() and 0xffffffffL
            'x', 't' -> data.long
            'd' -> data.double
            's' -> text(data.int)
            'o' -> ObjectPath(text(data.int))
            'g' -> text(data.get().toInt() and 0xff)
            'v' -> text(data.get().toInt() and 0xff).let { Variant(it, value(it)) }
            '(' -> all(type.substring(1, type.length - 1))
            'a' -> array(type.substring(1))
            else -> throw IOException("no D-Bus type $type")
        }
    }

    private fun array(element: String): Any {
        val size = data.int
        align(alignment(element[0]))
        val end = data.position() + size
        if (size < 0 || end > data.limit()) throw IOException("array of $size bytes")
        if (element == "y") return ByteArray(size).also { data.get(it) }
        if (element[0] != '{') return ArrayList<Any>().also { while (data.position() < end) it += value(element) }
        val (key, entry) = types(element.substring(1, element.length - 1))
        val map = LinkedHashMap<Any, Any>()
        while (data.position() < end) {
            align(8)
            map[value(key)] = value(entry)
        }
        return map
    }
}

private const val LARGEST = 128 shl 20

internal fun encode(
    m: Message,
    serial: Int,
): ByteArray {
    val body = Writer().apply { all(m.signature, m.body) }.bytes()
    val fields =
        listOfNotNull(
            m.path?.let { listOf(1, Variant("o", it)) },
            m.iface?.let { listOf(2, Variant("s", it)) },
            m.member?.let { listOf(3, Variant("s", it)) },
            m.error?.let { listOf(4, Variant("s", it)) },
            m.replyTo.takeIf { it != 0 }?.let { listOf(5, Variant("u", it)) },
            m.destination?.let { listOf(6, Variant("s", it)) },
            m.signature.takeIf { it.isNotEmpty() }?.let { listOf(8, Variant("g", it)) },
            m.fds.takeIf { it > 0 }?.let { listOf(9, Variant("u", it)) },
        )
    val head = Writer()
    head.all("yyyyuua(yv)", listOf('l'.code, m.type, m.flags, 1, body.size, serial, fields))
    head.align(8)
    return head.bytes() + body
}

internal fun decode(input: InputStream): Message {
    fun exactly(n: Int): ByteArray {
        val bytes = ByteArray(n)
        var at = 0
        while (at < n) {
            val read = input.read(bytes, at, n - at)
            if (read < 0) throw EOFException()
            at += read
        }
        return bytes
    }
    val start = exactly(16)
    val order = if (start[0].toInt() == 'l'.code) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
    val fixed = ByteBuffer.wrap(start).order(order)
    val bodySize = fixed.getInt(4)
    val fieldsSize = fixed.getInt(12)
    if (bodySize !in 0..LARGEST || fieldsSize !in 0..LARGEST) throw IOException("message of $fieldsSize + $bodySize bytes")
    val rest = exactly((fieldsSize + 7) / 8 * 8 + bodySize)
    val head = Reader(ByteBuffer.wrap(start + rest.copyOf(fieldsSize)).order(order).apply { position(12) })
    val fields = (head.all("a(yv)")[0] as List<*>).associate { (it as List<*>).let { (code, v) -> code as Int to (v as Variant).value } }
    val signature = fields[8] as String? ?: ""
    val body = Reader(ByteBuffer.wrap(rest, rest.size - bodySize, bodySize).slice().order(order)).all(signature)
    return Message(
        type = start[1].toInt(),
        path = fields[1]?.toString(),
        iface = fields[2] as String?,
        member = fields[3] as String?,
        error = fields[4] as String?,
        replyTo = (fields[5] as Long?)?.toInt() ?: 0,
        destination = fields[6] as String?,
        sender = fields[7] as String?,
        signature = signature,
        body = body,
        serial = fixed.getInt(8),
        flags = start[2].toInt(),
        fds = (fields[9] as Long?)?.toInt() ?: 0,
    )
}
