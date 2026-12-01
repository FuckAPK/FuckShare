package org.lyaaz.fuckshare.utils

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteOrder
import java.util.Objects

/**
 * Utility class for working with byte arrays and streams.
 */
object ByteUtils {

    private const val DEFAULT_BUFFER_SIZE = 8192
    private const val COPY_BUFFER_SIZE = 64 * 1024

    /**
     * Converts 4 or more bytes to an unsigned integer.
     */
    fun ByteArray.toUInt(order: ByteOrder): UInt {
        require(size >= 4) { "Need at least 4 bytes, got $size" }
        val b0 = this[0].toInt() and 0xFF
        val b1 = this[1].toInt() and 0xFF
        val b2 = this[2].toInt() and 0xFF
        val b3 = this[3].toInt() and 0xFF
        val value = if (order == ByteOrder.BIG_ENDIAN) {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        } else {
            (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
        }
        return value.toUInt()
    }

    /**
     * Converts 2 or more bytes to an unsigned short.
     */
    fun ByteArray.toUShort(order: ByteOrder): UShort {
        require(size >= 2) { "Need at least 2 bytes, got $size" }
        val b0 = this[0].toInt() and 0xFF
        val b1 = this[1].toInt() and 0xFF
        val value = if (order == ByteOrder.BIG_ENDIAN) {
            (b0 shl 8) or b1
        } else {
            (b1 shl 8) or b0
        }
        return value.toUShort()
    }

    /**
     * Reads up to [bytes.size] bytes from the input stream into [bytes].
     */
    @Throws(IOException::class)
    fun readNBytes(inputStream: InputStream, bytes: ByteArray): Int {
        return readNBytes(inputStream, bytes, 0, bytes.size)
    }

    /**
     * Reads up to [len] bytes from the input stream into the specified range of [b].
     */
    @Throws(IOException::class)
    fun readNBytes(inputStream: InputStream, b: ByteArray, off: Int, len: Int): Int {
        Objects.checkFromIndexSize(off, len, b.size)
        var count: Int
        var n = 0
        while (n < len) {
            count = inputStream.read(b, off + n, len - n)
            if (count < 0) break
            if (count == 0) {
                val byte = inputStream.read()
                if (byte == -1) break
                b[off + n++] = byte.toByte()
            } else {
                n += count
            }
        }
        return n
    }

    /** Reads a complete fixed-size field or rejects a truncated stream. */
    @Throws(IOException::class)
    fun readFully(inputStream: InputStream, bytes: ByteArray) {
        if (readNBytes(inputStream, bytes) != bytes.size) throw EOFException("Truncated image field")
    }

    /**
     * Copies up to [len] bytes from [inputStream] to [outputStream].
     */
    @Throws(IOException::class)
    fun copy(inputStream: InputStream, outputStream: OutputStream, len: Long): Long {
        require(len >= 0) { "Negative copy length: $len" }
        if (len == 0L) return 0L
        val bufferSize = minOf(COPY_BUFFER_SIZE.toLong(), len).toInt()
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
     * Skips up to [len] bytes in [inputStream].
     */
    @Throws(IOException::class)
    fun skipNBytes(inputStream: InputStream, len: Long): Long {
        require(len >= 0) { "Negative skip length: $len" }
        if (len == 0L) return 0L
        var remaining = len
        val buffer = ByteArray(minOf(DEFAULT_BUFFER_SIZE.toLong(), remaining).toInt())

        while (remaining > 0L) {
            val skipped = inputStream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }

            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val bytesRead = inputStream.read(buffer, 0, toRead)
            if (bytesRead == -1) {
                break
            }
            if (bytesRead == 0) {
                if (inputStream.read() == -1) break
                remaining--
            } else {
                remaining -= bytesRead
            }
        }
        return len - remaining
    }
}
