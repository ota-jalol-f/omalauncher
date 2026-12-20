package dev.omalauncher.wayland

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.util.Log
import android.webkit.MimeTypeMap
import dev.omalauncher.system.readUpTo
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.concurrent.thread

private const val TAG = "wl.clipboard"

private val TEXT_MIMES = listOf("text/plain;charset=utf-8", "UTF8_STRING", "text/plain", "TEXT", "STRING")

/**
 * Android's clipboard limit is a binder transaction (1 MB, shared with the process's other calls); larger copies stay
 * inside Linux. The text travels as UTF-16, two bytes for each byte of ASCII read here, so this is a quarter of it.
 */
private const val MAX_MIRROR_BYTES = 256 * 1024

interface SystemClipboard {
    data class Stamp(val timestamp: Long, val owner: String? = null)

    fun text(): String?

    fun setText(text: String): Stamp?

    fun stamp(): Stamp?
}

class Selection(
    private val server: WaylandServer,
) {
    var system: SystemClipboard? = null

    private var source: DataSource? = null

    private var once: String? = null

    private var stamp: SystemClipboard.Stamp? = null

    fun set(source: DataSource?) {
        if (source === this.source) return
        once = null
        this.source?.cancel()
        this.source = source
        stamp = system?.stamp()
        if (source != null) mirror(source)
        offerToFocus()
    }

    fun sourceDestroyed(source: DataSource) {
        if (this.source !== source) return
        this.source = null
        offerToFocus()
    }

    fun systemChanged() {
        if (!refresh()) offerToFocus()
    }

    fun focusChanged(client: Client) {
        once = null
        refresh()
        offer(client)
    }

    private fun refresh(): Boolean {
        val src = source ?: return false
        val system = system ?: return true
        if (system.stamp() == stamp) return true
        source = null
        src.cancel(supersededBySystem = true)
        return false
    }

    fun insert(text: String) {
        once = text
        offerToFocus()
    }

    fun inserted() {
        once = null
        offerToFocus()
    }

    fun offerToFocus() {
        server.input.keyboardFocus?.let { offer(it.client) }
    }

    fun offer(client: Client) {
        val devices = client.all(DataDevice::class.java)
        if (devices.isEmpty()) return
        val once = once
        val src = source.takeIf { once == null }
        // Android hides whether its clipboard has text from a window that's just getting focus.
        val mimes =
            when {
                once != null -> TEXT_MIMES
                src != null -> src.mimes.toList()
                system != null -> TEXT_MIMES
                else -> null
            }
        for (d in devices) {
            if (mimes == null) {
                d.send(d.event(5).obj(0))
                continue
            }
            val offer = client.register(DataOffer(client, client.newServerId(), d.version, src, this, once))
            d.send(d.event(0).int(offer.id))
            for (m in mimes) offer.send(offer.event(0).string(m))
            d.send(d.event(5).obj(offer.id))
        }
    }

    private fun mirror(source: DataSource) {
        val system = system ?: return
        val mime = TEXT_MIMES.firstOrNull { it in source.mimes } ?: return
        val (read, write) = ParcelFileDescriptor.createPipe()
        source.send(source.event(1).string(mime).fd(write.detachFd(), close = true))
        thread(name = "wl-clip-read", isDaemon = true) {
            val bytes =
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(read).use { it.readUpTo(MAX_MIRROR_BYTES + 1) }
                } catch (e: IOException) {
                    Log.w(TAG, "reading the selection failed", e)
                    return@thread
                }
            if (bytes.isEmpty() || bytes.size > MAX_MIRROR_BYTES) return@thread
            synchronized(server) {
                if (this.source !== source) return@thread
                if (!runCatching { refresh() }.getOrDefault(false)) {
                    dropSuperseded(source)
                    return@thread
                }
                // A transaction too large for a busy binder buffer throws here.
                val written =
                    try {
                        system.setText(String(bytes, Charsets.UTF_8))
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "the selection didn't fit Android's clipboard", e)
                        return@thread
                    }
                if (written == null) dropSuperseded(source) else stamp = written
            }
        }
    }

    private fun dropSuperseded(source: DataSource) {
        source.cancel(supersededBySystem = true)
        if (this.source === source) this.source = null
        offerToFocus()
    }

    fun receive(
        offered: DataSource?,
        mime: String?,
        fd: Int,
    ) {
        val previous = source
        val unchanged =
            runCatching { refresh() }.getOrElse {
                Native.close(fd)
                return
            }
        if (previous != null && !unchanged) offerToFocus()
        when {
            offered == null -> paste(fd)
            !offered.cancelled -> offered.send(offered.event(1).string(mime).fd(fd, close = true))
            source == null && offered.supersededBySystem && mime in TEXT_MIMES -> paste(fd)
            else -> Native.close(fd)
        }
    }

    fun paste(
        fd: Int,
        text: String? = null,
    ) {
        val system = system
        thread(name = "wl-clip-write", isDaemon = true) {
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.adoptFd(fd)).use { out ->
                val text = text ?: runCatching { system?.text() }.getOrNull() ?: return@thread
                // The client may stop reading early (EPIPE).
                runCatching { out.write(text.toByteArray()) }
            }
        }
    }
}

class DataDeviceManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_data_device_manager"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> client.register(DataSource(client, args.newId(), version))
            1 -> {
                client.register(DataDevice(client, args.newId(), version))
                val selection = client.server.selection
                if (client.server.input.keyboardFocus?.client === client) selection.offer(client)
            }
        }
    }
}

class DataSource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_data_source"

    val mimes = LinkedHashSet<String>()

    var cancelled = false
        private set

    var supersededBySystem = false
        private set

    var actions = COPY
        private set

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> args.string()?.let { mimes += it }
            1 -> destroy()
            2 -> actions = args.uint()
        }
    }

    fun target(mime: String?) = send(event(0).string(mime))

    fun action(chosen: Int) {
        if (version >= 3) send(event(5).uint(chosen))
    }

    fun dropped() {
        if (version >= 3) send(event(3))
    }

    fun finished() {
        if (version >= 3) send(event(4))
    }

    fun cancel(supersededBySystem: Boolean = false) {
        if (cancelled) return
        cancelled = true
        this.supersededBySystem = supersededBySystem
        send(event(2))
    }

    override fun onDestroy() {
        cancelled = true
        client.server.selection.sourceDestroyed(this)
        client.server.input.sourceDestroyed(this)
    }

    private companion object {
        const val COPY = 1
    }
}

class DataDevice(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_data_device"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                val source = client.get<DataSource>(args.obj())
                val origin = client.get<Surface>(args.obj()) ?: return source?.cancel() ?: Unit
                val icon = client.get<Surface>(args.obj())
                client.server.input.startDrag(source, origin, icon)
            }
            1 -> {
                val source = args.obj().takeIf { it != 0 }?.let { client.get<DataSource>(it) ?: return }
                client.server.selection.set(source)
            }
            2 -> destroy()
        }
    }
}

class DataOffer(
    client: Client,
    id: Int,
    version: Int,
    private val source: DataSource?,
    private val selection: Selection,
    private val text: String? = null,
) : Resource(client, id, version) {
    override val iface = "wl_data_offer"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            1 -> {
                val mime = args.string()
                val fd = args.fd()
                if (fd < 0) return
                if (text != null) {
                    selection.paste(fd, text)
                    selection.inserted()
                } else {
                    selection.receive(source, mime, fd)
                }
            }
            2 -> destroy()
        }
    }
}

/** opencode and Claude Code attach a pasted image path as an image. */
class GuestImages(
    private val context: Context,
    val dir: File,
    private val guestPath: (File) -> String?,
    private val prefix: String = "clipboard",
) {
    fun save(
        uri: Uri,
        mime: String? = null,
    ): File? {
        val type = mime ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val ext = type?.let(MimeTypeMap.getSingleton()::getExtensionFromMimeType) ?: "img"
        val name = "$prefix-${LocalDateTime.now().format(NAME_TIME)}"
        val file = generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$name.$ext" else "$name-$it.$ext") }.first { !it.exists() }
        try {
            dir.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: return null
        } catch (e: Exception) {
            Log.w(TAG, "saving the image failed", e)
            file.delete()
            return null
        }
        return file
    }

    fun guestPath(file: File) = guestPath.invoke(file)

    private companion object {
        val NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}

class AndroidClipboard(
    private val context: Context,
    private val images: GuestImages,
    onChange: () -> Unit,
) : SystemClipboard {
    private val manager = context.getSystemService(ClipboardManager::class.java)

    private var savedStamp = 0L
    private var saved: File? = null

    init {
        manager.addPrimaryClipChangedListener { onChange() }
    }

    override fun text(): String? {
        val clip = manager.primaryClip?.takeIf { it.itemCount > 0 } ?: return null
        val item = clip.getItemAt(0)
        return imagePath(item, clip.description.timestamp) ?: item.coerceToText(context)?.toString()
    }

    @Synchronized
    private fun imagePath(
        item: ClipData.Item,
        stamp: Long,
    ): String? {
        val uri = item.uri ?: return null
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.takeIf { it.startsWith("image/") } ?: return null
        val file = saved?.takeIf { stamp == savedStamp && it.exists() } ?: images.save(uri, mime) ?: return null
        savedStamp = stamp
        saved = file
        return images.guestPath(file)
    }

    override fun setText(text: String): SystemClipboard.Stamp? {
        val owner = UUID.randomUUID().toString()
        val clip = ClipData.newPlainText("Linux", text)
        clip.description.extras = PersistableBundle().apply { putString(OWNER_KEY, owner) }
        manager.setPrimaryClip(clip)
        return stamp()?.takeIf { it.owner == owner }
    }

    override fun stamp(): SystemClipboard.Stamp? = manager.primaryClipDescription?.let { SystemClipboard.Stamp(it.timestamp, it.extras?.getString(OWNER_KEY)) }

    private companion object {
        const val OWNER_KEY = "dev.omalauncher.clipboard.owner"
    }
}
