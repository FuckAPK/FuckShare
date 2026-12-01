package org.lyaaz.fuckshare

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.lyaaz.fuckshare.utils.AppUtils
import org.lyaaz.fuckshare.utils.AppUtils.disableCloseTransition
import org.lyaaz.fuckshare.utils.AppUtils.disableTransitions
import timber.log.Timber

class ShareAsyncActivity : ComponentActivity() {
    private var activeTask: HandleShareActivity.PendingShareTask? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()

        val token = intent.getStringExtra(EXTRA_TOKEN)
        if (savedInstanceState != null) {
            if (token != null) {
                HandleShareActivity.cancelPendingTask(token)
            }
            finish()
            return
        }

        val task = token?.let { HandleShareActivity.takePendingTask(it) }
        if (task == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        activeTask = task

        lifecycleScope.launch {
            val result = try {
                task.deferred.await()
            } catch (e: CancellationException) {
                if (!isActive) throw e
                Timber.d(e, "Async share cancelled")
                null
            } catch (e: Exception) {
                Timber.e(e, "Failed to complete async share")
                null
            }
            activeTask = null
            if (result != null) {
                HandleShareActivity.completeShare(this@ShareAsyncActivity, task.settings, result)
            } else {
                setResult(RESULT_CANCELED)
            }
            finish()
        }
    }

    override fun onDestroy() {
        activeTask?.deferred?.cancel()
        activeTask = null
        super.onDestroy()
    }

    override fun finish() {
        AppUtils.scheduleClearCacheWorker(applicationContext)
        super.finish()
        disableCloseTransition()
    }

    companion object {
        const val EXTRA_TOKEN = "share_token"
    }
}
