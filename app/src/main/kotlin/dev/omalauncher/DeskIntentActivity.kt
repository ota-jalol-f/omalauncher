package dev.omalauncher

import android.app.ActivityOptions
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity

class DeskIntentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val desk = (application as App).runtime.desk
        val here = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.displayId else null
        val options = here?.let { ActivityOptions.makeBasic().setLaunchDisplayId(it).toBundle() }
        desk.pending?.let { runCatching { startActivity(it, options) } }
        desk.pending = null
        finish()
    }
}
