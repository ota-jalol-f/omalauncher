package dev.omalauncher

import android.os.Bundle
import androidx.activity.ComponentActivity

class DeskIntentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val desk = (application as App).runtime.desk
        desk.pending?.let { runCatching { startActivity(it) } }
        desk.pending = null
        finish()
    }
}
