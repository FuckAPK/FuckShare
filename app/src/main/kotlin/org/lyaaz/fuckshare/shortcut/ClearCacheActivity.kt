package org.lyaaz.fuckshare.shortcut

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import org.lyaaz.fuckshare.R
import org.lyaaz.fuckshare.utils.AppUtils
import timber.log.Timber

class ClearCacheActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val files = AppUtils.listCacheEntries(this)
        val message = if (files.isEmpty()) {
            Timber.d("No cache")
            getString(R.string.clear_cache_empty)
        } else {
            val status = AppUtils.clearCache(this, 0)
            Timber.d("Cache cleared with result: $status")
            if (status) {
                getString(R.string.clear_cache_success)
            } else {
                getString(R.string.clear_cache_failed)
            }
        }
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
