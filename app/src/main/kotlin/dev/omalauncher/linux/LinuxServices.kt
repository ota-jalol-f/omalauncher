package dev.omalauncher.linux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import dev.omalauncher.R
import dev.omalauncher.dbus.BatteryNow
import dev.omalauncher.dbus.Bus
import dev.omalauncher.dbus.Inhibitors
import dev.omalauncher.dbus.LinuxNotification
import dev.omalauncher.dbus.Machine
import dev.omalauncher.dbus.MachineHost
import dev.omalauncher.dbus.NetworkNow
import dev.omalauncher.dbus.NotificationHost
import dev.omalauncher.dbus.Notifications
import dev.omalauncher.dbus.Players
import dev.omalauncher.dbus.ScreenCast
import dev.omalauncher.dbus.Playing
import dev.omalauncher.dbus.RawImage
import dev.omalauncher.dbus.Tray
import dev.omalauncher.dbus.TrayItem
import dev.omalauncher.dbus.Wire
import dev.omalauncher.graphics.decodeIcon
import dev.omalauncher.system.Note
import dev.omalauncher.system.NotificationFeed
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlin.concurrent.thread

private class LocalWire(
    path: File,
) : Wire {
    private val socket = LocalSocket().apply { connect(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM)) }
    override val input = socket.inputStream
    override val output = socket.outputStream

    override fun attach(fds: List<FileDescriptor>) = socket.setFileDescriptorsForSend(fds.toTypedArray())

    override fun close() = socket.close()
}

