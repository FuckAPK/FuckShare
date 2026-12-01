package org.lyaaz.fuckshare.utils

import android.media.MediaMetadataRetriever
import com.bumptech.glide.gifencoder.AnimatedGifEncoder
import org.lyaaz.fuckshare.Settings
import timber.log.Timber
import java.io.File
import java.util.concurrent.CancellationException

object VideoToGif {

    private const val BUFFER_SIZE = 64 * 1024

    fun shouldConvert(settings: Settings, file: File): Boolean {
        return settings.enableVideoToGIF &&
            file.length() <= settings.videoToGifSizeKB * 1024L &&
            (settings.videoToGIFForceWithAudio || !videoHasAudio(file.path))
    }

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

    fun convert(
        video: File,
        settings: Settings,
        isCancelled: () -> Boolean = { false }
    ): File? {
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
                gifFile.outputStream().buffered(BUFFER_SIZE).use { outputStream ->
                    check(gifEncoder.start(outputStream)) { "Failed to start GIF encoder" }
                    gifEncoder.setRepeat(0)
                    val quality = when (Settings.VideoToGIFQualityOptions.fromValue(settings.videoToGIFQuality)) {
                        Settings.VideoToGIFQualityOptions.LOW -> 100
                        Settings.VideoToGIFQualityOptions.MEDIUM -> 30
                        Settings.VideoToGIFQualityOptions.HIGH -> 10
                        Settings.VideoToGIFQualityOptions.CUSTOM ->
                            settings.videoToGIFCustomOption.toIntOrNull()?.takeIf { it in 1..100 }
                                ?: Settings.DEFAULT_VIDEO_TO_GIF_CUSTOM_OPTION.toInt()
                    }
                    gifEncoder.setQuality(quality)

                    var index = 0
                    while (index < frameCount) {
                        if (isCancelled()) throw CancellationException("Video to GIF cancelled")
                        val count = minOf(batchSize, frameCount - index)
                        val frames = retriever.getFramesAtIndex(index, count)
                        try {
                            check(frames.size == count) { "Failed to decode video frames at $index" }
                            for (frame in frames) {
                                if (isCancelled()) throw CancellationException("Video to GIF cancelled")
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
                            // A short batch, cancellation, or encoder failure must also release unprocessed frames.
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
            if (it is CancellationException) {
                Timber.d("Video to GIF cancelled")
            } else {
                Timber.e(it)
            }
            runCatching { gifFile.delete() }
        }.getOrNull()
    }
}
