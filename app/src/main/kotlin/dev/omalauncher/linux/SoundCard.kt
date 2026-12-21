package dev.omalauncher.linux

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import dev.omalauncher.audio.SoundStation
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.annotation.WorkerThread
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

object SoundCard {
    private const val DIRECTORY = "snd"

    @Volatile var listening = false
        private set

    @JvmStatic private external fun listen(dir: String): Boolean

    @JvmStatic private external fun nextPlayback(): Long

    @JvmStatic private external fun rate(stream: Long): Int

    @JvmStatic private external fun period(stream: Long): Int

    @JvmStatic private external fun pull(
        stream: Long,
        into: ByteBuffer,
        frames: Int,
        delay: Int,
    ): Int

    @JvmStatic private external fun resumed(
        stream: Long,
        millis: Int,
    ): Boolean

    @JvmStatic private external fun leave(stream: Long)

    @WorkerThread
    @JvmStatic external fun recordingChanged(was: Boolean): Boolean

    @JvmStatic external fun push(
        bytes: ByteArray,
        size: Int,
    )

    fun bindings(runtimeDir: File): Map<String, File> =
        if (listening) mapOf("/dev/$DIRECTORY" to File(runtimeDir, DIRECTORY)).filterValues { it.exists() } else emptyMap()

    @WorkerThread
    @Synchronized
    fun start(runtimeDir: File) {
        if (listening) return
        listening =
            runCatching {
                System.loadLibrary("sounddevice")
                val dir = File(runtimeDir, DIRECTORY)
                dir.mkdirs()
                listen(dir.path)
            }.onFailure { Log.w(TAG, "Linux has no sound card", it) }.getOrDefault(false)
        if (listening) thread(name = "sound-card", isDaemon = true) { while (true) nextPlayback().let { thread(name = "sound-out", isDaemon = true) { serve(it) } } }
    }

    private fun serve(stream: Long) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = rate(stream)
        val track = runCatching { mediaTrack(rate) }.onFailure { Log.w(TAG, "no sound out", it) }.getOrNull()
        try {
            if (track != null) while (resumed(stream, IDLE_MS)) play(stream, track, rate)
        } finally {
            track?.release()
            leave(stream)
        }
    }

    private fun play(
        stream: Long,
        track: AudioTrack,
        rate: Int,
    ) {
        val frames = period(stream).coerceIn(rate / 400, rate / 100)
        val pace = SoundPace(rate, frames)
        val chunk = ByteBuffer.allocateDirect(frames * TRACK_FRAME_BYTES).order(ByteOrder.nativeOrder())
        val heard = Heard(track, rate)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) track.startThresholdInFrames = pace.target
        track.play()
        var written = track.playbackHeadPosition
        val clock = SoundStation.Clock(track, rate)
        val copy = FloatArray(frames * 2)
        while (pull(stream, chunk, frames, heard.behind(written)) > 0) {
            chunk.clear()
            if (SoundStation.wanted) {
                chunk.asFloatBuffer().get(copy)
                SoundStation.add(clock.heardAt(written.toLong() and 0xffffffffL), copy, 0, frames, 2, rate)
            }
            track.write(chunk, chunk.capacity(), AudioTrack.WRITE_BLOCKING)
            chunk.clear()
            written += frames
            val wait = pace.next(System.nanoTime(), track.playbackHeadPosition, track.underrunCount)
            if (wait > 0) LockSupport.parkNanos(wait)
        }
        track.stop()
    }

    private class Heard(
        private val track: AudioTrack,
        private val rate: Int,
    ) {
        private val at = AudioTimestamp()
        private var outside = 0

        private var calls = 0

        fun behind(written: Int): Int {
            val queued = written - track.playbackHeadPosition
            if (calls++ % 20 == 0 && track.getTimestamp(at)) {
                val now = at.framePosition + (System.nanoTime() - at.nanoTime) * rate / 1_000_000_000L
                val all = (written - now.toInt()).coerceIn(0, rate)
                outside = (all - queued).coerceAtLeast(0)
            }
            return queued + outside
        }
    }

    private const val TAG = "sound"
    private const val IDLE_MS = 2000
}

internal const val TRACK_FRAME_BYTES = 8

internal fun mediaTrack(rate: Int): AudioTrack {
    val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
    return AudioTrack
        .Builder()
        .setAudioAttributes(
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        ).setAudioFormat(
            AudioFormat
                .Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
        ).setBufferSizeInBytes(maxOf(least, rate * TRACK_FRAME_BYTES / 4))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
}
