package org.lyaaz.fuckshare.utils

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import com.bumptech.glide.gifencoder.AnimatedGifEncoder
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.lyaaz.fuckshare.R
import org.lyaaz.fuckshare.Settings
import org.lyaaz.fuckshare.exifhelper.*
import org.lyaaz.fuckshare.filetype.FileType
import org.lyaaz.fuckshare.filetype.ImageType
import org.lyaaz.fuckshare.filetype.VideoType
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream


/**
 * Utility class for handling file-related operations, such as copying, renaming, and processing image metadata.
 * Optimized for better performance and resource management.
 */
object FileUtils {

    /**
     * Optimized buffer size for file operations based on available memory.
     */
    private const val OPTIMAL_BUFFER_SIZE = 64 * 1024 // 64KB
    private const val QR_MAX_DIMENSION = 800
    /**
     * Refreshes the provided URI by copying the file content to a new file with potential metadata processing and renaming.
     *
     * @param context The context used for file operations.
     * @param settings The application settings.
     * @param uri The original URI to refresh.
     * @return The refreshed URI or null if the operation fails.
     */
    fun refreshUri(context: Context, settings: Settings, uri: Uri): Pair<Uri, FileType>? {
        var createdDir: File? = null
        return runCatching {
            val originName = getRealFileName(context, uri) ?: AppUtils.randomString
            val randomDir = File(context.cacheDir, AppUtils.randomString).also {
                if (!it.mkdirs()) throw IOException("Failed to create cache directory: $it")
                createdDir = it
            }
            var tempFile = File(randomDir, AppUtils.randomString)
            var fileType = FileType.fromUri(context, uri)
            if (fileType is ImageType
                && fileType.supportMetadata
                && settings.enableRemoveExif
            ) {
                processImage(context, settings, tempFile, fileType, uri)
            } else {
                copyFileFromUri(context, uri, tempFile)
            }
            // video to gif
            var convertedToGif = false
            if (fileType is VideoType && enableVideo2GIF(settings, tempFile)) {
                video2gif(tempFile, settings)?.let {
                    val originalVideo = tempFile
                    tempFile = it
                    originalVideo.delete()
                    fileType = ImageType.GIF
                    convertedToGif = true
                } ?: run {
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            context,
                            R.string.video_to_gif_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            // rename
            File(randomDir, createNewName(settings, fileType, originName, convertedToGif)).let {
                if (tempFile.renameTo(it)) {
                    tempFile = it
                    Timber.d("Renamed: $tempFile -> $it")
                } else {
                    Timber.e("Failed to rename: $tempFile -> $it")
                }
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                tempFile
            ).let {
                it to fileType
            }
        }.onFailure {
            createdDir?.deleteRecursively()
            Timber.e(it)
        }.getOrNull()
    }

    /**
     * Copies a specified number of bytes from the input stream to the output stream.
     * Optimized with better buffer management and error handling.
     *
     * @param inputStream The input stream to copy from.
     * @param outputStream The output stream to copy to.
     * @param len The number of bytes to copy.
     * @return The number of bytes actually copied.
     * @throws IOException If an I/O error occurs.
     */
    @Throws(IOException::class)
    fun copy(inputStream: InputStream, outputStream: OutputStream, len: Long): Long {
        require(len >= 0) { "Negative copy length: $len" }
        val bufferSize = minOf(OPTIMAL_BUFFER_SIZE.toLong(), len).toInt()
        val buffer = ByteArray(bufferSize)
        var bytesRemaining = len
        
        while (bytesRemaining > 0) {
            val toRead = minOf(buffer.size.toLong(), bytesRemaining).toInt()
            val bytesRead = inputStream.read(buffer, 0, toRead)
            if (bytesRead == -1) {
                break
            }
            if (bytesRead == 0) {
                val byte = inputStream.read()
                if (byte == -1) break
                outputStream.write(byte)
                bytesRemaining--
            } else {
                outputStream.write(buffer, 0, bytesRead)
                bytesRemaining -= bytesRead
            }
        }
        return len - bytesRemaining
    }

    /**
     * Copies the content of the input stream to the specified file.
     * Optimized with proper resource management.
     */
    @Throws(IOException::class)
    private fun copyFileFromUri(context: Context, uri: Uri, file: File) {
        Timber.d("copyFileFromUri: $uri -> $file")
        context.contentResolver.openInputStream(uri)?.use { inputStream ->
            file.outputStream().buffered(OPTIMAL_BUFFER_SIZE).use { outputStream ->
                inputStream.copyTo(outputStream, OPTIMAL_BUFFER_SIZE)
            }
        } ?: throw IOException("Failed to open input stream for URI: $uri")
    }

    @Throws(IOException::class)
    private fun processImage(
        context: Context,
        settings: Settings,
        file: File,
        imageType: ImageType,
        uri: Uri
    ) {
        runCatching {
            processImgMetadata(context, settings, file, imageType, uri)
        }.onFailure {
            file.delete()
            Timber.e(it, "Format error: $uri Type: $imageType")
            if (settings.enableFallbackToFile) {
                Timber.d("fallback to file: $uri")
                copyFileFromUri(context, uri, file)
            } else {
                throw it
            }
        }
    }

    /**
     * Processes the metadata of an image file, removing metadata if needed.
     */
    @Throws(IOException::class, ImageFormatException::class)
    private fun processImgMetadata(
        context: Context,
        settings: Settings,
        file: File,
        imageType: ImageType,
        uri: Uri
    ) {
        val eh: ExifHelper? = when (imageType) {
            ImageType.JPEG -> JpegExifHelper()
            ImageType.PNG -> PngExifHelper()
            ImageType.WEBP -> WebpExifHelper()
            else -> null
        }

        eh?.let { exifHelper ->
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Failed to open input stream for URI: $uri")
            inputStream.buffered().use { input ->
                file.outputStream().buffered().use { output ->
                    exifHelper.removeMetadata(input, output)
                }
            }
            exifHelper.postProcess(file)
            if (imageType.supportMetadata && settings.exifTagsToKeep.isNotEmpty()) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        ExifHelper.writeBackMetadata(
                            ExifInterface(input),
                            ExifInterface(file),
                            settings.exifTagsToKeep
                        )
                        Timber.d("rewrite metadata: $file, tags: ${settings.exifTagsToKeep}")
                    }
                }.onFailure {
                    // Keep the already-stripped valid image instead of discarding it and falling back to the unstripped original.
                    Timber.w(it, "Failed to write back metadata tags for $uri; keeping stripped image")
                }
            }
        } ?: run {
            throw IOException("Unsupported metadata image type: $imageType")
        }
    }

    private fun createNewName(
        settings: Settings,
        fileType: FileType,
        originName: String,
        forceTypeExtension: Boolean = false
    ): String {
        val newNameNoExt =
            if (enableRandomName(settings, fileType))
                AppUtils.randomString
            else
                getFileNameNoExt(originName)
        val ext = getExt(settings, fileType, originName, forceTypeExtension)
        val newFullName = if (ext == null) newNameNoExt else "${newNameNoExt}.${ext}"
        Timber.d("new name: $newFullName")
        return newFullName
    }

    /**
     * Whether to enable random name for a file based on settings and file type.
     */
    private fun enableRandomName(
        settings: Settings,
        fileType: FileType?
    ): Boolean {
        return when (fileType) {
            is ImageType -> settings.enableImageRename
            is VideoType -> settings.enableVideoRename
            else -> settings.enableFileRename
        }
    }

    /**
     * Whether to enable video to GIF conversion based on settings and file size.
     */
    private fun enableVideo2GIF(settings: Settings, file: File): Boolean {
        return settings.enableVideoToGIF
                && file.length() <= settings.videoToGifSizeKB * 1024L
                && (settings.videoToGIFForceWithAudio || !videoHasAudio(file.path))
    }

    /**
     * Gets the file extension based on user settings, file type, and original name.
     */
    private fun getExt(
        settings: Settings,
        fileType: FileType,
        originName: String,
        forceTypeExtension: Boolean = false
    ): String? {
        var extension: String? = if (forceTypeExtension || settings.enableFileTypeSniff) {
            fileType.extension
        } else {
            null
        }
        if (extension == null) {
            extension = originName.substringAfterLast('.', "")
        }
        return extension.takeIf { it.isNotBlank() }
    }

    /**
     * Retrieves the real file name from the provided URI, considering different URI schemes.
     */
    private fun getRealFileName(context: Context, uri: Uri): String? {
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

    /**
     * Gets the file name without extension from the full filename.
     */
    private fun getFileNameNoExt(fullFilename: String): String {
        return fullFilename.substringBeforeLast('.')
    }

    /**
     * Converts a video to GIF.
     * Optimized with proper resource management to prevent memory leaks.
     *
     * @param video The video file.
     * @return The GIF file or null if the operation fails.
     */
    fun video2gif(video: File, settings: Settings): File? {
        val gifFile = File(video.parent, "${video.nameWithoutExtension}.gif")
        return runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(video.path)
                val frameCount =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                        ?.toIntOrNull()
                        ?: throw IllegalStateException("Missing video frame count")
                val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 1000L
                require(frameCount > 0 && duration > 0) { "Invalid video duration or frame count" }
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()?.takeIf { it > 0 }
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()?.takeIf { it > 0 }
                // Estimate ARGB batches within 16 MiB or one eighth of the heap, with 1 to 16 frames.
                // Unknown dimensions use one frame so the estimate cannot understate its size.
                val batchBudget = minOf(16L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)
                val batchSize = if (width != null && height != null) {
                    (batchBudget / 4 / width / height).coerceIn(1L, 16L).toInt()
                } else {
                    1
                }
                // GIF delays use centiseconds. Distribute rounding across frames instead of
                // rounding the same average delay on every frame and accumulating drift.
                val durationCs = duration / 10 + if (duration % 10 >= 5) 1 else 0
                val baseDelayCs = durationCs / frameCount
                val extraDelayCs = durationCs % frameCount
                require(baseDelayCs + (if (extraDelayCs > 0) 1 else 0) <= 0xFFFF) {
                    "Video frame delay exceeds the GIF format limit"
                }
                var delayRemainder = frameCount.toLong() / 2

                val gifEncoder = AnimatedGifEncoder()
                gifFile.outputStream().buffered(OPTIMAL_BUFFER_SIZE).use { outputStream ->
                    check(gifEncoder.start(outputStream)) { "Failed to start GIF encoder" }
                    gifEncoder.setRepeat(0)
                    val quality = when (Settings.VideoToGIFQualityOptions.fromValue(settings.videoToGIFQuality)) {
                        Settings.VideoToGIFQualityOptions.LOW -> 100
                        Settings.VideoToGIFQualityOptions.MEDIUM -> 30
                        Settings.VideoToGIFQualityOptions.HIGH -> 10
                        Settings.VideoToGIFQualityOptions.CUSTOM ->
                            settings.videoToGIFCustomOption.toIntOrNull()?.takeIf { it > 0 }
                                ?: Settings.DEFAULT_VIDEO_TO_GIF_CUSTOM_OPTION.toInt()
                    }
                    gifEncoder.setQuality(quality)

                    var index = 0
                    while (index < frameCount) {
                        val count = minOf(batchSize, frameCount - index)
                        val frames = retriever.getFramesAtIndex(index, count)
                        try {
                            check(frames.size == count) { "Failed to decode video frames at $index" }
                            for (frame in frames) {
                                delayRemainder += extraDelayCs
                                val delayCs = baseDelayCs + delayRemainder / frameCount
                                delayRemainder %= frameCount
                                gifEncoder.setDelay((delayCs * 10).toInt())
                                try {
                                    check(gifEncoder.addFrame(frame)) { "Failed to encode GIF frame $index" }
                                } finally {
                                    frame.recycle()
                                }
                                index++
                            }
                        } finally {
                            // A short batch or an encoder failure must also release unprocessed frames.
                            frames.forEach { if (!it.isRecycled) it.recycle() }
                        }
                    }
                    check(gifEncoder.finish()) { "Failed to finish GIF encoder" }
                }
                gifFile
            } finally {
                runCatching { retriever.release() }
            }
        }.onFailure {
            Timber.e(it)
            runCatching { gifFile.delete() }
        }.getOrNull()
    }

    /**
     * Checks if the video has audio.
     * Optimized with proper resource management.
     */
    fun videoHasAudio(videoPath: String): Boolean {
        return runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoPath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrElse { false }
    }

    /**
     * Image to bitmap
     * Optimized with better error handling and resource management.
     */
    fun imageToBitmap(
        context: Context,
        uri: Uri,
        maxWidth: Int = QR_MAX_DIMENSION,
        maxHeight: Int = QR_MAX_DIMENSION
    ): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, bounds)
            } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null
            }
            var sampleSize = 1
            if (maxWidth > 0 && maxHeight > 0) {
                while (sampleSize <= Int.MAX_VALUE / 2 &&
                    (bounds.outWidth / (sampleSize * 2) >= maxWidth ||
                        bounds.outHeight / (sampleSize * 2) >= maxHeight)
                ) {
                    sampleSize *= 2
                }
            }
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BitmapFactory.decodeStream(inputStream, null, decodeOptions)
            }
        }.onFailure {
            Timber.e(it)
        }.getOrNull()
    }

    /**
     * Decode QR code in Bitmap
     */
    fun decodeQRCode(bitmap: Bitmap): String? {
        val compressedBitmap = compressBitmap(bitmap, QR_MAX_DIMENSION, QR_MAX_DIMENSION)
        return try {
            val width = compressedBitmap.width
            val height = compressedBitmap.height
            val pixels = IntArray(width * height)
            compressedBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val binaryBitmap =
                BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
            MultiFormatReader().decode(binaryBitmap).text.takeIf { it.isNotBlank() }
        } catch (e: NotFoundException) {
            Timber.i(e)
            null
        } catch (e: Exception) {
            Timber.e(e)
            null
        } finally {
            if (compressedBitmap !== bitmap && !compressedBitmap.isRecycled) {
                compressedBitmap.recycle()
            }
        }
    }

    /**
     * Compress bitmap to specifical max width and height
     * Optimized to avoid unnecessary bitmap creation.
     */
    fun compressBitmap(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val ratio = minOf(
            maxWidth.toFloat() / bitmap.width,
            maxHeight.toFloat() / bitmap.height,
            1f
        )
        
        return if (ratio < 1f) {
            val newWidth = (bitmap.width * ratio).toInt().coerceAtLeast(1)
            val newHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
            bitmap.scale(newWidth, newHeight)
        } else {
            bitmap
        }
    }
}
