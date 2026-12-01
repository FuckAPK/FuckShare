package org.lyaaz.fuckshare

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.lyaaz.fuckshare.utils.AppUtils
import org.lyaaz.fuckshare.utils.AppUtils.disableCloseTransition
import org.lyaaz.fuckshare.utils.AppUtils.disableTransitions
import org.lyaaz.fuckshare.utils.FileUtils
import org.lyaaz.fuckshare.utils.IntentUtils
import timber.log.Timber

class ContentProxyActivity : ComponentActivity() {

    private lateinit var settings: Settings

    private val resultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            pickerResult(it.resultCode, it.data)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()

        val appContext = applicationContext
        val prefs = AppUtils.getPrefs(appContext)
        settings = Settings.getInstance(prefs)

        if (savedInstanceState == null) {
            if (settings.toastTimeMS > 0) {
                val applicationName = applicationInfo.loadLabel(packageManager).toString()
                AppUtils.showToast(appContext, applicationName, settings.toastTimeMS)
            }

            resultLauncher.launch(setupChooserIntent())
        }
    }

    override fun finish() {
        AppUtils.scheduleClearCacheWorker(applicationContext)
        super.finish()
        disableCloseTransition()
    }

    fun pickerResult(resultCode: Int, data: Intent?) {
        Timber.d("data: $data")
        if (resultCode != RESULT_OK || data == null) {
            Timber.i("Result Code: $resultCode, data: $data")
            setResult(resultCode)
            finish()
            return
        }

        val dataUri = data.data
        val clipUris = data.clipData?.let { clipData ->
            (0 until clipData.itemCount)
                .mapNotNull { clipData.getItemAt(it).uri }
        }.orEmpty()
        val uniqueUris = buildList {
            if (dataUri != null) add(dataUri)
            addAll(clipUris)
        }.distinct()

        val appContext = applicationContext
        lifecycleScope.launch {
            val refreshedByOrigin = withContext(Dispatchers.IO) {
                uniqueUris.map { uri ->
                    async {
                        FileUtils.processingSemaphore.withPermit {
                            val coroutineContext = currentCoroutineContext()
                            uri to FileUtils.refreshUri(appContext, settings, uri) {
                                !coroutineContext.isActive
                            }?.first
                        }
                    }
                }.awaitAll().toMap()
            }

            val resultIntent = Intent()
            val failedCount = uniqueUris.count { refreshedByOrigin[it] == null }
            if (failedCount > 0) {
                Timber.e("Failed to process $failedCount of ${uniqueUris.size}")
                AppUtils.showToast(
                    appContext,
                    resources.getString(R.string.fail_to_process).format(failedCount, uniqueUris.size),
                    settings.toastTimeMS
                )
            }

            if (dataUri != null) {
                refreshedByOrigin[dataUri]?.let {
                    resultIntent.data = it
                } ?: run {
                    Timber.e("Failed to process $dataUri")
                }
            } else {
                Timber.i("data empty")
            }

            data.clipData?.let { clipData ->
                val resultItems = clipUris.mapNotNull { refreshedByOrigin[it]?.let(ClipData::Item) }
                if (resultItems.isNotEmpty()) {
                    val resultClipData = ClipData(clipData.description, resultItems[0])
                    resultItems.drop(1).forEach { resultClipData.addItem(it) }
                    resultIntent.clipData = resultClipData
                } else {
                    Timber.w("result uris is empty")
                }
            } ?: run {
                Timber.i("clipdata empty")
            }

            if (resultIntent.data == null && resultIntent.clipData == null) {
                setResult(RESULT_CANCELED)
                Timber.w("result empty, cancelled")
            } else {
                resultIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setResult(RESULT_OK, resultIntent)
                Timber.d("result intent: $resultIntent")
            }
            finish()
        }
    }

    private fun setupChooserIntent(): Intent {
        Timber.d("origin intent: $intent")
        val pickIntent = cloneIntent(intent)

        Timber.d("new intent: $pickIntent")
        val chooserIntent = Intent.createChooser(pickIntent, resources.getString(R.string.app_name))
            .putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                listOf(ComponentName(this, this::class.java)).toTypedArray()
            )

        setOf(Intent.EXTRA_INITIAL_INTENTS, Intent.EXTRA_ALTERNATE_INTENTS).forEach {
            IntentUtils.restoreArrayExtras<Intent>(
                intent,
                chooserIntent,
                it
            )
        }

        return chooserIntent
    }

    private fun cloneIntent(intent: Intent): Intent {
        return Intent().apply {
            action = intent.action
            setDataAndType(intent.data, intent.type)
            intent.categories?.forEach { addCategory(it) }
            clipData = intent.clipData

            if (intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            if (intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)) {
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.let {
                putExtra(Intent.EXTRA_MIME_TYPES, it)
            }
        }
    }
}
