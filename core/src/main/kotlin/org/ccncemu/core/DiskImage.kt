package org.ccncemu.core

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Random access to a file, however the platform provides it. */
interface ByteSource : Closeable {
    val size: Long

    /** Reads up to [length] bytes at [offset]; the result is shorter only at the end of the file. */
    fun read(offset: Long, length: Int): ByteArray
}

enum class ImageFormat(val qemuDriver: String) { RAW("raw"), QCOW2("qcow2") }

/** Why a file cannot be used as a firmware image. */
enum class ImageProblem {
    EMPTY,
    TRUNCATED,
    SPARSE_ANDROID,
    COMPRESSED,
    BOOT_IMAGE,
    WHOLE_DISK,
    QCOW2_BACKING_FILE,
    QCOW2_ENCRYPTED,
    NOT_EXT4,
}

/** What the header of a disk image says about it. */
sealed interface ImageInfo {
    data class Usable(
        val format: ImageFormat,
        /** Size of the disk that the guest sees. */
        val virtualSize: Long,
        val label: String?,
        /**
         * Identifies the contents: saved changes only fit the exact image they were made with.
         * Covers the size and the start of the file, which holds the volume id and time stamps.
         */
        val fingerprint: String,
    ) : ImageInfo

    data class Unusable(
        val problem: ImageProblem,
        /** For [ImageProblem.TRUNCATED]: the size the file should have. */
        val expectedSize: Long = 0,
    ) : ImageInfo
}

object DiskImage {
    private const val HEADER_SIZE = 64 * 1024
    private const val EXT_SUPERBLOCK = 1024
    private const val EXT_MAGIC = 0xEF53
    private const val QCOW2_MAGIC = 0x514649FB

    fun inspect(source: ByteSource): ImageInfo {
        val header = source.read(0, HEADER_SIZE)
        if (header.size < 4096) return ImageInfo.Unusable(ImageProblem.EMPTY)
        val little = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val big = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        return when {
            big.getInt(0) == QCOW2_MAGIC -> inspectQcow2(big, source.size, header)
            little.getShort(EXT_SUPERBLOCK + 0x38).toInt() and 0xFFFF == EXT_MAGIC ->
                inspectExt4(little, source.size, header)
            else -> ImageInfo.Unusable(recognise(header, big))
        }
    }

    private fun inspectExt4(header: ByteBuffer, size: Long, bytes: ByteArray): ImageInfo {
        fun word(offset: Int) = header.getInt(EXT_SUPERBLOCK + offset).toLong() and 0xFFFFFFFFL
        val has64Bit = word(0x60) and 0x80 != 0L
        val blocks = word(0x04) or if (has64Bit) word(0x150) shl 32 else 0
        val blockSize = 1024L shl (word(0x18).toInt() and 0x1F)
        val expected = blocks * blockSize
        // The usual reason for a shorter file is a copy that was cut off.
        if (size < expected) return ImageInfo.Unusable(ImageProblem.TRUNCATED, expected)
        val label = bytes.copyOfRange(EXT_SUPERBLOCK + 0x78, EXT_SUPERBLOCK + 0x88)
            .takeWhile { it != 0.toByte() }.toByteArray().decodeToString().trim()
        return ImageInfo.Usable(ImageFormat.RAW, size, label.ifEmpty { null }, fingerprint(bytes, size))
    }

    private fun inspectQcow2(header: ByteBuffer, size: Long, bytes: ByteArray): ImageInfo {
        val backingFileOffset = header.getLong(8)
        val virtualSize = header.getLong(24)
        val encryption = header.getInt(32)
        return when {
            backingFileOffset != 0L -> ImageInfo.Unusable(ImageProblem.QCOW2_BACKING_FILE)
            encryption != 0 -> ImageInfo.Unusable(ImageProblem.QCOW2_ENCRYPTED)
            else -> ImageInfo.Usable(ImageFormat.QCOW2, virtualSize, null, fingerprint(bytes, size))
        }
    }

    private fun recognise(bytes: ByteArray, big: ByteBuffer): ImageProblem {
        fun startsWith(vararg values: Int) = values.indices.all { bytes[it] == values[it].toByte() }
        return when {
            startsWith(0x3A, 0xFF, 0x26, 0xED) -> ImageProblem.SPARSE_ANDROID
            startsWith(0x50, 0x4B) || startsWith(0x1F, 0x8B) || startsWith(0xFD, 0x37, 0x7A) ||
                startsWith(0x04, 0x22, 0x4D, 0x18) || startsWith(0x37, 0x7A, 0xBC, 0xAF) ||
                startsWith(0x28, 0xB5, 0x2F, 0xFD) || startsWith(0x42, 0x5A, 0x68) -> ImageProblem.COMPRESSED
            bytes.decodeToString(0, 8) == "ANDROID!" -> ImageProblem.BOOT_IMAGE
            big.getShort(510).toInt() and 0xFFFF == 0x55AA -> ImageProblem.WHOLE_DISK
            else -> ImageProblem.NOT_EXT4
        }
    }

    private fun fingerprint(header: ByteArray, size: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteBuffer.allocate(8).putLong(size).array())
        digest.update(header)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
