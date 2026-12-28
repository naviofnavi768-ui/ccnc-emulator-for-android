package org.ccncemu.android.vm

import android.os.ParcelFileDescriptor
import android.system.Os
import org.ccncemu.core.GuestProcess
import java.io.IOException

/** A child process that inherits open files; see native/launcher/launcher.c. */
class NativeProcess private constructor(private val pid: Int, pipes: IntArray) : GuestProcess {
    override val input = ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.adoptFd(pipes[0]))
    override val output = ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(pipes[1]))
    override val errors = ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(pipes[2]))
    private val lock = Any()
    private var over = false

    override fun waitFor(): Int {
        await(pid)
        synchronized(lock) {
            over = true
            return reap(pid)
        }
    }

    override fun kill() = synchronized(lock) {
        if (!over) kill(pid)
    }

    companion object {
        init {
            System.loadLibrary("ccnc-launcher")
        }

        /** [files] become descriptors 3, 4, … of the new process and stay open here. */
        @Throws(IOException::class)
        fun start(command: List<String>, files: List<ParcelFileDescriptor> = emptyList()): NativeProcess {
            val pipes = IntArray(3)
            val pid = spawn(command.toTypedArray(), IntArray(files.size) { files[it].fd }, pipes)
            if (pid < 0) throw IOException("cannot start ${command[0].substringAfterLast('/')}: ${Os.strerror(-pid)}")
            return NativeProcess(pid, pipes)
        }

        @JvmStatic private external fun spawn(command: Array<String>, files: IntArray, pipes: IntArray): Int
        @JvmStatic private external fun await(pid: Int)
        @JvmStatic private external fun reap(pid: Int): Int
        @JvmStatic private external fun kill(pid: Int)
    }
}
