package org.lyaaz.fuckshare

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lyaaz.fuckshare.utils.AppUtils.disableCloseTransition
import org.lyaaz.fuckshare.utils.AppUtils.disableTransitions
import org.lyaaz.fuckshare.utils.FileUtils
import org.lyaaz.fuckshare.utils.IntentUtils
import timber.log.Timber
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class SaveAsActivity : ComponentActivity() {

    private var payload: SavePayload? = null
    private var pickerLaunched = false

    private val createDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val destUri = if (result.resultCode == RESULT_OK) result.data?.data else null
            handleSingleSaveResult(destUri)
        }

    private val openDocumentTreeLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val treeUri = if (result.resultCode == RESULT_OK) result.data?.data else null
            handleMultipleSaveResult(treeUri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()

        val parsed = parsePayload(intent)
        if (parsed == null) {
            Timber.w("Nothing to save from intent: $intent")
            Toast.makeText(applicationContext, R.string.save_as_failed, Toast.LENGTH_SHORT).show()
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        payload = parsed

        pickerLaunched = savedInstanceState?.getBoolean(STATE_PICKER_LAUNCHED, false) ?: false
        if (!pickerLaunched) {
            pickerLaunched = true
            launchPicker(parsed)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PICKER_LAUNCHED, pickerLaunched)
    }

    override fun finish() {
        super.finish()
        disableCloseTransition()
    }

    private fun launchPicker(savePayload: SavePayload) {
        val appContext = applicationContext
        lifecycleScope.launch {
            val pickerIntent = when (savePayload) {
                is SavePayload.Text -> {
                    val fileName = resolveTextFileName(savePayload.suggestedTitle)
                    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = MIME_TEXT_PLAIN
                        putExtra(Intent.EXTRA_TITLE, fileName)
                    }
                }

                is SavePayload.SingleFile -> {
                    val metadata = withContext(Dispatchers.IO) {
                        resolveFileMetadata(
                            context = appContext,
                            uri = savePayload.uri,
                            intentType = savePayload.intentType,
                            suggestedTitle = savePayload.suggestedTitle
                        )
                    }
                    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = metadata.mimeType
                        putExtra(Intent.EXTRA_TITLE, metadata.displayName)
                    }
                }

                is SavePayload.MultipleFiles -> {
                    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                }
            }

            try {
                when (savePayload) {
                    is SavePayload.MultipleFiles -> openDocumentTreeLauncher.launch(pickerIntent)
                    is SavePayload.SingleFile, is SavePayload.Text ->
                        createDocumentLauncher.launch(pickerIntent)
                }
            } catch (e: ActivityNotFoundException) {
                Timber.e(e, "No file picker found for action: ${pickerIntent.action}")
                Toast.makeText(
                    appContext,
                    R.string.save_as_no_file_picker,
                    Toast.LENGTH_LONG
                ).show()
                setResult(RESULT_CANCELED)
                finish()
            } catch (e: Exception) {
                Timber.e(e, "Failed to launch file picker")
                Toast.makeText(appContext, R.string.save_as_failed, Toast.LENGTH_LONG).show()
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }

    private fun handleSingleSaveResult(destUri: Uri?) {
        val currentPayload = payload
        if (destUri == null || currentPayload == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val appContext = applicationContext
        lifecycleScope.launch {
            val success = withContext(Dispatchers.IO) {
                val coroutineContext = currentCoroutineContext()
                runCatching {
                    when (currentPayload) {
                        is SavePayload.Text -> {
                            saveTextToUri(appContext, currentPayload.content, destUri)
                        }

                        is SavePayload.SingleFile -> {
                            copyUriToUri(appContext, currentPayload.uri, destUri) {
                                !coroutineContext.isActive
                            }
                        }

                        is SavePayload.MultipleFiles -> {
                            throw IllegalStateException("Unexpected multiple-file payload")
                        }
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    Timber.e(error, "Failed to save to $destUri")
                }.isSuccess
            }

            if (success) {
                Toast.makeText(appContext, R.string.save_as_success, Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
            } else {
                Toast.makeText(appContext, R.string.save_as_failed, Toast.LENGTH_LONG).show()
                setResult(RESULT_CANCELED)
            }
            finish()
        }
    }

    private fun handleMultipleSaveResult(treeUri: Uri?) {
        val currentPayload = payload as? SavePayload.MultipleFiles
        if (treeUri == null || currentPayload == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val appContext = applicationContext
        lifecycleScope.launch {
            val (savedCount, totalCount) = withContext(Dispatchers.IO) {
                val coroutineContext = currentCoroutineContext()
                saveMultipleToTree(
                    context = appContext,
                    uris = currentPayload.uris,
                    intentType = currentPayload.intentType,
                    treeUri = treeUri
                ) { !coroutineContext.isActive }
            }

            when {
                savedCount == totalCount && totalCount > 0 -> {
                    Toast.makeText(
                        appContext,
                        getString(R.string.save_as_multiple_success, savedCount),
                        Toast.LENGTH_SHORT
                    ).show()
                    setResult(RESULT_OK)
                }

                savedCount > 0 -> {
                    Toast.makeText(
                        appContext,
                        getString(R.string.save_as_partial_failed, savedCount, totalCount),
                        Toast.LENGTH_LONG
                    ).show()
                    setResult(RESULT_OK)
                }

                else -> {
                    Toast.makeText(appContext, R.string.save_as_failed, Toast.LENGTH_LONG).show()
                    setResult(RESULT_CANCELED)
                }
            }
            finish()
        }
    }

    internal sealed interface SavePayload {
        data class Text(val content: String, val suggestedTitle: String?) : SavePayload
        data class SingleFile(
            val uri: Uri,
            val intentType: String?,
            val suggestedTitle: String?
        ) : SavePayload

        data class MultipleFiles(
            val uris: List<Uri>,
            val intentType: String?
        ) : SavePayload
    }

    internal data class FileMetadata(
        val displayName: String,
        val mimeType: String
    )

    companion object {
        private const val STATE_PICKER_LAUNCHED = "picker_launched"
        private const val BUFFER_SIZE = 64 * 1024
        private const val MAX_TITLE_LENGTH = 64
        private const val MIME_TEXT_PLAIN = "text/plain"
        private const val MIME_OCTET_STREAM = "application/octet-stream"
        private val timestampFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
        private val invalidFileNameChars = Regex("""[/\\:*?"<>|\u0000-\u001F\u007F]""")
        private val whitespaceRegex = Regex("""\s+""")

        internal fun parsePayload(intent: Intent?): SavePayload? {
            if (intent == null) return null

            val streamUris = IntentUtils.getUrisFromIntent(intent)
            val uris = if (streamUris.isNotEmpty()) {
                streamUris.distinct()
            } else {
                intent.clipData?.let { clip ->
                    (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                }.orEmpty().distinct()
            }

            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            val htmlText = intent.getStringExtra(Intent.EXTRA_HTML_TEXT)
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
            val title = intent.getCharSequenceExtra(Intent.EXTRA_TITLE)?.toString()
            val suggestedTitle = title?.takeIf { it.isNotBlank() }
                ?: subject?.takeIf { it.isNotBlank() }

            return when {
                uris.size > 1 -> SavePayload.MultipleFiles(uris, intent.type)
                uris.size == 1 -> SavePayload.SingleFile(uris[0], intent.type, suggestedTitle)
                else -> {
                    val textContent = text?.takeIf { it.isNotEmpty() }
                        ?: htmlText?.takeIf { it.isNotEmpty() }
                        ?: subject?.takeIf { it.isNotEmpty() }
                        ?: text
                    textContent?.let { SavePayload.Text(it, suggestedTitle) }
                }
            }
        }

        internal fun resolveTextFileName(
            suggestedTitle: String?,
            now: LocalDateTime = LocalDateTime.now()
        ): String {
            val base = suggestedTitle?.let { sanitizeFileName(it, MAX_TITLE_LENGTH) }
                ?: defaultFileName("text", now = now)
            return if (base.endsWith(".txt", ignoreCase = true)) {
                base
            } else {
                "$base.txt"
            }
        }

        internal fun resolveFileMetadata(
            context: Context,
            uri: Uri,
            intentType: String?,
            suggestedTitle: String?,
            fallbackIndex: Int? = null,
            now: LocalDateTime = LocalDateTime.now()
        ): FileMetadata {
            val rawName = FileUtils.getRealFileName(context, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: suggestedTitle
            val cleanName = rawName?.let { sanitizeFileName(it) }
                ?: defaultFileName("file", index = fallbackIndex, now = now)
            val ext = extractExtension(cleanName)
            val mimeTypeMap = MimeTypeMap.getSingleton()

            if (ext != null) {
                val extMime = mimeTypeMap.getMimeTypeFromExtension(ext.lowercase(Locale.ROOT))
                    ?.let(::normalizeConcreteMimeType)
                return FileMetadata(
                    displayName = cleanName,
                    mimeType = extMime ?: MIME_OCTET_STREAM
                )
            }

            val resolvedMime = runCatching { context.contentResolver.getType(uri) }
                .getOrNull()
                ?.let(::normalizeConcreteMimeType)
                ?: intentType?.let(::normalizeConcreteMimeType)

            if (resolvedMime != null) {
                val derivedExt = if (resolvedMime != MIME_OCTET_STREAM) {
                    mimeTypeMap.getExtensionFromMimeType(resolvedMime)
                } else {
                    null
                }
                val finalName = if (!derivedExt.isNullOrBlank()) {
                    "$cleanName.$derivedExt"
                } else {
                    cleanName
                }
                return FileMetadata(displayName = finalName, mimeType = resolvedMime)
            }

            return FileMetadata(displayName = cleanName, mimeType = MIME_OCTET_STREAM)
        }

        internal fun sanitizeFileName(raw: String, maxLength: Int? = null): String? {
            var cleaned = raw
                .replace(invalidFileNameChars, "_")
                .replace(whitespaceRegex, " ")
                .trim()
                .trimEnd('.')
            if (maxLength != null && cleaned.length > maxLength) {
                cleaned = cleaned.take(maxLength).trim().trimEnd('.')
            }
            return cleaned.takeIf { it.isNotBlank() && it != "." && it != ".." }
        }

        internal fun extractExtension(fileName: String): String? {
            val dotIndex = fileName.lastIndexOf('.')
            return if (dotIndex <= 0 || dotIndex == fileName.lastIndex) {
                null
            } else {
                fileName.substring(dotIndex + 1).takeIf { it.isNotBlank() }
            }
        }

        internal fun normalizeConcreteMimeType(mime: String): String? {
            val normalized = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            val slash = normalized.indexOf('/')
            if (slash <= 0 || slash == normalized.lastIndex) return null
            val type = normalized.substring(0, slash)
            val subtype = normalized.substring(slash + 1)
            if (type == "*" || subtype == "*") return null
            return normalized
        }

        private fun defaultFileName(
            prefix: String,
            index: Int? = null,
            now: LocalDateTime = LocalDateTime.now()
        ): String {
            val timestamp = now.format(timestampFormatter)
            return if (index != null) "${prefix}_${timestamp}_$index" else "${prefix}_$timestamp"
        }

        @Throws(IOException::class)
        private fun openTruncatedOutputStream(
            contentResolver: ContentResolver,
            uri: Uri
        ): OutputStream {
            return try {
                contentResolver.openOutputStream(uri, "wt")
            } catch (e: IllegalArgumentException) {
                Timber.w(e, "Provider rejected mode 'wt', falling back to default mode: $uri")
                contentResolver.openOutputStream(uri)
            } catch (e: UnsupportedOperationException) {
                Timber.w(e, "Provider rejected mode 'wt', falling back to default mode: $uri")
                contentResolver.openOutputStream(uri)
            } ?: throw IOException("Failed to open output stream for URI: $uri")
        }

        @Throws(IOException::class)
        private fun saveTextToUri(context: Context, text: String, destUri: Uri) {
            openTruncatedOutputStream(context.contentResolver, destUri).buffered().use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
            }
        }

        @Throws(IOException::class)
        private fun copyUriToUri(
            context: Context,
            sourceUri: Uri,
            destUri: Uri,
            isCancelled: () -> Boolean
        ) {
            val resolver = context.contentResolver
            resolver.openInputStream(sourceUri)?.use { input ->
                openTruncatedOutputStream(resolver, destUri).buffered(BUFFER_SIZE).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        if (isCancelled()) throw CancellationException("Save cancelled")
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IOException("Failed to open input stream for URI: $sourceUri")
        }

        private fun saveMultipleToTree(
            context: Context,
            uris: List<Uri>,
            intentType: String?,
            treeUri: Uri,
            isCancelled: () -> Boolean
        ): Pair<Int, Int> {
            val resolver = context.contentResolver
            val parentDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                parentDocumentId
            )
            var savedCount = 0
            uris.forEachIndexed { index, sourceUri ->
                if (isCancelled()) throw CancellationException("Save cancelled")
                var createdUri: Uri? = null
                runCatching {
                    val metadata = resolveFileMetadata(
                        context = context,
                        uri = sourceUri,
                        intentType = intentType,
                        suggestedTitle = null,
                        fallbackIndex = index + 1
                    )
                    resolver.openInputStream(sourceUri)?.use { input ->
                        val docUri = DocumentsContract.createDocument(
                            resolver,
                            parentDocumentUri,
                            metadata.mimeType,
                            metadata.displayName
                        ) ?: throw IOException("Failed to create document: ${metadata.displayName}")
                        createdUri = docUri
                        openTruncatedOutputStream(resolver, docUri)
                            .buffered(BUFFER_SIZE)
                            .use { output ->
                                val buffer = ByteArray(BUFFER_SIZE)
                                while (true) {
                                    if (isCancelled()) throw CancellationException("Save cancelled")
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                }
                            }
                    } ?: throw IOException("Failed to open input stream for URI: $sourceUri")
                }.onSuccess {
                    savedCount++
                }.onFailure { error ->
                    createdUri?.let { uri ->
                        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
                    }
                    if (error is CancellationException) throw error
                    Timber.e(error, "Failed to save URI: $sourceUri")
                }
            }
            return savedCount to uris.size
        }
    }
}
