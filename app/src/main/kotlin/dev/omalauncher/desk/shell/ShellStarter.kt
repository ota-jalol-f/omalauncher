package dev.omalauncher.desk.shell

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import dev.omalauncher.App
import dev.omalauncher.R
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ShellStarter(
    private val context: Context,
    private val shell: ShellLink,
    private val changed: () -> Unit,
) {
    enum class State { IDLE, STARTING, NEED_PAIRING, PAIRING, FAILED }

    @Volatile var state = State.IDLE
        private set

    @Volatile var problem: String? = null
        private set

    private val prefs = context.getSharedPreferences("desk_adb", Context.MODE_PRIVATE)
    private val worker = Executors.newSingleThreadExecutor()
    private val identity by lazy { AdbIdentity(context) }

    val paired get() = prefs.getBoolean(PAIRED, false)

    private inner class Manager : AbsAdbConnectionManager() {
        init {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("Lcom/android/org/conscrypt/")
            setApi(Build.VERSION.SDK_INT)
            setHostAddress(LOOPBACK)
            setTimeout(10, TimeUnit.SECONDS)
        }

        override fun getPrivateKey(): PrivateKey = identity.privateKey

        override fun getCertificate(): Certificate = identity.certificate

        override fun getDeviceName() = "omalauncher"
    }

    private fun set(
        s: State,
        why: String? = null,
    ) {
        state = s
        problem = why
        changed()
    }

    fun start() {
        if (shell.up || state == State.STARTING || state == State.PAIRING) return
        set(State.STARTING)
        worker.execute(::run)
    }

    private fun canWriteSecure() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun wireless(on: Boolean) = runCatching { Settings.Global.putInt(context.contentResolver, ADB_WIFI, if (on) 1 else 0) }.isSuccess

    private fun run() {
        var turnedOn = false
        try {
            val until = System.currentTimeMillis() + EXISTING_WAIT_MS
            while (!shell.up && System.currentTimeMillis() < until) Thread.sleep(200)
            if (shell.up) {
                set(State.IDLE)
                return
            }
            if (Settings.Global.getInt(context.contentResolver, ADB_WIFI, 0) != 1) {
                if (canWriteSecure() && wireless(true)) {
                    turnedOn = true
                    Thread.sleep(SETTLE_MS)
                } else if (!paired) {
                    set(State.NEED_PAIRING)
                    return
                }
            }
            Manager().use { m ->
                if (!m.autoConnect(context, CONNECT_MS)) {
                    set(if (paired) State.FAILED else State.NEED_PAIRING, context.getString(R.string.desk_adb_not_found))
                    return
                }
                val pkg = context.packageName
                val grant = if (canWriteSecure()) "" else "; pm grant $pkg ${Manifest.permission.WRITE_SECURE_SETTINGS}"
                val command = "(" + ShellLink.command("\$(pm path $pkg | cut -d: -f2)", "$pkg.adb", pkg) + " </dev/null >$LOG 2>&1 &); sleep 2" + grant
                m.openStream("shell:$command").use { stream ->
                    val input = stream.openInputStream()
                    val buffer = ByteArray(1024)
                    runCatching { while (input.read(buffer) >= 0) Unit }
                }
            }
            prefs.edit().putBoolean(PAIRED, true).apply()
            val started = System.currentTimeMillis() + SERVICE_WAIT_MS
            while (!shell.up && System.currentTimeMillis() < started) Thread.sleep(200)
            if (shell.up) set(State.IDLE) else set(State.FAILED, context.getString(R.string.desk_adb_no_service))
        } catch (e: AdbPairingRequiredException) {
            prefs.edit().putBoolean(PAIRED, false).apply()
            set(State.NEED_PAIRING)
        } catch (e: Exception) {
            set(State.FAILED, e.message ?: e.javaClass.simpleName)
        } finally {
            if (turnedOn) wireless(false)
        }
    }

    fun pair(code: String) {
        set(State.PAIRING)
        worker.execute {
            try {
                val port = findPairingPort() ?: throw IllegalStateException(context.getString(R.string.desk_adb_no_pairing))
                val ok = Manager().use { it.pair(LOOPBACK, port, code.trim()) }
                if (!ok) throw IllegalStateException(context.getString(R.string.desk_adb_pair_failed))
                prefs.edit().putBoolean(PAIRED, true).apply()
                notifyPairing(context.getString(R.string.desk_adb_paired), done = true)
                state = State.STARTING
                changed()
                run()
            } catch (e: Exception) {
                set(State.NEED_PAIRING, e.message ?: e.javaClass.simpleName)
                notifyPairing(context.getString(R.string.desk_adb_pair_failed) + ": " + (e.message ?: ""), done = false)
            }
        }
    }

    @SuppressLint("NewApi")
    private fun findPairingPort(): Int? {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = CountDownLatch(1)
        var port: Int? = null
        val listener =
            object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) = Unit

                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onStartDiscoveryFailed(
                    serviceType: String,
                    errorCode: Int,
                ) = found.countDown()

                override fun onStopDiscoveryFailed(
                    serviceType: String,
                    errorCode: Int,
                ) = Unit

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

                @Suppress("DEPRECATION")
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    nsd.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(
                                info: NsdServiceInfo,
                                errorCode: Int,
                            ) = Unit

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                port = info.port
                                found.countDown()
                            }
                        },
                    )
                }
            }
        nsd.discoverServices(PAIRING_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        found.await(PAIRING_WAIT_S, TimeUnit.SECONDS)
        runCatching { nsd.stopServiceDiscovery(listener) }
        return port
    }

    fun askForCode() {
        notifyPairing(context.getString(R.string.desk_adb_enter_code), done = false, input = true)
        runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun notifyPairing(
        text: String,
        done: Boolean,
        input: Boolean = false,
    ) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.desk_adb_channel), NotificationManager.IMPORTANCE_HIGH))
        val builder =
            android.app.Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.desk_adb_title))
                .setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(false)
                .setAutoCancel(done)
                .setTimeoutAfter(if (done) 8_000L else 600_000L)
        if (input) {
            val remote = RemoteInput.Builder(KEY_CODE).setLabel(context.getString(R.string.desk_adb_code_label)).build()
            val intent = Intent(context, PairingReceiver::class.java)
            val pending = PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            builder.addAction(
                android.app.Notification.Action.Builder(null, context.getString(R.string.desk_adb_code_action), pending).addRemoteInput(remote).build(),
            )
        }
        runCatching { nm.notify(NOTIFICATION, builder.build()) }
    }

    class PairingReceiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) {
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()?.filter { it.isDigit() } ?: return
            (context.applicationContext as App).runtime.desk.starter.pair(code)
        }
    }

    companion object {
        private const val LOOPBACK = "127.0.0.1"
        private const val LOG = "/data/local/tmp/omalauncher-desk.log"
        private const val ADB_WIFI = "adb_wifi_enabled"
        private const val PAIRED = "paired"
        private const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
        private const val CHANNEL = "desk_pairing"
        private const val NOTIFICATION = 4711
        private const val KEY_CODE = "code"
        private const val SETTLE_MS = 1500L
        private const val EXISTING_WAIT_MS = 3000L
        private const val CONNECT_MS = 8000L
        private const val SERVICE_WAIT_MS = 20_000L
        private const val PAIRING_WAIT_S = 20L
    }
}
