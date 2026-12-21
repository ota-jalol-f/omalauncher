package dev.omalauncher.linux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

class BatteryFiles(
    private val context: Context,
    sysDir: File,
) {
    private val dir = File(sysDir, "class/power_supply")
    private val manager = context.getSystemService(BatteryManager::class.java)
    private val worker = Executors.newSingleThreadExecutor()
    private var listening = false
    private val written = HashMap<String, String>()

    private val changes =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = worker.execute { runCatching { write(read(intent)) }.onFailure { Log.w("battery", "not written", it) } }
        }

    fun start() {
        if (listening) return
        listening = true
        context.registerReceiver(changes, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    private fun read(intent: Intent): Battery {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return Battery(
            percent = if (level < 0 || scale <= 0) 0 else level * 100 / scale,
            status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            millivolts = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0),
            temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0),
            technology = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty(),
            microamps = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            charge = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
        )
    }

    private fun write(battery: Battery) {
        for ((path, text) in battery.files()) {
            if (written[path] == text) continue
            val file = File(dir, path)
            file.parentFile?.mkdirs()
            file.writeText("$text\n")
            written[path] = text
        }
    }
}

internal class Battery(
    private val percent: Int,
    private val status: Int,
    private val plugged: Boolean,
    private val millivolts: Int,
    private val temperature: Int,
    private val technology: String,
    private val microamps: Int,
    private val charge: Int,
) {
    fun files(): Map<String, String> {
        val battery =
            buildMap {
                put("type", "Battery")
                put("scope", "System")
                put("present", "1")
                put("status", name())
                put("capacity", percent.toString())
                put("capacity_level", if (status == BatteryManager.BATTERY_STATUS_FULL) "Full" else if (percent <= LOW) "Low" else "Normal")
                put("technology", technology.ifEmpty { "Li-ion" })
                put("voltage_now", (millivolts * 1000L).toString())
                put("temp", temperature.toString())
                if (microamps != Int.MIN_VALUE) put("current_now", kotlin.math.abs(microamps.toLong()).toString())
                if (charge > 0 && percent > 0) {
                    val full = charge * 100L / percent
                    put("charge_now", charge.toString())
                    put("charge_full", full.toString())
                    put("charge_full_design", full.toString())
                }
            }
        val mains = mapOf("type" to "Mains", "online" to if (plugged) "1" else "0")
        return (named("BAT0", battery) + named("ACAD", mains))
    }

    private fun named(
        supply: String,
        values: Map<String, String>,
    ) = values.mapKeys { "$supply/${it.key}" } +
        ("$supply/uevent" to (listOf("POWER_SUPPLY_NAME=$supply") + values.map { (key, value) -> "POWER_SUPPLY_${key.uppercase()}=$value" }).joinToString("\n"))

    private fun name() =
        when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            else -> "Unknown"
        }

    private companion object {
        const val LOW = 15
    }
}
