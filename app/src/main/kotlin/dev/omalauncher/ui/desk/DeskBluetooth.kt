package dev.omalauncher.ui.desk

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import androidx.core.content.ContextCompat

class DeskBluetooth(
    context: Context,
    private val changed: () -> Unit,
) {
    class Now(
        val present: Boolean,
        val on: Boolean,
        val devices: List<String>,
    )

    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    init {
        val states =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) = changed()
            }
        ContextCompat.registerReceiver(context, states, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        context.getSystemService(InputManager::class.java).registerInputDeviceListener(
            object : InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(id: Int) = changed()

                override fun onInputDeviceRemoved(id: Int) = changed()

                override fun onInputDeviceChanged(id: Int) = Unit
            },
            main,
        )
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = changed()

                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
            },
            main,
        )
    }

    fun now(): Now {
        val on = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        if (!on) return Now(adapter != null, false, emptyList())
        val sounds = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in WIRELESS }.map { it.productName.toString() }
        val inputs =
            InputDevice.getDeviceIds().toList().mapNotNull { id -> InputDevice.getDevice(id) }.filter { d ->
                !d.isVirtual && d.isExternal && (d.supportsSource(InputDevice.SOURCE_MOUSE) || d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC)
            }.map { d -> d.name }
        return Now(true, true, (sounds + inputs).filter { it.isNotBlank() }.distinct())
    }

    private companion object {
        val WIRELESS =
            setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID,
            )
    }
}
