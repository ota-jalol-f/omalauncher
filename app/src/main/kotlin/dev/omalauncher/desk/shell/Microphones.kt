package dev.omalauncher.desk.shell

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.S)
internal class Microphones(
    private val audio: AudioManager,
    private val handler: Handler,
    private val log: (String) -> Unit,
) {
    private val attributesClass = Class.forName("android.media.AudioDeviceAttributes")
    private var headset: AudioDeviceInfo? = null
    private var talking = false
    private var watching = false

    private val recordings =
        object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = route(configs)
        }

    fun use(device: Int): Boolean {
        val inputs = audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val chosen = inputs.firstOrNull { it.id == device }
        if (device != 0 && chosen == null) return false
        val done = SOURCES.map { source -> prefer(source, chosen?.let { own(it, source, inputs) }) }
        watchHeadset(chosen?.takeIf { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO })
        log("microphone -> ${chosen?.type} ${chosen?.productName}: $done")
        return done.any { it }
    }

    private fun own(
        chosen: AudioDeviceInfo,
        source: Int,
        inputs: Array<AudioDeviceInfo>,
    ): AudioDeviceInfo {
        if (chosen.type != AudioDeviceInfo.TYPE_BUILTIN_MIC || source != MediaRecorder.AudioSource.CAMCORDER) return chosen
        return inputs.firstOrNull { it.type == chosen.type && it.address == DeskProtocol.BACK_MICROPHONE } ?: chosen
    }

    private fun prefer(
        source: Int,
        device: AudioDeviceInfo?,
    ): Boolean =
        runCatching {
            if (device == null) {
                AudioManager::class.java.getMethod("clearPreferredDevicesForCapturePreset", Int::class.javaPrimitiveType).invoke(audio, source)
            } else {
                val attributes = attributesClass.getConstructor(AudioDeviceInfo::class.java).newInstance(device)
                AudioManager::class.java.getMethod("setPreferredDeviceForCapturePreset", Int::class.javaPrimitiveType, attributesClass).invoke(audio, source, attributes)
            }
        }.onFailure { log("microphone for source $source: ${it.cause ?: it}") }.getOrNull() == true

    private fun watchHeadset(device: AudioDeviceInfo?) {
        headset = device
        if (device != null && !watching) {
            watching = true
            audio.registerAudioRecordingCallback(recordings, handler)
        } else if (device == null && watching) {
            watching = false
            audio.unregisterAudioRecordingCallback(recordings)
        }
        route(audio.activeRecordingConfigurations)
    }

    private fun route(configs: List<AudioRecordingConfiguration>) {
        val device = headset
        val wanted = device != null && configs.any { it.clientAudioSource in SOURCES && !it.isClientSilenced }
        if (wanted == talking) return
        talking = wanted
        if (device != null && wanted) {
            val link = audio.availableCommunicationDevices.firstOrNull { it.type == device.type && it.address == device.address }
            log("headset microphone on: ${link != null && audio.setCommunicationDevice(link)}")
        } else {
            audio.clearCommunicationDevice()
            log("headset microphone off")
        }
    }

    private companion object {
        val SOURCES =
            listOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.VOICE_PERFORMANCE,
            )
    }
}
