package dev.omalauncher.linux

import dev.omalauncher.audio.FullRecording
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

private const val TAG = "audio"
private const val RATE = 48000
private const val FRAME_BYTES = 8

/** PulseAudio's module-pipe-sink renders PIPE_BUF bytes at a time, each time the pipe has room for them. */
private const val CHUNK_BYTES = 4096
private const val CHUNK_FRAMES = CHUNK_BYTES / FRAME_BYTES
private const val F_SETPIPE_SZ = 1031

private const val MAX_BACKOFF_MS = 60_000L

/**
 * Plays guest audio: PulseAudio in the guest renders into a FIFO in the shared
 * runtime dir (module-pipe-sink) and we copy that stream into an AudioTrack.
 */
class AudioBridge(
    private val proot: Proot,
) {
    private val fifo = File(proot.runtimeDir, "audio.fifo")
    private val runtimeDir = Proot.GUEST_RUNTIME_DIR

    private val config =
        """
        load-module module-native-protocol-unix auth-anonymous=1 socket=$runtimeDir/pulse/native
        load-module module-pipe-sink file=$runtimeDir/${fifo.name} format=float32le rate=$RATE channels=2 sink_name=android sink_properties=device.description=Android
        load-module module-suspend-on-idle timeout=1
        set-default-sink android
        load-module module-pipe-source file=$runtimeDir/${MicBridge.FIFO} format=s16le rate=${FullRecording.RATE} channels=1 source_name=${MicBridge.SOURCE} source_properties=device.description=Microphone
        set-default-source ${MicBridge.SOURCE}
        """.trimIndent() + "\n"

    private val daemon =
        """
        default-sample-format = float32le
        default-sample-rate = $RATE
        resample-method = speex-float-5
        high-priority = yes
        nice-level = -16
        """.trimIndent() + "\n"

    private val lock = Object()
    private var playing = false

    @Volatile
    private var lastData = 0L

    private val track by lazy {
        val minBuffer = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        AudioTrack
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
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            ).setBufferSizeInBytes(maxOf(minBuffer, RATE * FRAME_BYTES / 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private var running = false
    private val runLock = Object()
    private var started = false

    fun start() {
        synchronized(runLock) {
            running = true
            runLock.notify()
        }
        if (started) return
        started = true
        proot.hostFile("/tmp/pulse.pa").writeText(config)
        proot.hostFile("/tmp/pulse.conf").writeText(daemon)
        File(proot.runtimeDir, "pulse").mkdirs()
        thread(name = "pulseaudio", isDaemon = true) { superviseDaemon() }
        thread(name = "audio-bridge", isDaemon = true) { pump() }
        thread(name = "audio-idle", isDaemon = true) { pauseWhenIdle() }
    }

    fun stop() = synchronized(runLock) { running = false }

    /** Keeps PulseAudio running; it runs as the (fake) root under proot, which it warns about harmlessly. */
    private fun superviseDaemon() {
        var backoff = 1000L
        while (true) {
            synchronized(runLock) { while (!running) runLock.wait() }
            val started = SystemClock.elapsedRealtime()
            val code =
                runCatching {
                    proot.run("PULSE_CONFIG=/tmp/pulse.conf exec pulseaudio -n -F /tmp/pulse.pa --daemonize=no --use-pid-file=no --exit-idle-time=-1 --disable-shm=yes") {
                        Log.i(TAG, "[pulseaudio] $it")
                    }
                }.getOrElse { -1 }
            if (SystemClock.elapsedRealtime() - started > MAX_BACKOFF_MS) backoff = 1000L
            Log.w(TAG, "pulseaudio exited $code; restarting in ${backoff / 1000} s")
            Thread.sleep(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    /** Copies the sink's FIFO into the track; PulseAudio (re)creates the FIFO when it loads the sink. */
    private fun pump() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val chunk = ByteBuffer.allocateDirect(CHUNK_BYTES)
        while (true) {
            if (!fifo.exists()) {
                Thread.sleep(500)
                continue
            }
            try {
                // Opening a FIFO for reading blocks until PulseAudio opens it for writing.
                FileInputStream(fifo).use { input ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Os.fcntlInt(input.fd, F_SETPIPE_SZ, 2 * CHUNK_BYTES)
                    play(input.fd, chunk)
                }
            } catch (e: Exception) {
                Log.w(TAG, "audio pipe failed", e)
                Thread.sleep(1000)
            }
        }
    }

    private fun play(
        pipe: FileDescriptor,
        chunk: ByteBuffer,
    ) {
        val pace = SoundPace(RATE, CHUNK_FRAMES)
        while (true) {
            chunk.clear()
            while (chunk.hasRemaining()) if (Os.read(pipe, chunk) <= 0) return
            chunk.flip()
            lastData = SystemClock.uptimeMillis()
            synchronized(lock) {
                if (!playing) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) track.startThresholdInFrames = pace.target
                    track.play()
                    playing = true
                    lock.notify()
                }
            }
            track.write(chunk, CHUNK_BYTES, AudioTrack.WRITE_BLOCKING)
            val wait = pace.next(System.nanoTime(), track.playbackHeadPosition, track.underrunCount)
            if (wait > 0) LockSupport.parkNanos(wait)
        }
    }

    private fun pauseWhenIdle() {
        while (true) {
            synchronized(lock) { while (!playing) lock.wait() }
            Thread.sleep(500)
            synchronized(lock) {
                if (playing && SystemClock.uptimeMillis() - lastData > 1000) {
                    track.pause()
                    playing = false
                }
            }
        }
    }
}
