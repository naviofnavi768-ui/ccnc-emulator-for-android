package org.ccncemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DiskImageTest {
    /** A file that claims to be [size] bytes long but only has a header. */
    private class HeaderOnly(private val header: ByteArray, override val size: Long) : ByteSource {
        override fun read(offset: Long, length: Int): ByteArray {
            val start = minOf(offset, header.size.toLong()).toInt()
            return header.copyOfRange(start, minOf(header.size, start + length))
        }

        override fun close() = Unit
    }

    private fun ext4(blocks: Long, label: String = "", wide: Boolean = false) = ByteArray(65536).also { bytes ->
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).run {
            putInt(1024 + 0x04, blocks.toInt())
            putInt(1024 + 0x18, 2) // 4096 byte blocks
            putShort(1024 + 0x38, 0xEF53.toShort())
            if (wide) putInt(1024 + 0x60, 0x80)
            putInt(1024 + 0x150, (blocks shr 32).toInt())
        }
        label.toByteArray().copyInto(bytes, 1024 + 0x78)
    }

    private fun problemOf(header: ByteArray, size: Long = 1L shl 30) =
        (DiskImage.inspect(HeaderOnly(header, size)) as ImageInfo.Unusable).problem

    private fun bytes(vararg start: Int) = ByteArray(65536).also { start.forEachIndexed { i, value -> it[i] = value.toByte() } }

    @Test
    fun `accepts an ext4 image of the right size`() {
        val size = 3_000_000L * 4096
        val info = DiskImage.inspect(HeaderOnly(ext4(3_000_000, "rootfs"), size)) as ImageInfo.Usable
        assertEquals(ImageFormat.RAW, info.format)
        assertEquals(size, info.virtualSize)
        assertEquals("rootfs", info.label)
    }

    @Test
    fun `accepts trailing data after the file system`() {
        val info = DiskImage.inspect(HeaderOnly(ext4(1000), 1000L * 4096 + 512))
        assertEquals(1000L * 4096 + 512, (info as ImageInfo.Usable).virtualSize)
        assertEquals(null, info.label)
    }

    @Test
    fun `notices a copy that was cut off`() {
        val info = DiskImage.inspect(HeaderOnly(ext4(3_000_000), 4L * 1024 * 1024 * 1024 - 1)) as ImageInfo.Unusable
        assertEquals(ImageProblem.TRUNCATED, info.problem)
        assertEquals(3_000_000L * 4096, info.expectedSize)
    }

    @Test
    fun `reads block counts above 32 bits only when the file system uses them`() {
        val blocks = (1L shl 32) + 5
        assertEquals(blocks * 4096, (DiskImage.inspect(HeaderOnly(ext4(blocks, wide = true), 1000)) as ImageInfo.Unusable).expectedSize)
        assertEquals(5L * 4096, (DiskImage.inspect(HeaderOnly(ext4(blocks), 1000)) as ImageInfo.Unusable).expectedSize)
    }

    @Test
    fun `explains other kinds of files`() {
        assertEquals(ImageProblem.EMPTY, problemOf(ByteArray(0), 0))
        assertEquals(ImageProblem.COMPRESSED, problemOf(bytes(0x50, 0x4B, 3, 4)))
        assertEquals(ImageProblem.COMPRESSED, problemOf(bytes(0x1F, 0x8B)))
        assertEquals(ImageProblem.COMPRESSED, problemOf(bytes(0x28, 0xB5, 0x2F, 0xFD)))
        assertEquals(ImageProblem.SPARSE_ANDROID, problemOf(bytes(0x3A, 0xFF, 0x26, 0xED)))
        assertEquals(ImageProblem.BOOT_IMAGE, problemOf("ANDROID!".toByteArray().copyOf(65536)))
        assertEquals(ImageProblem.WHOLE_DISK, problemOf(ByteArray(65536).also { it[510] = 0x55; it[511] = 0xAA.toByte() }))
        assertEquals(ImageProblem.NOT_EXT4, problemOf(ByteArray(65536)))
    }

    @Test
    fun `accepts only self-contained qcow2 images`() {
        fun qcow2(backing: Long, encryption: Int) = ByteArray(65536).also {
            ByteBuffer.wrap(it).putInt(0, 0x514649FB).putLong(8, backing).putLong(24, 12L shl 30).putInt(32, encryption)
        }
        val info = DiskImage.inspect(HeaderOnly(qcow2(0, 0), 1L shl 20)) as ImageInfo.Usable
        assertEquals(ImageFormat.QCOW2, info.format)
        assertEquals(12L shl 30, info.virtualSize)
        assertEquals(ImageProblem.QCOW2_BACKING_FILE, problemOf(qcow2(512, 0)))
        assertEquals(ImageProblem.QCOW2_ENCRYPTED, problemOf(qcow2(0, 2)))
    }

    @Test
    fun `fingerprints differ between images`() {
        fun fingerprint(header: ByteArray, size: Long) = (DiskImage.inspect(HeaderOnly(header, size)) as ImageInfo.Usable).fingerprint
        val base = fingerprint(ext4(1000), 1000L * 4096)
        assertEquals(base, fingerprint(ext4(1000), 1000L * 4096))
        assertNotEquals(base, fingerprint(ext4(1000), 1000L * 4096 + 1))
        assertNotEquals(base, fingerprint(ext4(1000, "other"), 1000L * 4096))
    }
}
