package dev.omalauncher.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

class FullRecording(
    private val heard: (ByteArray, Int) -> Unit,
    private val ended: (String) -> Unit,
) : Thread("full-recording"),
    AutoCloseable {
    @Volatile private var running = true

    override fun run() {
        val problem = runCatching { capture() }.exceptionOrNull() ?: return
        if (!running) return
        Log.w(TAG, "recording ended", problem)
        ended(problem.message ?: problem.toString())
    }

    @SuppressLint("MissingPermission")
    private fun capture() {
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 5 * SAMPLE_BYTES)
        val record = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "the microphone can't be opened" }
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the microphone is busy" }
            val bytes = ByteArray(RATE / CHUNKS_PER_SECOND * SAMPLE_BYTES)
            while (running) {
                val n = record.read(bytes, 0, bytes.size, AudioRecord.READ_BLOCKING)
                check(n > 0) { "the microphone stopped ($n)" }
                heard(bytes, n)
            }
        } finally {
            record.release()
        }
    }

    override fun close() {
        running = false
    }

    companion object {
        const val RATE = 48000
        private const val SAMPLE_BYTES = 2
        private const val CHUNKS_PER_SECOND = 50
        private const val TAG = "FullRecording"
    }
}
