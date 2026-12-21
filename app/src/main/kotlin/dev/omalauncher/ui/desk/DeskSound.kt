package dev.omalauncher.ui.desk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import dev.omalauncher.R
import dev.omalauncher.desk.shell.DeskProtocol
import dev.omalauncher.desk.shell.ShellLink

class DeskSound(
    private val context: Context,
    private val shell: ShellLink,
    private val prefs: DeskPrefs,
    private val strings: DeskStrings,
    private val monitorName: () -> String?,
    private val changed: () -> Unit,
    private val volumeChanged: () -> Unit,
) {
    class Device(
        val id: Int,
        val label: String,
        val name: String = label,
    )

    private val audio = context.getSystemService(AudioManager::class.java)

    init {
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                    if (added.any { it.isSource } && prefs.microphone.isNotEmpty()) applyMicrophone()
                    changed()
                }

                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = changed()
            },
            Handler(Looper.getMainLooper()),
        )
        val volumes =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) = volumeChanged()
            }
        ContextCompat.registerReceiver(context, volumes, IntentFilter(VOLUME_CHANGED), ContextCompat.RECEIVER_EXPORTED)
    }

    private fun kind(d: AudioDeviceInfo): Int? =
        when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> R.string.desk_sound_phone
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> R.string.desk_sound_bluetooth
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> R.string.desk_sound_monitor
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> R.string.desk_sound_usb
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE -> R.string.desk_sound_wired
            AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_DOCK_ANALOG -> R.string.desk_sound_dock
            else -> null
        }

    fun outputs(): List<Device> {
        val list = arrayListOf(Device(0, strings.get(R.string.desk_sound_auto)))
        val seen = HashSet<String>()
        for (d in audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            val kind = kind(d) ?: continue
            val phone = d.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            val name = if (phone) strings.get(kind) else monitorName().takeIf { kind == R.string.desk_sound_monitor } ?: d.productName.toString()
            if (seen.add("${d.type}/${d.address}/$name")) list += Device(d.id, if (phone) name else strings.get(kind) + ": " + name, name)
        }
        return list
    }

    @WorkerThread
    fun current(): Int {
        val preferred = shell.preferredAudio() ?: return 0
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == preferred.type && it.address == preferred.address && kind(it) != null }?.id ?: 0
    }

    val loudest get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    var volume: Int
        get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        set(value) = audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)

    @WorkerThread
    fun playing(): Int {
        val chosen = current()
        if (chosen != 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return chosen
        val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        return audio.getAudioDevicesForAttributes(music).firstOrNull { kind(it) != null }?.id ?: 0
    }

    private fun input(d: AudioDeviceInfo): String? {
        if (d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) return strings.get(R.string.desk_sound_phone)
        val kind = if (d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) R.string.desk_sound_bluetooth else kind(d)
        return kind?.let { strings.get(it) + ": " + d.productName }
    }

    private fun microphoneKey(d: AudioDeviceInfo) = if (d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) PHONE else "${d.type}/${d.productName}"

    private fun inputDevices() =
        audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { input(it) != null && it.address != DeskProtocol.BACK_MICROPHONE }
            .distinctBy(::microphoneKey)

    fun microphones(): List<Device> = listOf(Device(0, strings.get(R.string.desk_sound_auto))) + inputDevices().map { Device(it.id, input(it).orEmpty()) }

    fun microphone(): Int = inputDevices().firstOrNull { microphoneKey(it) == prefs.microphone }?.id ?: 0

    fun chooseMicrophone(id: Int) {
        prefs.microphone = inputDevices().firstOrNull { it.id == id }?.let(::microphoneKey).orEmpty()
        applyMicrophone()
    }

    fun applyMicrophone() {
        if (shell.up) shell.microphone(microphone())
    }

    fun heardFrom(): String? = audio.activeRecordingConfigurations.firstNotNullOfOrNull { it.audioDevice }?.let(::input)

    private companion object {
        const val PHONE = "phone"

        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    }
}
