package org.lyaaz.fuckshare.utils

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.sync.Semaphore
import org.lyaaz.fuckshare.R
import org.lyaaz.fuckshare.Settings
import org.lyaaz.fuckshare.exifhelper.ExifHelper
import org.lyaaz.fuckshare.exifhelper.ImageFormatException
import org.lyaaz.fuckshare.exifhelper.JpegExifHelper
import org.lyaaz.fuckshare.exifhelper.PngExifHelper
import org.lyaaz.fuckshare.exifhelper.WebpExifHelper
import org.lyaaz.fuckshare.filetype.FileType
import org.lyaaz.fuckshare.filetype.ImageType
import org.lyaaz.fuckshare.filetype.VideoType
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Handles copying incoming URIs into shared cache, stripping image metadata,
 * optional video-to-GIF conversion, and renaming.
 */
object FileUtils {

    private const val OPTIMAL_BUFFER_SIZE = 64 * 1024 // 64KB
    internal val processingSemaphore = Semaphore(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))

    /**
     * Copies the URI once to local shared cache, optionally strips image metadata or converts
     * short videos to GIF, renames according to settings, and exposes a FileProvider URI.
     */
    fun refreshUri(
        context: Context,
        settings: Settings,
        uri: Uri,
        isCancelled: () -> Boolean = { false }
    ): Pair<Uri, FileType>? {
        val appContext = context.applicationContext
        var createdDir: File? = null
        return runCatching {
            if (isCancelled()) throw CancellationException("Share cancelled")
            val originName = getRealFileName(appContext, uri) ?: AppUtils.randomString
            val randomDir = File(AppUtils.sharedCacheDir(appContext), AppUtils.randomString).also {
                if (!it.mkdirs()) throw IOException("Failed to create cache directory: $it")
                createdDir = it
            }
            val sourceFile = File(randomDir, AppUtils.randomString)
            copyFileFromUri(appContext, uri, sourceFile, isCancelled)
            if (isCancelled()) throw CancellationException("Share cancelled")

            var tempFile = sourceFile
            var fileType = FileType.fromFile(sourceFile)
            if (fileType is ImageType && fileType.supportMetadata && settings.enableRemoveExif) {
                val processedFile = File(randomDir, AppUtils.randomString)
                tempFile = processImage(settings, sourceFile, processedFile, fileType, uri)
            }

            var convertedToGif = false
            if (fileType is VideoType && VideoToGif.shouldConvert(settings, tempFile)) {
                if (isCancelled()) throw CancellationException("Share cancelled")
                val gifFile = VideoToGif.convert(tempFile, settings, isCancelled)
                if (gifFile != null) {
                    val originalVideo = tempFile
                    tempFile = gifFile
                    originalVideo.delete()
                    fileType = ImageType.GIF
                    convertedToGif = true
                } else if (!isCancelled()) {
                    AppUtils.showToast(
                        appContext,
                        appContext.getString(R.string.video_to_gif_failed),
                        0
                    )
                }
            }

            if (isCancelled()) throw CancellationException("Share cancelled")

            val targetFile = File(
                randomDir,
                createNewName(settings, fileType, originName, convertedToGif)
            )
            if (tempFile.renameTo(targetFile)) {
                Timber.d("Renamed: $tempFile -> $targetFile")
                tempFile = targetFile
            } else {
                Timber.e("Failed to rename: $tempFile -> $targetFile")
            }

            FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                tempFile
            ) to fileType
        }.onFailure {
            createdDir?.deleteRecursively()
            if (it is CancellationException) {
                Timber.d("Cancelled processing: $uri")
            } else {
                Timber.e(it)
            }
        }.getOrNull()
    }

    @Throws(IOException::class)
    private fun copyFileFromUri(
        context: Context,
        uri: Uri,
        file: File,
        isCancelled: () -> Boolean
    ) {
        Timber.d("copyFileFromUri: $uri -> $file")
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            file.outputStream().buffered(OPTIMAL_BUFFER_SIZE).use { outputStream ->
                val buffer = ByteArray(OPTIMAL_BUFFER_SIZE)
                while (true) {
                    if (isCancelled()) throw CancellationException("Share cancelled")
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead == -1) break
                    outputStream.write(buffer, 0, bytesRead)
                }
            }
        } ?: throw IOException("Failed to open input stream for URI: $uri")
    }

    @Throws(IOException::class)
    private fun processImage(
        settings: Settings,
        sourceFile: File,
        processedFile: File,
        imageType: ImageType,
        uri: Uri
    ): File {
        return runCatching {
            processImgMetadata(settings, sourceFile, processedFile, imageType, uri)
            sourceFile.delete()
            processedFile
        }.getOrElse { error ->
            processedFile.delete()
            Timber.e(error, "Format error: $uri Type: $imageType")
            if (settings.enableFallbackToFile) {
                Timber.d("fallback to file: $uri")
                sourceFile
            } else {
                sourceFile.delete()
                throw error
            }
        }
    }

    @Throws(IOException::class, ImageFormatException::class)
    private fun processImgMetadata(
        settings: Settings,
        sourceFile: File,
        processedFile: File,
        imageType: ImageType,
        uri: Uri
    ) {
        val exifHelper: ExifHelper = when (imageType) {
            ImageType.JPEG -> JpegExifHelper()
            ImageType.PNG -> PngExifHelper()
            ImageType.WEBP -> WebpExifHelper()
            else -> throw IOException("Unsupported metadata image type: $imageType")
        }

        sourceFile.inputStream().buffered(OPTIMAL_BUFFER_SIZE).use { input ->
            processedFile.outputStream().buffered(OPTIMAL_BUFFER_SIZE).use { output ->
                exifHelper.removeMetadata(input, output)
            }
        }
        exifHelper.postProcess(processedFile)

        if (imageType.supportMetadata && settings.exifTagsToKeep.isNotEmpty()) {
            runCatching {
                ExifHelper.writeBackMetadata(
                    ExifInterface(sourceFile),
                    ExifInterface(processedFile),
                    settings.exifTagsToKeep
                )
                Timber.d("rewrite metadata: $processedFile, tags: ${settings.exifTagsToKeep}")
            }.onFailure {
                // Keep the already-stripped valid image instead of falling back to the unstripped original.
                Timber.w(it, "Failed to write back metadata tags for $uri; keeping stripped image")
            }
        }
    }

    private fun createNewName(
        settings: Settings,
        fileType: FileType,
        originName: String,
        forceTypeExtension: Boolean = false
    ): String {
        val newNameNoExt =
            if (enableRandomName(settings, fileType)) {
                AppUtils.randomString
            } else {
                getFileNameNoExt(originName)
            }
        val ext = getExt(settings, fileType, originName, forceTypeExtension)
        val newFullName = if (ext == null) newNameNoExt else "$newNameNoExt.$ext"
        Timber.d("new name: $newFullName")
        return newFullName
    }

    private fun enableRandomName(settings: Settings, fileType: FileType?): Boolean {
        return when (fileType) {
            is ImageType -> settings.enableImageRename
            is VideoType -> settings.enableVideoRename
            else -> settings.enableFileRename
        }
    }

    private fun getExt(
        settings: Settings,
        fileType: FileType,
        originName: String,
        forceTypeExtension: Boolean = false
    ): String? {
        val sniffed = if (forceTypeExtension || settings.enableFileTypeSniff) {
            fileType.extension
        } else {
            null
        }
        val extension = sniffed ?: getOriginExt(originName)
        return extension?.takeIf { it.isNotBlank() }
    }

    internal fun getRealFileName(context: Context, uri: Uri): String? {
        val name = when (uri.scheme) {
            ContentResolver.SCHEME_FILE -> uri.path?.let { File(it).name }
            ContentResolver.SCHEME_CONTENT -> runCatching {
                context.contentResolver.query(
                    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
            }.onFailure { Timber.w(it, "Failed to query file name: $uri") }.getOrNull()
            else -> null
        }
        return name?.takeIf {
            it.isNotBlank() && it != "." && it != ".." && '/' !in it && '\\' !in it && '\u0000' !in it
        }
    }

    private fun getFileNameNoExt(fullFilename: String): String {
        val dotIndex = fullFilename.lastIndexOf('.')
        return if (dotIndex <= 0) fullFilename else fullFilename.substring(0, dotIndex)
    }

    private fun getOriginExt(fullFilename: String): String? {
        val dotIndex = fullFilename.lastIndexOf('.')
        return if (dotIndex <= 0 || dotIndex == fullFilename.lastIndex) {
            null
        } else {
            fullFilename.substring(dotIndex + 1)
        }
    }
}
