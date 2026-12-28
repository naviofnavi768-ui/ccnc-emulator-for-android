package org.ccncemu.android.vm

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.ccncemu.core.ByteSource
import java.io.FileNotFoundException
import java.io.IOException

/** Reads a document through its descriptor without moving the position that others may use. */
class DescriptorSource(private val descriptor: ParcelFileDescriptor) : ByteSource {
    override val size: Long = descriptor.statSize

    override fun read(offset: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var filled = 0
        while (filled < length) {
            val count = try {
                Os.pread(descriptor.fileDescriptor, bytes, filled, length - filled, offset + filled)
            } catch (error: ErrnoException) {
                throw IOException(error)
            }
            if (count <= 0) break
            filled += count
        }
        return bytes.copyOf(filled)
    }

    override fun close() = descriptor.close()
}

object Documents {
    /**
     * Opens a document that QEMU can use as a disk.
     * Cloud storage may offer only a stream, which has no size and no positions.
     */
    @Throws(IOException::class)
    fun open(context: Context, uri: Uri): ParcelFileDescriptor {
        val descriptor = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (error: SecurityException) {
            throw FileNotFoundException(error.message)
        } ?: throw FileNotFoundException(uri.toString())
        try {
            Os.lseek(descriptor.fileDescriptor, 0, OsConstants.SEEK_CUR)
            if (descriptor.statSize < 0) throw NotSeekableException()
        } catch (_: ErrnoException) {
            descriptor.close()
            throw NotSeekableException()
        } catch (error: IOException) {
            descriptor.close()
            throw error
        }
        return descriptor
    }

    class NotSeekableException : IOException("the document is a stream")

    fun name(context: Context, uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString()
    }
}
