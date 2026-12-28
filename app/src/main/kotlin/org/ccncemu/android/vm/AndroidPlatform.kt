package org.ccncemu.android.vm

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.ccncemu.core.Connection
import org.ccncemu.core.GuestProcess
import org.ccncemu.core.VmPlatform
import java.io.File
import java.io.IOException

/** Runs the QEMU inside this app's package. [files] are passed on to it and then closed here. */
class AndroidPlatform(context: Context, private val files: List<ParcelFileDescriptor> = emptyList()) : VmPlatform {
    private val programs = File(context.applicationInfo.nativeLibraryDir)

    override fun startQemu(arguments: List<String>): GuestProcess = try {
        NativeProcess.start(listOf(File(programs, "libqemu-system-aarch64.so").path) + arguments, files)
    } finally {
        files.forEach { it.close() }
    }

    override fun connect(path: String): Connection {
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM))
        } catch (error: IOException) {
            socket.close()
            throw error
        }
        return object : Connection {
            override val input = socket.inputStream
            override val output = socket.outputStream
            override fun close() = socket.close()
        }
    }

    override fun nowMillis() = SystemClock.elapsedRealtime()

    /** Runs qemu-img to its end. */
    @Throws(IOException::class)
    fun runQemuImg(arguments: List<String>) {
        val process = NativeProcess.start(listOf(File(programs, "libqemu-img.so").path) + arguments)
        process.input.close()
        val messages = process.errors.bufferedReader().readText()
        process.output.close()
        val exitCode = process.waitFor()
        if (exitCode != 0) throw IOException("qemu-img: ${messages.trim()} ($exitCode)")
    }
}
