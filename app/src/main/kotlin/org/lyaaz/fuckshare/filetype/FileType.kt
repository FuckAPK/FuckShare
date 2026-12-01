package org.lyaaz.fuckshare.filetype

import org.lyaaz.fuckshare.utils.ByteUtils
import timber.log.Timber
import java.io.File

interface FileType {
    val extension: String?
    val signatures: Set<Map<Int, ByteArray>>?
    val supportMetadata: Boolean
        get() = false

    fun signatureMatch(bytes: ByteArray): Boolean {
        val sigs = signatures ?: return false
        return sigs.any { pattern ->
            pattern.all { (offset, expected) ->
                if (bytes.size < offset + expected.size) {
                    false
                } else {
                    expected.indices.all { i -> bytes[offset + i] == expected[i] }
                }
            }
        }
    }

    companion object {
        private const val HEADER_SNIFF_SIZE = 64

        private val allTypes: List<FileType> = buildList {
            addAll(ImageType.entries)
            addAll(VideoType.entries)
            addAll(AudioType.entries)
            addAll(OtherType.entries)
        }

        /**
         * Determines the file type by reading the header of a local file.
         */
        fun fromFile(file: File): FileType {
            val buffer = ByteArray(HEADER_SNIFF_SIZE)
            var readCount = 0
            return runCatching {
                readCount = file.inputStream().use { input ->
                    ByteUtils.readNBytes(input, buffer)
                }
                fromMagicBytes(buffer.copyOf(readCount))
            }.onSuccess {
                val magicByteStr = buffer.copyOf(minOf(readCount, 16))
                    .joinToString(separator = "") { byte -> "%02X".format(byte) }
                if (it == OtherType.UNKNOWN) {
                    Timber.w("Unknown file type: $file, bytes: $magicByteStr")
                } else {
                    Timber.i("File type: $it, file: $file, bytes: $magicByteStr")
                }
            }.onFailure {
                Timber.e(it)
            }.getOrDefault(OtherType.UNKNOWN)
        }

        /**
         * Determines the file type based on the file's byte signature.
         */
        internal fun fromMagicBytes(bytes: ByteArray): FileType {
            return allTypes.firstOrNull { it.signatureMatch(bytes) } ?: OtherType.UNKNOWN
        }
    }
}
