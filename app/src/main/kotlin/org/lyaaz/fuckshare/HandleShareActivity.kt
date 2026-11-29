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
import org.lyaaz.fuckshare.filetype.AudioType
import org.lyaaz.fuckshare.filetype.FileType
import org.lyaaz.fuckshare.filetype.ImageType
import org.lyaaz.fuckshare.filetype.VideoType
import org.lyaaz.fuckshare.utils.AppUtils
import org.lyaaz.fuckshare.utils.FileUtils
import org.lyaaz.fuckshare.utils.IntentUtils
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.stream.Collectors

class HandleShareActivity : Activity() {
    private var handedOff = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appContext = applicationContext
        AppUtils.timberPlantTree(appContext)
        val prefs = AppUtils.getPrefs(appContext)
        val settings = Settings.getInstance(prefs)

        if (settings.toastTimeMS > 0) {
            val applicationName = applicationInfo.loadLabel(packageManager).toString()
            AppUtils.showToast(appContext, applicationName, settings.toastTimeMS)
        }

        val incomingIntent = Intent(intent)
        val uris = IntentUtils.getUrisFromIntent(incomingIntent)
        val future = CompletableFuture.supplyAsync(
            { prepareShare(appContext, incomingIntent, settings) },
            shareExecutor
        )

        try {
            // Fast path: finish inside Theme.NoDisplay so normal shares never create a window or flash.
            val result = future.get(FAST_PATH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            completeShare(this, settings, result)
        } catch (_: TimeoutException) {
            // Slow path (e.g. video-to-GIF or large batches): hand off to a transparent Activity to avoid ANR.
            val token = UUID.randomUUID().toString()
            pendingTasks[token] = PendingShareTask(future, settings)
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
                pendingTasks.remove(token)
                Timber.e(e, "Failed to hand off slow share")
                setResult(RESULT_CANCELED)
            }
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
        val future: CompletableFuture<ShareResult>,
        val settings: Settings
    )

    companion object {
        private const val MAX_CHOOSER_CUSTOM_ACTIONS = 5
        private const val FAST_PATH_TIMEOUT_MS = 400L

        private val shareExecutor = Executors.newCachedThreadPool()
        private val pendingTasks = ConcurrentHashMap<String, PendingShareTask>()

        internal fun takePendingTask(token: String): PendingShareTask? = pendingTasks.remove(token)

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

        private fun prepareShare(
            context: Context,
            incomingIntent: Intent,
            settings: Settings
        ): ShareResult {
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
            val rawProcessed = uris.parallelStream()
                .map { FileUtils.refreshUri(context, settings, it) }
                .collect(Collectors.toList())
            val failedCount = rawProcessed.count { it == null }
            if (failedCount > 0) {
                Timber.e("Failed to process $failedCount of ${uris.size}")
            }
            val processedUris = rawProcessed.filterNotNull()

            if (processedUris.isEmpty() && text == null && htmlText == null && subject == null) {
                Timber.w("Nothing left to share after processing ${uris.size} URIs")
                return ShareResult(null, failedCount, uris.size)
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
            return ShareResult(chooserIntent, failedCount, uris.size)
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
                IntentUtils.restoreArrayExtras<ChooserAction>(
                    incomingIntent,
                    chooserIntent,
                    Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS
                )
                // restore original chooser action
                IntentUtils.getParcelableArrayExtra<ChooserAction>(
                    chooserIntent,
                    Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS
                )?.let { chooserActions.addAll(it) }
                // add qrcode to text action
                if (settings.enableQRCodeToTextAction) {
                    val uris = IntentUtils.getUrisFromIntent(ib.intent)
                    if (ib.intent.type?.startsWith("image/") == true && uris.size == 1) {
                        FileUtils.imageToBitmap(context, uris[0])?.let { bitmap ->
                            try {
                                FileUtils.decodeQRCode(bitmap)?.let { text ->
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
                // add text to link action
                if (settings.enableTextToLinkAction && AppUtils.hasOverlayPermission(context)) {
                    incomingIntent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let { text ->
                        extractUrls(text)
                            .takeIf {
                                it.isNotEmpty()
                            }?.let {
                                IntentUtils.createOpenLinkAction(context, it)
                            }?.let {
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

        /**
         * extract urls from text
         */
        private fun extractUrls(text: String): List<String> {
            val urlPattern = """https?://[^\s，,“”"()（）【】\[\]]+(?<!\.)""".toRegex()
            val urls = urlPattern.findAll(text).map { it.value }.toList()
            Timber.i("extracted urls: $urls")
            return urls.distinct()
        }
    }
}
