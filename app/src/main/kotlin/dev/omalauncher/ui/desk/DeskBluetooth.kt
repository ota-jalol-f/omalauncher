package dev.omalauncher.ui.desk

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

class DeskBluetooth(
    private val context: Context,
    private val changed: () -> Unit,
) {
    class Now(
        val present: Boolean,
        val on: Boolean,
        val devices: List<String>,
    )

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter = manager?.adapter
    private val proxies = ConcurrentHashMap<Int, BluetoothProfile>()

    init {
        val events =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) connectProfiles()
                    changed()
                }
            }
        val filter =
            IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
        ContextCompat.registerReceiver(context, events, filter, ContextCompat.RECEIVER_EXPORTED)
        connectProfiles()
    }

    private fun allowed() = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun connectProfiles() {
        val a = adapter ?: return
        if (!allowed()) return
        for (profile in PROFILES) {
            if (proxies.containsKey(profile)) continue
            runCatching {
                a.getProfileProxy(
                    context,
                    object : BluetoothProfile.ServiceListener {
                        override fun onServiceConnected(
                            which: Int,
                            proxy: BluetoothProfile,
                        ) {
                            proxies[which] = proxy
                            changed()
                        }

                        override fun onServiceDisconnected(which: Int) {
                            proxies.remove(which)
                        }
                    },
                    profile,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun now(): Now {
        val on = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        if (!on || !allowed()) return Now(adapter != null, on, emptyList())
        val linked = proxies.values.flatMap { runCatching { it.connectedDevices }.getOrDefault(emptyList()) }
        val low = runCatching { manager.getConnectedDevices(BluetoothProfile.GATT) }.getOrDefault(emptyList())
        val bonded = runCatching { adapter?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        val names =
            (linked + low.filter { it in bonded })
                .distinctBy { it.address }
                .mapNotNull { runCatching { if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) it.alias ?: it.name else it.name }.getOrNull() }
                .filter { it.isNotBlank() }
        return Now(true, true, names)
    }

    private companion object {
        const val HID_HOST = 4
        const val HEARING_AID = 21
        const val LE_AUDIO = 22
        val PROFILES = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, HID_HOST, HEARING_AID, LE_AUDIO)
    }
}
