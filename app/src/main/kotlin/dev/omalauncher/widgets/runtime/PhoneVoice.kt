package dev.omalauncher.widgets.runtime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.Locale

@MainThread
class PhoneVoice(
    private val context: Context,
) {
    var headphones by mutableStateOf(false)
        private set

    var speaking by mutableStateOf(false)
        private set

    var words by mutableIntStateOf(0)
        private set

    private val main = Handler(Looper.getMainLooper())

    private val audio = context.getSystemService(AudioManager::class.java)

    private var tts: TextToSpeech? = null

    private var ready = false

    private val waiting = ArrayDeque<Line>()

    private val made = ArrayDeque<File>()

    private var player: MediaPlayer? = null

    private var making: Line? = null

    private var next = 0

    private class Line(
        val id: String,
        val text: String,
        val locale: Locale?,
        val rate: Float,
    ) {
        lateinit var file: File
    }

    init {
        audio?.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = look()

                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = look()
            },
            main,
        )
        look()
    }

    private fun look() {
        headphones = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type in HEADPHONES } == true
    }

    fun speak(
        text: String,
        language: String?,
        rate: Float,
    ) {
        waiting.addLast(Line("phone-${next++}", text, language?.let(Locale::forLanguageTag), rate))
        speaking = true
        start()
        make()
    }

    private val release = Runnable { shutdown() }

    private fun shutdown() {
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun start() {
        main.removeCallbacks(release)
        if (tts != null) return
        tts =
            TextToSpeech(context.applicationContext) { status ->
                main.post {
                    ready = status == TextToSpeech.SUCCESS
                    if (!ready) {
                        Log.w(TAG, "text to speech didn't start: $status")
                        stop()
                        shutdown()
                    } else {
                        make()
                    }
                }
            }.apply {
                setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}

                        override fun onDone(id: String?) = main.post { made(id, true) }.let {}

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) = main.post { made(id, false) }.let {}
                    },
                )
            }
    }

    private fun make() {
        val t = tts ?: return
        if (!ready || making != null) return
        val line = waiting.removeFirstOrNull() ?: return finishIfIdle()
        making = line
        line.locale?.let { t.language = it }
        t.setSpeechRate(line.rate)
        line.file = File(context.cacheDir, "${line.id}.wav")
        if (t.synthesizeToFile(line.text, Bundle(), line.file, line.id) != TextToSpeech.SUCCESS) made(line.id, false)
    }

    private fun made(
        id: String?,
        ok: Boolean,
    ) {
        val line =
            making?.takeIf { it.id == id } ?: run {
                File(context.cacheDir, "$id.wav").delete()
                return
            }
        making = null
        if (ok) made.addLast(line.file) else line.file.delete()
        play()
        make()
    }

    private fun play() {
        if (player != null) return
        val file = made.removeFirstOrNull() ?: return finishIfIdle()
        val p = MediaPlayer()
        player = p
        runCatching {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let(p::setPreferredDevice)
            p.setDataSource(file.path)
            p.setOnCompletionListener { done(p, file) }
            p.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "playing failed: $what/$extra")
                done(p, file)
                true
            }
            p.prepare()
            words++
            p.start()
        }.onFailure {
            Log.w(TAG, "can't play", it)
            done(p, file)
        }
    }

    private fun done(
        p: MediaPlayer,
        file: File,
    ) {
        if (player !== p) return
        p.release()
        player = null
        file.delete()
        play()
    }

    private fun finishIfIdle() {
        if (player == null && making == null && waiting.isEmpty() && made.isEmpty()) idle()
    }

    private fun idle() {
        speaking = false
        main.removeCallbacks(release)
        main.postDelayed(release, ENGINE_KEPT_IDLE_MS)
    }

    fun stop() {
        waiting.clear()
        made.forEach(File::delete)
        made.clear()
        making?.let {
            tts?.stop()
            File(context.cacheDir, "${it.id}.wav").delete()
        }
        making = null
        player?.let {
            runCatching { it.stop() }
            it.release()
        }
        player = null
        idle()
    }

    private companion object {
        const val TAG = "speaker"

        const val ENGINE_KEPT_IDLE_MS = 60_000L

        val HEADPHONES =
            setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_HEARING_AID,
            )
    }
}
