package org.lyaaz.fuckshare

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lyaaz.fuckshare.utils.AppUtils
import timber.log.Timber

class ShareAsyncActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransition()
        if (savedInstanceState != null) {
            finish()
            return
        }

        val token = intent.getStringExtra(EXTRA_TOKEN)
        val task = token?.let { HandleShareActivity.takePendingTask(it) }
        if (task == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { task.future.get() }
                    .onFailure { Timber.e(it, "Failed to complete async share") }
                    .getOrNull()
            }
            if (result != null) {
                HandleShareActivity.completeShare(this@ShareAsyncActivity, task.settings, result)
            } else {
                setResult(RESULT_CANCELED)
            }
            finish()
        }
    }

    override fun finish() {
        AppUtils.scheduleClearCacheWorker(applicationContext)
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun disableTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val EXTRA_TOKEN = "share_token"
    }
}
