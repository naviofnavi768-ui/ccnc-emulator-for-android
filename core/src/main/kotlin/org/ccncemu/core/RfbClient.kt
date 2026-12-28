package org.ccncemu.core

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue

/** Receives the guest's sound: interleaved signed 16-bit little-endian samples. */
interface AudioSink {
    fun begin(sampleRate: Int, channels: Int)
    fun write(samples: ByteArray, length: Int)
    fun end()
}

/** Everything the QEMU keyboard needs to know about a key. */
data class Key(val keysym: Int, val scancode: Int)

/**
 * Remote framebuffer (VNC) client for QEMU's built-in server on a local socket.
 *
 * Only what that server offers without compression, which would cost more time than it saves when
 * both ends share the memory of one device: raw rectangles, resizing, and QEMU's extensions for
 * key codes and sound.
 */
class RfbClient(
    input: InputStream,
    private val output: OutputStream,
    private val screen: Framebuffer,
    private val audio: AudioSink? = null,
) {
    private val input = DataInputStream(input.buffered(64 * 1024))
    private val outbox = LinkedBlockingQueue<ByteArray>()
    private var row = ByteArray(0)
    private var samples = ByteArray(0)
    private var audioRunning = false
    @Volatile private var extendedKeys = false
    @Volatile private var visible = true
    @Volatile private var connected = false

    /** Handles the connection until it ends; call it on a thread of its own. */
    fun run() {
        handshake()
        val writer = Thread(::writeMessages, "ccnc-vnc-writer").apply { isDaemon = true; start() }
        try {
            connected = true
            send(setPixelFormat())
            send(setEncodings())
            requestUpdate(incremental = false)
            while (true) {
                when (val type = input.read()) {
                    -1 -> return
                    0 -> framebufferUpdate()
                    2 -> Unit // bell
                    3 -> { input.skipFully(3); input.skipFully(input.readInt()) } // clipboard
                    255 -> qemuMessage()
                    else -> throw IOException("unknown VNC message $type")
                }
            }
        } finally {
            connected = false
            writer.interrupt()
            if (audioRunning) audio?.end()
        }
    }

    /** While hidden, the server neither encodes nor sends pictures. */
    fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (value && connected) requestUpdate(incremental = false)
    }

    /** [buttons] is a bit mask; bit 0 is a touch or the left mouse button. */
    fun pointer(x: Int, y: Int, buttons: Int) = send(
        message(6) {
            put(5)
            put(buttons.toByte())
            putShort(x.coerceIn(0, maxOf(0, screen.width - 1)).toShort())
            putShort(y.coerceIn(0, maxOf(0, screen.height - 1)).toShort())
        },
    )

    fun key(key: Key, down: Boolean) {
        val state = if (down) 1 else 0
        if (extendedKeys) {
            send(message(12) { put(255.toByte()); put(0); putShort(state.toShort()); putInt(key.keysym); putInt(key.scancode) })
        } else {
            send(message(8) { put(4); put(state.toByte()); putShort(0); putInt(key.keysym) })
        }
    }

    private fun handshake() {
        val version = ByteArray(12).also(input::readFully).decodeToString()
        if (!version.startsWith("RFB ")) throw IOException("not a VNC server")
        output.write("RFB 003.008\n".toByteArray())
        val types = ByteArray(input.readUnsignedByte()).also(input::readFully)
        if (types.isEmpty()) throw IOException("VNC server refused: ${reason()}")
        if (SECURITY_NONE !in types) throw IOException("VNC server asks for a password")
        output.write(byteArrayOf(SECURITY_NONE))
        if (input.readInt() != 0) throw IOException("VNC server refused: ${reason()}")
        output.write(byteArrayOf(1)) // shared
        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        input.skipFully(16)
        input.skipFully(input.readInt())
        screen.resize(width, height)
    }

    private fun reason() = ByteArray(input.readInt().coerceIn(0, 1000)).also(input::readFully).decodeToString()

    /** 32 bits per pixel, which read as little-endian integers are 0x00RRGGBB. */
    private fun setPixelFormat() = message(20) {
        put(0); put(0); put(0); put(0)
        put(32); put(24); put(0); put(1)
        putShort(255); putShort(255); putShort(255)
        put(16); put(8); put(0)
    }

    private fun setEncodings(): ByteArray {
        val encodings = listOfNotNull(
            ENCODING_RAW, ENCODING_DESKTOP_SIZE, ENCODING_POINTER_MODE, ENCODING_EXTENDED_KEYS,
            ENCODING_AUDIO.takeIf { audio != null },
        )
        return message(4 + 4 * encodings.size) {
            put(2); put(0)
            putShort(encodings.size.toShort())
            encodings.forEach(::putInt)
        }
    }

    private fun requestUpdate(incremental: Boolean) {
        send(message(10) {
            put(3)
            put(if (incremental) 1 else 0)
            putShort(0); putShort(0)
            putShort(screen.width.toShort()); putShort(screen.height.toShort())
        })
    }

    private fun framebufferUpdate() {
        input.skipFully(1)
        var pictures = 0
        repeat(input.readUnsignedShort()) {
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val width = input.readUnsignedShort()
            val height = input.readUnsignedShort()
            when (val encoding = input.readInt()) {
                ENCODING_RAW -> { rawRectangle(Region(x, y, x + width, y + height)); pictures++ }
                ENCODING_DESKTOP_SIZE -> { screen.resize(width, height); pictures++ }
                ENCODING_POINTER_MODE -> Unit // x is 1 for absolute positions; the guest always has a tablet
                ENCODING_EXTENDED_KEYS -> extendedKeys = true
                ENCODING_AUDIO -> startAudio()
                else -> throw IOException("unexpected VNC encoding $encoding")
            }
        }
        if (pictures > 0) screen.finishUpdate()
        if (visible) requestUpdate(incremental = true)
    }

    private fun rawRectangle(region: Region) {
        if (region.width == 0 || region.height == 0) return
        val rowBytes = region.width * 4
        // Take a block of rows at a time so that the screen is not locked while data is missing.
        val rowsPerBlock = maxOf(1, BLOCK_BYTES / rowBytes)
        if (row.size < rowsPerBlock * rowBytes) row = ByteArray(rowsPerBlock * rowBytes)
        val source = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
        var top = region.top
        while (top < region.bottom) {
            val rows = minOf(rowsPerBlock, region.bottom - top)
            input.readFully(row, 0, rows * rowBytes)
            screen.update(Region(region.left, top, region.right, top + rows)) { pixels, stride ->
                source.position(0)
                for (line in 0 until rows) {
                    val start = (top + line) * stride + region.left
                    source.get(pixels, start, region.width)
                    for (index in start until start + region.width) pixels[index] = pixels[index] or Framebuffer.OPAQUE
                }
            }
            top += rows
        }
    }

    private fun startAudio() {
        send(message(10) {
            put(255.toByte()); put(1); putShort(2)
            put(FORMAT_S16); put(AUDIO_CHANNELS.toByte()); putInt(AUDIO_RATE)
        })
        send(message(4) { put(255.toByte()); put(1); putShort(0) })
    }

    private fun qemuMessage() {
        val kind = input.readUnsignedByte()
        if (kind != 1) throw IOException("unknown QEMU message $kind")
        when (val operation = input.readUnsignedShort()) {
            0 -> { audioRunning = false; audio?.end() }
            1 -> { audioRunning = true; audio?.begin(AUDIO_RATE, AUDIO_CHANNELS) }
            2 -> {
                val size = input.readInt()
                if (size !in 0..MAX_AUDIO_BYTES) throw IOException("implausible sound packet of $size bytes")
                if (samples.size < size) samples = ByteArray(size)
                input.readFully(samples, 0, size)
                audio?.write(samples, size)
            }
            else -> throw IOException("unknown QEMU sound message $operation")
        }
    }

    private fun send(message: ByteArray) {
        if (connected) outbox.add(message)
    }

    private fun writeMessages() {
        try {
            while (true) {
                output.write(outbox.take())
                if (outbox.isEmpty()) output.flush()
            }
        } catch (_: InterruptedException) {
        } catch (_: IOException) {
            // The reading side notices the end of the connection as well.
        }
    }

    private inline fun message(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).apply(fill).array()

    private fun DataInputStream.skipFully(count: Int) {
        var left = count
        while (left > 0) {
            val skipped = skipBytes(left)
            if (skipped == 0) { readByte(); left-- } else left -= skipped
        }
    }

    companion object {
        private const val SECURITY_NONE: Byte = 1
        private const val ENCODING_RAW = 0
        private const val ENCODING_DESKTOP_SIZE = -223
        private const val ENCODING_POINTER_MODE = -257
        private const val ENCODING_EXTENDED_KEYS = -258
        private const val ENCODING_AUDIO = -259
        private const val FORMAT_S16: Byte = 3
        private const val AUDIO_CHANNELS = 2
        private const val AUDIO_RATE = 48000
        private const val MAX_AUDIO_BYTES = 1 shl 20
        private const val BLOCK_BYTES = 256 * 1024
    }
}
