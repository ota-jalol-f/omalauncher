package dev.omalauncher.ui.desk

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.omalauncher.R
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.system.hasPermission
import dev.omalauncher.ui.desk.chrome.DeskStyle
import kotlin.math.abs
import kotlin.math.log10

@SuppressLint("ViewConstructor")
class MicrophoneCheck(
    private val screen: DeskScreen,
    private val button: (String, () -> Unit) -> TextView,
) : LinearLayout(screen.context) {
    private enum class Stage { IDLE, LISTENING, PLAYING }

    private val style = screen.style
    private val bus = screen.host.runtime.mic
    private val main = Handler(Looper.getMainLooper())
    private val samples = FloatArray(AudioBus.RATE * SECONDS)
    private var filled = 0
    private var stage = Stage.IDLE
    private var listening: AutoCloseable? = null
    private var track: AudioTrack? = null
    private val meter = Meter(context, style)
    private val from = style.text("", 11.5f, style.textDim)
    private val act = button(context.getString(R.string.desk_mic_check)) { if (stage == Stage.IDLE) start() else stop() }

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        val line = LinearLayout(context)
        line.gravity = Gravity.CENTER_VERTICAL
        line.addView(meter, LayoutParams(style.dp(METER_WIDTH), style.dp(8)).apply { rightMargin = style.dp(12) })
        line.addView(act, LayoutParams(LayoutParams.WRAP_CONTENT, style.dp(30)))
        addView(line, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        from.visibility = View.GONE
        addView(from, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(4) })
    }

    private fun start() {
        if (!context.hasPermission(Manifest.permission.RECORD_AUDIO)) {
            if (screen.host.activity?.askMicrophone { if (isAttachedToWindow && it) start() } == true) screen.showNotice(context.getString(R.string.desk_mic_allow))
            return
        }
        filled = 0
        show(Stage.LISTENING)
        listening =
            bus.listen({ frame -> heard(frame) }) { _ ->
                listening = null
                screen.showNotice(context.getString(R.string.desk_mic_failed))
                stop()
            }
    }

    private fun heard(frame: FloatArray) {
        val n = minOf(frame.size, samples.size - filled)
        frame.copyInto(samples, filled, 0, n)
        filled += n
        val level = level(frame, frame.size)
        val full = filled >= samples.size
        main.post {
            if (stage != Stage.LISTENING) return@post
            meter.level = level
            screen.host.sound.heardFrom()?.let { name ->
                from.text = name
                from.visibility = View.VISIBLE
            }
            if (full) play()
        }
    }

    private fun play() {
        listening?.close()
        listening = null
        show(Stage.PLAYING)
        val player =
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(AudioBus.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * Float.SIZE_BYTES)
                .build()
        track = player
        player.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
        player.play()
        follow(player)
    }

    private fun follow(player: AudioTrack) {
        if (track !== player) return
        val at = player.playbackHeadPosition
        if (at >= samples.size) return stop()
        val frame = samples.copyOfRange(at, minOf(at + AudioBus.FRAME, samples.size))
        meter.level = level(frame, frame.size)
        main.postDelayed({ follow(player) }, FRAME_MS)
    }

    private fun stop() {
        listening?.close()
        listening = null
        track?.release()
        track = null
        meter.level = 0f
        show(Stage.IDLE)
    }

    private fun show(stage: Stage) {
        this.stage = stage
        act.setText(
            when (stage) {
                Stage.IDLE -> R.string.desk_mic_check
                Stage.LISTENING -> R.string.desk_mic_speak
                Stage.PLAYING -> R.string.desk_mic_listen
            },
        )
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private class Meter(
        context: Context,
        private val style: DeskStyle,
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        var level = 0f
            set(value) {
                field = if (value > field) value else maxOf(value, field - FALL)
                if (value == 0f) field = 0f
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.color = TRACK
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            if (level <= 0f) return
            paint.color = style.accent
            canvas.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * level), height.toFloat(), r, r, paint)
        }
    }

    companion object {
        private const val SECONDS = 4
        private const val METER_WIDTH = 160
        private const val FRAME_MS = 32L
        private const val FALL = 0.06f
        private const val QUIET_DB = -60f
        private const val TRACK = 0x22FFFFFF

        fun level(
            frame: FloatArray,
            n: Int,
        ): Float {
            var peak = 0f
            for (i in 0 until n) peak = maxOf(peak, abs(frame[i]))
            if (peak <= 0f) return 0f
            return (1f - 20f * log10(peak) / QUIET_DB).coerceIn(0f, 1f)
        }
    }
}