class LinuxServices(
    private val context: Context,
    private val proot: Proot,
    private val nameOf: (desktopEntry: String?, app: String) -> String,
    private val openApp: (desktopEntry: String?, app: String) -> Unit,
    private val screenShare: ScreenShare,
) {
    private val main = Handler(Looper.getMainLooper())
    private var wanted = false
    private var started = false

    @Volatile private var session: Bus? = null

    @Volatile private var system: Bus? = null

    var tray by mutableStateOf<Tray?>(null)
        private set

    var trayItems by mutableStateOf(emptyList<TrayItem>())
        private set

    var trayChanged: () -> Unit = {}

    var playing by mutableStateOf<Playing?>(null)
        private set

    private var players: Players? = null

    private var inhibited = false
    private val holds = HashSet<Any>()
    private var holders by mutableIntStateOf(0)

    val awake get() = holders > 0

    private fun hold(
        owner: Any,
        on: Boolean,
    ) = main.post {
        if (on) holds += owner else holds -= owner
        holders = holds.size
    }

    fun start() {
        wanted = true
        if (started) return
        started = true
        registerAnswers()
        thread(name = "linux-services", isDaemon = true) {
            keep(File(proot.runtimeDir, "bus"), ::serveSession) { bus ->
                session = bus
                if (bus == null) sessionEnded()
            }
        }
        thread(name = "linux-system", isDaemon = true) { keep(proot.hostFile(SYSTEM_BUS), ::serveSystem) { system = it } }
    }

    fun stop() {
        wanted = false
        session?.close()
        system?.close()
    }

    private fun keep(
        socket: File,
        serve: (Bus) -> Unit,
        use: (Bus?) -> Unit,
    ) {
        val ended = Object()
        while (true) {
            if (!wanted || !socket.exists()) {
                Thread.sleep(RETRY_MS)
                continue
            }
            var wire: LocalWire? = null
            var bus: Bus? = null
            runCatching {
                val w = LocalWire(socket).also { wire = it }
                val b =
                    Bus(w) { e ->
                        Log.w(TAG, socket.name, e)
                        synchronized(ended) { ended.notifyAll() }
                    }.also { bus = it }
                use(b)
                serve(b)
                synchronized(ended) { while (b.open) ended.wait(RETRY_MS) }
            }.onFailure { Log.w(TAG, "no ${socket.name}", it) }
            bus?.close()
            runCatching { wire?.close() }
            use(null)
            Thread.sleep(RETRY_MS)
        }
    }

    private var notifications: Notifications? = null
    private val screenSaver = Any()

    private fun sessionEnded() {
        tray?.stop()
        players?.stop()
        hold(screenSaver, false)
        main.post {
            tray = null
            trayItems = emptyList()
            trayChanged()
            play(null)
        }
    }

    private fun serveSession(bus: Bus) {
        notifications = Notifications(bus, AndroidNotifications()).also(Notifications::start)
        val icons =
            Tray(bus) { items ->
                main.post {
                    trayItems = items
                    trayChanged()
                }
            }
        icons.start()
        main.post { tray = icons }
        players = Players(bus) { now -> main.post { play(now) } }.also(Players::start)
        val cast = ScreenCast(bus, screenShare).also(ScreenCast::start)
        screenShare.ended = cast::ended
        Inhibitors(bus) { on ->
            inhibited = on
            hold(screenSaver, on)
        }.start()
    }

    private val noteIcons =
        object : LinkedHashMap<String, Bitmap?>(ICON_CACHE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>) = size > ICON_CACHE
        }

    fun icon(
        name: String,
        dir: String? = null,
    ): Bitmap? =
        synchronized(noteIcons) {
            noteIcons.getOrPut("$dir/$name") {
                val path = name.removePrefix("file://")
                val file =
                    if (path.startsWith("/")) {
                        proot.guestFile(Uri.decode(path))
                    } else {
                        dir?.let { d -> listOf("", "hicolor/22x22/apps/", "hicolor/24x24/apps/", "hicolor/scalable/apps/").flatMap { listOf("$d/$it$name.png", "$d/$it$name.svg") } }?.firstNotNullOfOrNull { p -> proot.guestFile(p)?.takeIf { it.isFile } }
                            ?: resolveLinuxIcon(proot.rootfs, name)
                            ?: SYMBOLIC.firstNotNullOfOrNull { d -> File(proot.rootfs, "$d/$name.svg").takeIf { it.isFile } }
                    } ?: return@getOrPut null
                decodeIcon(file, ICON_PX)
            }
        }

    fun bitmap(raw: RawImage): Bitmap? =
        runCatching {
            val out = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
            val px = IntArray(raw.width)
            for (y in 0 until raw.height) {
                for (x in 0 until raw.width) {
                    val at = y * raw.stride + x * raw.channels
                    val a = if (raw.alpha) raw.pixels[at + 3].toInt() and 0xff else 0xff
                    px[x] = (a shl 24) or ((raw.pixels[at].toInt() and 0xff) shl 16) or ((raw.pixels[at + 1].toInt() and 0xff) shl 8) or (raw.pixels[at + 2].toInt() and 0xff)
                }
                out.setPixels(px, 0, raw.width, 0, y, raw.width, 1)
            }
            out
        }.getOrNull()

    private val manager get() = context.getSystemService(NotificationManager::class.java)

    private inner class AndroidNotifications : NotificationHost {
        override fun show(n: LinuxNotification) {
            val app = nameOf(n.desktopEntry, n.app)
            val picture = n.image?.let(::bitmap) ?: n.icon?.let { icon(it) } ?: n.desktopEntry?.let { icon(it) }
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.linux_apps_channel), NotificationManager.IMPORTANCE_HIGH))
            manager.createNotificationChannel(NotificationChannel(QUIET, context.getString(R.string.linux_apps_quiet_channel), NotificationManager.IMPORTANCE_LOW))
            val buttons = n.actions.filter { it.first != DEFAULT }
            val b =
                Notification
                    .Builder(context, if (n.silent) QUIET else CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(n.title)
                    .setContentText(n.text)
                    .setSubText(app)
                    .setStyle(Notification.BigTextStyle().bigText(n.text))
                    .setLargeIcon(picture)
                    .setContentIntent(answer(n, DEFAULT))
                    .setDeleteIntent(answer(n, GONE))
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(n.replaces)
            for ((key, label) in buttons.take(3)) b.addAction(Notification.Action.Builder(null, label, answer(n, key)).build())
            if (n.timeoutMs > 0) b.setTimeoutAfter(n.timeoutMs.toLong().coerceAtLeast(LEAST_MS))
            if (manager.areNotificationsEnabled()) manager.notify(CHANNEL, n.id, b.build())
            NotificationFeed.post(
                Note(
                    key = key(n.id),
                    app = app,
                    icon = picture?.let { BitmapDrawable(context.resources, it) },
                    title = n.title,
                    text = n.text,
                    time = System.currentTimeMillis(),
                    urgent = n.urgent,
                    actions = buttons.map { (key, label) -> label to { answered(n.id, key, n.stays, n.desktopEntry, n.app) } },
                    open = { answered(n.id, DEFAULT, n.stays, n.desktopEntry, n.app) },
                    dismiss = { answered(n.id, GONE, n.stays, n.desktopEntry, n.app) },
                ),
                alerts = !n.silent,
            )
        }

        override fun hide(id: Int) {
            manager.cancel(CHANNEL, id)
            NotificationFeed.remove(key(id))
        }
    }

    private fun key(id: Int) = "linux/$id"

    private fun answer(
        n: LinuxNotification,
        action: String,
    ): PendingIntent {
        val intent =
            Intent(ANSWER)
                .setPackage(context.packageName)
                .setData(Uri.fromParts("linux", "${n.id}/$action", null))
                .putExtra("id", n.id)
                .putExtra("action", action)
                .putExtra("stays", n.stays)
                .putExtra("entry", n.desktopEntry)
                .putExtra("app", n.app)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun registerAnswers() {
        val answers =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) = answered(intent.getIntExtra("id", 0), intent.getStringExtra("action").orEmpty(), intent.getBooleanExtra("stays", false), intent.getStringExtra("entry"), intent.getStringExtra("app").orEmpty())
            }
        ContextCompat.registerReceiver(context, answers, IntentFilter(ANSWER).apply { addDataScheme("linux") }, ContextCompat.RECEIVER_NOT_EXPORTED)
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    batteryIntent = intent
                    thread(name = "battery-bus") { runCatching { machine?.batteryChanged() } }
                }
            },
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        )
        connectivity.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) = networkIs(networkOf(capabilities))

                override fun onLost(network: Network) = networkIs(OFFLINE)
            },
        )
    }

    private fun answered(
        id: Int,
        action: String,
        stays: Boolean,
        entry: String?,
        app: String,
    ) {
        thread(name = "notification-answer") {
            val n = notifications ?: return@thread
            runCatching { if (action == GONE) n.dismissed(id) else n.invoke(id, action, stays) }
        }
        if (action == DEFAULT) openApp(entry, app)
    }

    private var media: MediaSession? = null

    private fun play(now: Playing?) {
        playing = now
        if (now == null) {
            media?.isActive = false
            manager.cancel(MEDIA, 1)
            return
        }
        val s = media ?: newSession().also { media = it }
        val art = now.art?.let { icon(it) }
        s.setMetadata(
            MediaMetadata
                .Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, now.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, now.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, now.lengthMs)
                .putBitmap(MediaMetadata.METADATA_KEY_ART, art)
                .build(),
        )
        val can =
            PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or (if (now.next) PlaybackState.ACTION_SKIP_TO_NEXT else 0) or
                (if (now.previous) PlaybackState.ACTION_SKIP_TO_PREVIOUS else 0) or if (now.seeks) PlaybackState.ACTION_SEEK_TO else 0
        s.setPlaybackState(PlaybackState.Builder().setActions(can).setState(if (now.on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, now.positionMs, if (now.on) 1f else 0f).build())
        s.isActive = true
        manager.createNotificationChannel(NotificationChannel(MEDIA, context.getString(R.string.linux_media_channel), NotificationManager.IMPORTANCE_LOW))
        val n =
            Notification
                .Builder(context, MEDIA)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(now.title)
                .setContentText(now.artist)
                .setSubText(now.name)
                .setLargeIcon(art)
                .setOngoing(now.on)
                .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken))
                .build()
        if (manager.areNotificationsEnabled()) manager.notify(MEDIA, 1, n)
    }

    private fun newSession() =
        MediaSession(context, "linux").apply {
            setCallback(
                object : MediaSession.Callback() {
                    override fun onPlay() = command("Play")

                    override fun onPause() = command("Pause")

                    override fun onSkipToNext() = command("Next")

                    override fun onSkipToPrevious() = command("Previous")

                    override fun onStop() = command("Stop")

                    override fun onSeekTo(pos: Long) {
                        playing?.let { players?.seek(it, pos) }
                    }
                },
            )
        }

    private fun command(what: String) {
        players?.command(what)
    }

    private var machine: Machine? = null

    @Volatile private var batteryIntent: Intent? = null
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    @Volatile private var networkNow = OFFLINE

    private fun networkIs(now: NetworkNow) {
        if (now == networkNow) return
        networkNow = now
        thread(name = "network-bus") { runCatching { machine?.networkChanged() } }
    }

    private fun networkOf(c: NetworkCapabilities) =
        NetworkNow(
            online = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            kind =
                when {
                    c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkNow.Kind.WIFI
                    c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkNow.Kind.WIRED
                    c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkNow.Kind.MOBILE
                    else -> NetworkNow.Kind.OTHER
                },
            metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            name = "Android",
        )

    private fun serveSystem(bus: Bus) {
        machine = Machine(bus, PhoneMachine()).also(Machine::start)
    }

    private inner class PhoneMachine : MachineHost {
        private val meter = context.getSystemService(BatteryManager::class.java)
        override val user get() = proot.user ?: "root"
        override val uid get() = if (proot.user != null) LinuxAccount.ID else 0
        override val hostname get() = runCatching { File(proot.rootfs, "etc/hostname").readText().trim() }.getOrDefault("phone")
        override val model = "${Build.MANUFACTURER} ${Build.MODEL}"
        override val timeZone: String get() = java.util.TimeZone.getDefault().id

        override fun battery(): BatteryNow {
            val i = batteryIntent
            val percent = i?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100.0 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0.0
            val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
            val volts = (i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0) / 1000.0
            val amps = Math.abs(meter.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)) / 1_000_000.0
            val hours = meter.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).coerceAtLeast(0) / 1_000_000.0
            val energy = hours * volts
            return BatteryNow(
                percent = percent,
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING,
                full = status == BatteryManager.BATTERY_STATUS_FULL,
                plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
                watts = amps * volts,
                volts = volts,
                energyWh = energy,
                fullWh = if (percent > 0) energy * 100 / percent else energy,
                celsius = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0,
                secondsToFull = meter.computeChargeTimeRemaining().coerceAtLeast(0) / 1000,
            )
        }

        override fun network() = networkNow

        override fun installedVersion(pkg: String) =
            File(proot.rootfs, "var/lib/pacman/local")
                .list()
                ?.firstNotNullOfOrNull { Regex("${Regex.escape(pkg)}-(?:\\d+:)?([^-]+)-[^-]+").matchEntire(it)?.groupValues?.get(1) }

        override fun inhibit(
            what: String,
            who: String,
            why: String,
        ): FileDescriptor? {
            val (ours, theirs) = ParcelFileDescriptor.createPipe()
            val owner = Any()
            val counts = "idle" in what || "sleep" in what
            if (counts) hold(owner, true)
            thread(name = "inhibit", isDaemon = true) {
                runCatching { ParcelFileDescriptor.AutoCloseInputStream(ours).use { it.read() } }
                if (counts) hold(owner, false)
            }
            main.postDelayed({ runCatching { theirs.close() } }, HAND_OVER_MS)
            return theirs.fileDescriptor
        }
    }

    companion object {
        private const val TAG = "services"
        private const val RETRY_MS = 1000L
        private const val HAND_OVER_MS = 5000L
        private const val LEAST_MS = 3000L
        private const val ICON_PX = 128
        private const val ICON_CACHE = 64
        private const val CHANNEL = "linux-apps"
        private const val QUIET = "linux-apps-quiet"
        private const val MEDIA = "linux-media"
        private const val DEFAULT = "default"
        private const val GONE = "\u0000gone"
        private const val ANSWER = "dev.omalauncher.LINUX_NOTIFICATION"
        const val SYSTEM_BUS = "/run/dbus/system_bus_socket"
        private val SYMBOLIC = listOf("usr/share/icons/Adwaita/symbolic/status", "usr/share/icons/Adwaita/symbolic/devices", "usr/share/icons/Adwaita/symbolic/apps", "usr/share/icons/hicolor/symbolic/apps")
        private val OFFLINE = NetworkNow(online = false, NetworkNow.Kind.NONE, metered = false, name = "")

        const val SYSTEM_BUS_CONFIG = "/usr/local/share/omalauncher/system-bus.conf"

        val SYSTEM_BUS_TEXT =
            """
            <!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN" "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
            <busconfig>
              <type>system</type>
              <listen>unix:path=$SYSTEM_BUS</listen>
              <auth>EXTERNAL</auth>
              <policy context="default">
                <allow user="*"/>
                <allow own="*"/>
                <allow send_destination="*" eavesdrop="true"/>
                <allow eavesdrop="true"/>
              </policy>
            </busconfig>
            """.trimIndent() + "\n"
    }
}
