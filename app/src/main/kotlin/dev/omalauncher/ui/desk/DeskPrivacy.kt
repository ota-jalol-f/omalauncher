package dev.omalauncher.ui.desk

import android.content.Context
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread

class DeskPrivacy(
    context: Context,
    private val changed: () -> Unit,
) {
    private val busyCameras = HashSet<String>()
    private var recording = false

    val camera get() = busyCameras.isNotEmpty()
    val microphone get() = recording

    init {
        val main = Handler(Looper.getMainLooper())
        context.getSystemService(CameraManager::class.java).registerAvailabilityCallback(
            object : CameraManager.AvailabilityCallback() {
                override fun onCameraAvailable(id: String) {
                    if (busyCameras.remove(id)) changed()
                }

                override fun onCameraUnavailable(id: String) {
                    if (busyCameras.add(id)) changed()
                }
            },
            main,
        )
        val audio = context.getSystemService(AudioManager::class.java)
        audio.registerAudioRecordingCallback(
            object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = heard(configs)
            },
            main,
        )
        main.post { heard(audio.activeRecordingConfigurations) }
    }

    @MainThread
    private fun heard(configs: List<AudioRecordingConfiguration>) {
        val now = configs.any { !it.isClientSilenced }
        if (now == recording) return
        recording = now
        changed()
    }
}
