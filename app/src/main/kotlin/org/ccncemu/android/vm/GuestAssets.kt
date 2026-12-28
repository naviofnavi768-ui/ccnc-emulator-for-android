package org.ccncemu.android.vm

import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** The parts of the guest that belong to the app. */
class GuestAssets private constructor(private val context: Context, directory: File) {
    val kernel = File(directory, KERNEL)
    val initramfs = File(directory, INITRAMFS)
    val qemuData = File(directory, "qemu")

    /** The payload stays inside the package, which QEMU reads directly. Null if this build has none. */
    fun openPayload(): AssetFileDescriptor? = try {
        context.assets.openFd("guest/payload.img")
    } catch (_: FileNotFoundException) {
        null
    }

    companion object {
        private const val KERNEL = "kernel.img"
        private const val INITRAMFS = "initramfs.img"

        /** Unpacks what QEMU needs as files; once for every installed version of the app. */
        @Synchronized
        @Throws(IOException::class)
        fun prepare(context: Context): GuestAssets {
            val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            val parent = File(context.noBackupFilesDir, "guest")
            val directory = File(parent, installed.toString())
            if (!directory.isDirectory) {
                parent.deleteRecursively()
                val unfinished = File(parent, "unfinished")
                copy(context, "guest/$KERNEL", File(unfinished, KERNEL))
                copy(context, "guest/$INITRAMFS", File(unfinished, INITRAMFS))
                copy(context, "qemu/keymaps/en-us", File(unfinished, "qemu/keymaps/en-us"))
                if (!unfinished.renameTo(directory)) throw IOException("cannot create $directory")
            }
            return GuestAssets(context, directory)
        }

        private fun copy(context: Context, asset: String, target: File) {
            target.parentFile!!.mkdirs()
            context.assets.open(asset).use { source -> target.outputStream().use(source::copyTo) }
        }
    }
}
