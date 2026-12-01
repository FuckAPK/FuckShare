package org.lyaaz.fuckshare.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.scale
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import timber.log.Timber

object QrCodeUtils {

    private const val QR_MAX_DIMENSION = 800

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

    private fun compressBitmap(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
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
