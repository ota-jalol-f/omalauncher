package dev.omalauncher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsService
import androidx.core.net.toUri

class AuthTabActivity : ComponentActivity() {
    private val runtime get() = (application as App).runtime

    private var scheme: String? = null

    private val authTab =
        AuthTabIntent.registerActivityResultLauncher(this) { result ->
            result.resultUri?.takeIf { result.resultCode == AuthTabIntent.RESULT_OK && it.scheme?.lowercase() == scheme }?.let(runtime::linkReturned)
            finishAndRemoveTask()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scheme = savedInstanceState?.getString(SCHEME)
        if (savedInstanceState != null) return
        val link = runtime.returningLink
        val browser = browser(this)
        if (link == null || browser == null) return finishAndRemoveTask()
        scheme = link.scheme
        val tab = AuthTabIntent.Builder().build()
        tab.intent.setPackage(browser)
        runCatching { tab.launch(authTab, link.url.toUri(), link.scheme) }.onFailure { finishAndRemoveTask() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SCHEME, scheme)
    }

    companion object {
        private const val SCHEME = "scheme"

        fun browser(context: Context): String? {
            val preferred = CustomTabsClient.getPackageName(context, null)
            val others = context.packageManager.queryIntentServices(Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION), 0).map { it.serviceInfo.packageName }
            return (listOfNotNull(preferred) + others).distinct().firstOrNull { CustomTabsClient.isAuthTabSupported(context, it) }
        }
    }
}
