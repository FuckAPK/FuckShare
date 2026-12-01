package org.lyaaz.fuckshare.exifhelper

import androidx.exifinterface.media.ExifInterface
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

interface ExifHelper {
    @Throws(IOException::class, ImageFormatException::class)
    fun removeMetadata(inputStream: InputStream, outputStream: OutputStream)

    @Throws(IOException::class)
    fun postProcess(file: File) {
    }

    companion object {
        @Throws(IOException::class)
        fun writeBackMetadata(exifFrom: ExifInterface, exifTo: ExifInterface, tags: Set<String?>) {
            val tagsToWrite = buildMap {
                for (tag in tags) {
                    if (tag == null) continue
                    val value = exifFrom.getAttribute(tag) ?: continue
                    if (tag == ExifInterface.TAG_ORIENTATION &&
                        value == ExifInterface.ORIENTATION_UNDEFINED.toString()
                    ) {
                        continue
                    }
                    put(tag, value)
                }
            }

            if (tagsToWrite.isEmpty()) {
                Timber.d("no tags rewrite")
                return
            }

            tagsToWrite.forEach { (tag, value) -> exifTo.setAttribute(tag, value) }
            Timber.d("tags rewrite: $tagsToWrite")
            exifTo.saveAttributes()
        }
    }
}