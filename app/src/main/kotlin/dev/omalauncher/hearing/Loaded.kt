package dev.omalauncher.hearing

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread

internal object Loaded {
    private const val UNLOAD_MS = 2 * 60 * 1000L

    private const val UNLOAD_HIDDEN_MS = 10 * 1000L

    @Volatile
    private var hidden = false

    private val freeing = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "models-free").apply { isDaemon = true } }

    private class Slot {
        var value: Any? = null

        var free: (() -> Unit)? = null

        var users = 0
    }

    private val slots = HashMap<String, Slot>()

    private val main = Handler(Looper.getMainLooper())

    @WorkerThread
    fun <T : Any> acquire(
        id: String,
        load: () -> T,
        free: (T) -> Unit,
    ): T {
        val slot =
            synchronized(this) {
                hidden = false
                main.removeCallbacksAndMessages(id)
                slots.getOrPut(id, ::Slot).also { it.users++ }
            }
        synchronized(slot) {
            slot.value?.let {
                @Suppress("UNCHECKED_CAST")
                return it as T
            }
            try {
                val t = SystemClock.elapsedRealtime()
                val value = load()
                Log.i("hearing", "$id loaded in ${SystemClock.elapsedRealtime() - t}ms")
                slot.value = value
                slot.free = { free(value) }
                return value
            } catch (e: Throwable) {
                synchronized(this) {
                    if (--slot.users == 0 && slots[id] === slot) slots.remove(id)
                }
                throw e
            }
        }
    }

    fun release(id: String) {
        synchronized(this) {
            val s = slots[id] ?: return
            if (--s.users > 0) return
            main.postDelayed({ unload(id) }, id, if (hidden) UNLOAD_HIDDEN_MS else UNLOAD_MS)
        }
    }

    fun trim() {
        val idle = synchronized(this) { slots.filterValues { it.users == 0 }.keys.toList() }
        idle.forEach(::unload)
    }

    fun hide() {
        hidden = true
        trim()
    }

    private fun unload(id: String) {
        val s =
            synchronized(this) {
                val s = slots[id] ?: return
                if (s.users > 0) return
                main.removeCallbacksAndMessages(id)
                slots.remove(id)
                s
            }
        freeing.execute {
            synchronized(s) {
                s.free?.invoke()
                s.free = null
                s.value = null
            }
            Log.i("hearing", "$id unloaded")
        }
    }
}
