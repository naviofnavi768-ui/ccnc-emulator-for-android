package org.ccncemu.core

import java.awt.image.BufferedImage
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** Runs a QEMU made for this computer. */
class ComputerPlatform(private val qemu: File) : VmPlatform {
    override fun startQemu(arguments: List<String>): GuestProcess {
        val process = ProcessBuilder(listOf(qemu.path) + arguments).start()
        return object : GuestProcess {
            override val input: OutputStream = process.outputStream
            override val output: InputStream = process.inputStream
            override val errors: InputStream = process.errorStream
            override fun waitFor() = process.waitFor().let { if (it > 128) 128 - it else it }
            override fun kill() { process.destroyForcibly() }
        }
    }

    override fun connect(path: String): Connection {
        val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            channel.connect(UnixDomainSocketAddress.of(path))
        } catch (error: Exception) {
            channel.close()
            throw error
        }
        return object : Connection {
            override val input: InputStream = Channels.newInputStream(channel)
            // Reading and writing at the same time must not share the stream's lock.
            override val output = object : OutputStream() {
                override fun write(value: Int) = write(byteArrayOf(value.toByte()))
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    val buffer = java.nio.ByteBuffer.wrap(bytes, offset, length)
                    while (buffer.hasRemaining()) channel.write(buffer)
                }
            }
            override fun close() = channel.close()
        }
    }

    override fun nowMillis() = System.nanoTime() / 1_000_000
}

/** Files that the integration tests need; a test is skipped when they are missing. */
object GuestFiles {
    private fun file(variable: String) = System.getenv(variable)?.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.exists() }
    private fun asset(name: String) = File(System.getProperty("ccnc.guest.assets"), name).takeIf { it.exists() }

    val qemu = file("CCNC_TEST_QEMU")
    val firmware = file("CCNC_TEST_FIRMWARE")
    val payload = file("CCNC_TEST_PAYLOAD") ?: asset("payload.img")
    val kernel = asset("kernel.img")
    val initramfs = asset("initramfs.img")
    val keymaps = File(System.getProperty("ccnc.guest.assets")).resolveSibling("qemu")

    fun screenshot(session: VmSession, name: String) {
        val (width, height, pixels) = session.screen.snapshot()
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, width, height, pixels, 0, width)
        val directory = File(System.getProperty("ccnc.screenshots")).apply { mkdirs() }
        ImageIO.write(image, "png", File(directory, "$name.png"))
    }

    /** Unix socket names are limited to about 100 characters, so use a short directory. */
    fun runDirectory(): File = Files.createTempDirectory("ccnc").toFile()

    fun run(command: List<String>) {
        val process = ProcessBuilder(command).inheritIO().start()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "failed: $command" }
    }
}
