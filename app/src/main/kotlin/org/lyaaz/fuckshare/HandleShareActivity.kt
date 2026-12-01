package org.lyaaz.fuckshare

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.service.chooser.ChooserAction
import androidx.core.app.ShareCompat.IntentBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.lyaaz.fuckshare.filetype.AudioType
import org.lyaaz.fuckshare.filetype.FileType
import org.lyaaz.fuckshare.filetype.ImageType
import org.lyaaz.fuckshare.filetype.VideoType
import org.lyaaz.fuckshare.utils.AppUtils
import org.lyaaz.fuckshare.utils.FileUtils
import org.lyaaz.fuckshare.utils.IntentUtils
import org.lyaaz.fuckshare.utils.QrCodeUtils
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class HandleShareActivity : Activity() {
    private var handedOff = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appContext = applicationContext
        val prefs = AppUtils.getPrefs(appContext)
        val settings = Settings.getInstance(prefs)

        if (settings.toastTimeMS > 0) {
            val applicationName = applicationInfo.loadLabel(packageManager).toString()
            AppUtils.showToast(appContext, applicationName, settings.toastTimeMS)
        }

        val incomingIntent = Intent(intent)
        val uris = IntentUtils.getUrisFromIntent(incomingIntent)
        val deferred = shareScope.async {
            prepareShare(appContext, incomingIntent, settings)
        }

        try {
            // Fast path: finish inside Theme.NoDisplay so normal shares never create a window or flash.
            val result = runBlocking {
                withTimeoutOrNull(FAST_PATH_TIMEOUT_MS) {
                    deferred.await()
                }
            }
            if (result != null) {
                completeShare(this, settings, result)
            } else {
                // Slow path (e.g. video-to-GIF or large batches): hand off to a transparent Activity to avoid ANR.
                val token = UUID.randomUUID().toString()
                pendingTasks[token] = PendingShareTask(deferred, settings)
                val handoffIntent = Intent(this, ShareAsyncActivity::class.java).apply {
                    putExtra(ShareAsyncActivity.EXTRA_TOKEN, token)
                    if (callingActivity != null) {
                        addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
                    }
                    if (uris.isNotEmpty()) {
                        val clip = ClipData.newRawUri("share", uris[0])
                        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                        clipData = clip
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                try {
                    startActivity(handoffIntent)
                    handedOff = true
                } catch (e: Exception) {
                    pendingTasks.remove(token)?.deferred?.cancel()
                    Timber.e(e, "Failed to hand off slow share")
                    setResult(RESULT_CANCELED)
                }
            }
        } catch (e: CancellationException) {
            Timber.d(e, "Share cancelled")
            setResult(RESULT_CANCELED)
        } catch (e: Exception) {
            Timber.e(e, "Failed to prepare share")
            setResult(RESULT_CANCELED)
        }
        finish()
    }

    override fun finish() {
        if (!handedOff) {
            AppUtils.scheduleClearCacheWorker(applicationContext)
        }
        super.finish()
    }

    internal data class ShareResult(
        val chooserIntent: Intent?,
        val failedCount: Int,
        val totalUris: Int
    )

    internal data class PendingShareTask(
        val deferred: Deferred<ShareResult>,
        val settings: Settings
    )

    companion object {
        private const val MAX_CHOOSER_CUSTOM_ACTIONS = 5
        private const val FAST_PATH_TIMEOUT_MS = 400L

        private val shareScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingTasks = ConcurrentHashMap<String, PendingShareTask>()

        internal fun takePendingTask(token: String): PendingShareTask? = pendingTasks.remove(token)

        internal fun cancelPendingTask(token: String) {
            pendingTasks.remove(token)?.deferred?.cancel()
        }

        internal fun completeShare(activity: Activity, settings: Settings, result: ShareResult) {
            if (result.failedCount > 0) {
                AppUtils.showToast(
                    activity.applicationContext,
                    activity.resources.getString(R.string.fail_to_process)
                        .format(result.failedCount, result.totalUris),
                    settings.toastTimeMS
                )
            }
            val chooserIntent = result.chooserIntent
            if (chooserIntent == null) {
                activity.setResult(RESULT_CANCELED)
            } else {
                activity.setResult(RESULT_OK)
                activity.startActivity(chooserIntent)
            }
        }

        private suspend fun prepareShare(
            context: Context,
            incomingIntent: Intent,
            settings: Settings
        ): ShareResult = coroutineScope {
            val uris = IntentUtils.getUrisFromIntent(incomingIntent)
            val text = incomingIntent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            val subject = incomingIntent.getStringExtra(Intent.EXTRA_SUBJECT)
            val title = incomingIntent.getCharSequenceExtra(Intent.EXTRA_TITLE)
            val htmlText = incomingIntent.getStringExtra(Intent.EXTRA_HTML_TEXT)
            val initialType = incomingIntent.type
                ?: uris.singleOrNull()?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }
            val ib = IntentBuilder(context).apply {
                setType(initialType)
                text?.let { setText(it) }
                subject?.let { setSubject(it) }
                htmlText?.let { setHtmlText(it) }
            }

            val rawProcessed = uris.map { uri ->
                async {
                    FileUtils.processingSemaphore.withPermit {
                        val coroutineContext = currentCoroutineContext()
                        FileUtils.refreshUri(context, settings, uri) { !coroutineContext.isActive }
                    }
                }
            }.awaitAll()

            val failedCount = rawProcessed.count { it == null }
            if (failedCount > 0) {
                Timber.e("Failed to process $failedCount of ${uris.size}")
            }
            val processedUris = rawProcessed.filterNotNull()

            if (processedUris.isEmpty() && text == null && htmlText == null && subject == null) {
                Timber.w("Nothing left to share after processing ${uris.size} URIs")
                return@coroutineScope ShareResult(null, failedCount, uris.size)
            }

            val resolvedType = retrieveType(processedUris)
                ?: if (processedUris.isNotEmpty() && initialType == null) "*/*" else null
            resolvedType?.let { type ->
                Timber.i("type retrieved: $type")
                ib.setType(type)
            }
            processedUris.forEach {
                ib.addStream(it.first)
            }
            title?.let { ib.intent.putExtra(Intent.EXTRA_TITLE, it) }

            val chooserIntent = setupChooser(context, incomingIntent, settings, ib)
            Timber.d("chooser intent: $chooserIntent")
            ShareResult(chooserIntent, failedCount, uris.size)
        }

        fun retrieveType(pairs: List<Pair<Uri, FileType>>): String? {
            if (pairs.isEmpty()) {
                return null
            }
            val allSameType = pairs.map { it.second.javaClass }
                .all { it == pairs[0].second.javaClass }
            if (allSameType) {
                return when (pairs[0].second) {
                    is ImageType -> "image/*"
                    is VideoType -> "video/*"
                    is AudioType -> "audio/*"
                    else -> null
                }
            }
            return "*/*"
        }

        private fun setupChooser(
            context: Context,
            incomingIntent: Intent,
            settings: Settings,
            ib: IntentBuilder
        ): Intent {
            val chooserIntent = ib.setChooserTitle(R.string.app_name).createChooserIntent()
            val excludedComponents = mutableListOf<ComponentName>()
            excludedComponents.add(ComponentName(context, HandleShareActivity::class.java))
            if (settings.enableManageTargets) {
                settings.excludedTargets.forEach {
                    ComponentName.unflattenFromString(it)?.let { componentName ->
                        excludedComponents.add(componentName)
                    }
                }
            }
            chooserIntent.putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                excludedComponents.toTypedArray()
            )
            setOf(Intent.EXTRA_INITIAL_INTENTS, Intent.EXTRA_ALTERNATE_INTENTS).forEach {
                IntentUtils.restoreArrayExtras<Intent>(
                    incomingIntent,
                    chooserIntent,
                    it
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val chooserActions = mutableListOf<ChooserAction>()
                // Restore original chooser custom actions directly from incoming intent
                IntentUtils.getParcelableArrayExtra<ChooserAction>(
                    incomingIntent,
                    "${Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS}${IntentUtils.EXTRAS_KEY_SUFFIX}"
                )?.let { chooserActions.addAll(it) }

                // Add QR code to text action
                if (settings.enableQRCodeToTextAction) {
                    val uris = IntentUtils.getUrisFromIntent(ib.intent)
                    if (ib.intent.type?.startsWith("image/") == true && uris.size == 1) {
                        QrCodeUtils.imageToBitmap(context, uris[0])?.let { bitmap ->
                            try {
                                QrCodeUtils.decodeQRCode(bitmap)?.let { text ->
                                    Timber.i("decoded qrcode: $text")
                                    chooserActions.add(
                                        IntentUtils.createCopyTextAction(context, text)
                                    )
                                }
                            } finally {
                                if (!bitmap.isRecycled) bitmap.recycle()
                            }
                        }
                    }
                }
                // Add text to link action
                if (settings.enableTextToLinkAction && AppUtils.hasOverlayPermission(context)) {
                    incomingIntent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let { text ->
                        extractUrls(text)
                            .takeIf { it.isNotEmpty() }
                            ?.let { IntentUtils.createOpenLinkAction(context, it) }
                            ?.let {
                                Timber.d("custom actions: $it")
                                chooserActions.addAll(it)
                            }
                    }
                }
                chooserActions.take(MAX_CHOOSER_CUSTOM_ACTIONS)
                    .takeIf { it.isNotEmpty() }
                    ?.let {
                        chooserIntent.putExtra(
                            Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS,
                            it.toTypedArray()
                        )
                    }
            }

            return chooserIntent
        }

        private fun extractUrls(text: String): List<String> {
            val urlPattern = """https?://[^\s，,“”"()（）【】\[\]]+(?<!\.)""".toRegex()
            val urls = urlPattern.findAll(text).map { it.value }.toList()
            Timber.i("extracted urls: $urls")
            return urls.distinct()
        }
    }
}
