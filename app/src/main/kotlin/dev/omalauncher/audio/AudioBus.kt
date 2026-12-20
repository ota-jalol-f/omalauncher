package dev.omalauncher.audio

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import dev.omalauncher.hearing.Tuning
import java.util.concurrent.CopyOnWriteArrayList

class AudioBus(
    private val context: Context,
) {
    fun interface Listener {
        @WorkerThread
        fun heard(frame: FloatArray)
    }

    private class Entry(
        val listener: Listener,
        val failed: (String) -> Unit,
        val talk: Boolean,
        val speech: Boolean,
    )

    private val main = Handler(Looper.getMainLooper())

    private val entries = CopyOnWriteArrayList<Entry>()

    private var reader: Reader? = null

    private var last: Thread? = null

    val hearingSpeech: Boolean get() = entries.any { it.speech }

    @Volatile
    var echoCancelled = false
        private set

    val available: Boolean get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    @MainThread
    fun listen(
        listener: Listener,
        talk: Boolean = false,
        speech: Boolean = false,
        failed: (String) -> Unit,
    ): AutoCloseable {
        val entry = Entry(listener, failed, talk, speech)
        entries += entry
        reopen()
        keep()
        return AutoCloseable { if (Looper.myLooper() == Looper.getMainLooper()) leave(entry) else main.post { leave(entry) } }
    }

    @MainThread
    fun record(
        heard: (ByteArray, Int) -> Unit,
        failed: (String) -> Unit,
    ): AutoCloseable? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        lateinit var recording: FullRecording
        recording =
            FullRecording(heard) { problem ->
                main.post {
                    if (!full.remove(recording)) return@post
                    keep()
                    failed(problem)
                }
            }
        full += recording
        keep()
        recording.start()
        return AutoCloseable {
            recording.close()
            if (full.remove(recording)) keep()
        }
    }

    private val full = mutableSetOf<FullRecording>()

    @MainThread
    private fun leave(entry: Entry) {
        if (!entries.remove(entry)) return
        reopen()
        keep()
    }

    @MainThread
    private fun reopen() {
        val talk = entries.any { it.talk }
        val current = reader
        if (entries.isNotEmpty() && current?.talk == talk) return
        current?.running = false
        val asked = SystemClock.elapsedRealtime()
        reader = if (entries.isEmpty()) null else Reader(last, talk, asked).also { last = it }.also { it.start() }
    }

    private var kept = false

    @Volatile private var replaying: FloatArray? = null

    @Volatile private var replayed = 0

    fun replay(samples: FloatArray) {
        replayed = 0
        replaying = samples
    }

    @MainThread
    fun keep() {
        val want = (entries.isNotEmpty() || full.isNotEmpty()) && (kept || inForeground())
        if (want == kept) return
        kept = want
        MicService.set(context, want)
    }

    private fun inForeground() = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    @MainThread
    private fun broke(
        reader: Reader,
        message: String,
    ) {
        if (this.reader !== reader) return
        this.reader = null
        val gone = entries.toList()
        entries.clear()
        keep()
        gone.forEach { it.failed(message) }
    }

    private inner class Reader(
        private val previous: Thread?,
        val talk: Boolean,
        private val asked: Long,
    ) : Thread("audio-bus") {
        @Volatile var running = true

        override fun run() {
            previous?.join()
            val problem = runCatching { capture() }.exceptionOrNull()
            if (problem != null && running) {
                Log.w(TAG, "microphone", problem)
                val message = problem.message ?: problem.toString()
                main.post { broke(this, message) }
            }
        }

        private fun capture() {
            check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "no microphone permission" }
            val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT), RATE * 4)
            val raw = context.getSystemService(android.media.AudioManager::class.java).getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            val source =
                when {
                    talk -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    Tuning.MIC_SOURCE.int == 1 -> MediaRecorder.AudioSource.CAMCORDER
                    Tuning.MIC_SOURCE.int == 2 -> MediaRecorder.AudioSource.MIC
                    Tuning.MIC_SOURCE.int == 3 && raw -> MediaRecorder.AudioSource.UNPROCESSED
                    else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                }
            val first = AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, size)
            val record =
                if (first.state == AudioRecord.STATE_INITIALIZED || talk || source == MediaRecorder.AudioSource.VOICE_RECOGNITION) {
                    first
                } else {
                    first.release()
                    Log.w(TAG, "source $source doesn't open, listening with voice recognition")
                    AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, size)
                }
            val echo = if (talk && AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true } else null
            try {
                check(record.state == AudioRecord.STATE_INITIALIZED) { "the microphone can't be opened" }
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the microphone is busy" }
                echoCancelled = echo?.enabled == true
                val took = SystemClock.elapsedRealtime() - asked
                Log.i(TAG, (if (talk) "open for talking, echo canceller ${if (echo?.enabled == true) "on" else "missing"}" else "open for listening, source $source") + " in ${took}ms")
                while (running) {
                    val frame = FloatArray(FRAME)
                    val n = record.read(frame, 0, FRAME, AudioRecord.READ_BLOCKING)
                    check(n > 0) { "the microphone stopped ($n)" }
                    val gain = Tuning.MIC_GAIN.value
                    if (gain != 1f) for (i in 0 until n) frame[i] = (frame[i] * gain).coerceIn(-1f, 1f)
                    val heard = if (n == FRAME) frame else frame.copyOf(n)
                    val recording = replaying
                    if (recording != null) {
                        val at = replayed
                        for (i in heard.indices) heard[i] = recording.getOrElse(at + i) { 0f }
                        replayed = at + heard.size
                        if (replayed >= recording.size) replaying = null
                    }
                    for (e in entries) e.listener.heard(heard)
                }
            } finally {
                echo?.release()
                record.release()
                Log.i(TAG, "closed")
            }
        }
    }

    companion object {
        const val RATE = 16000

        const val FRAME = 512

        private const val TAG = "AudioBus"
    }
}
