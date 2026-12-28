package org.ccncemu.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Plays the server's part of the conversation. */
class RfbClientTest {
    private val fromServer = PipedOutputStream()
    private val toServer = PipedInputStream(1 shl 16)
    private val server = DataOutputStream(fromServer)
    private val client = DataInputStream(toServer)
    private val screen = Framebuffer()
    private val sound = ByteArrayOutputStream()
    private val soundEvents = mutableListOf<String>()
    private val sink = object : AudioSink {
        override fun begin(sampleRate: Int, channels: Int) { soundEvents += "begin $sampleRate $channels" }
        override fun write(samples: ByteArray, length: Int) = sound.write(samples, 0, length)
        override fun end() { soundEvents += "end" }
    }
    private val rfb = RfbClient(PipedInputStream(fromServer, 1 shl 16), PipedOutputStream(toServer), screen, sink)
    private val result = CompletableFuture<Throwable?>()

    private fun start() = Thread {
        result.complete(runCatching { rfb.run() }.exceptionOrNull())
    }.apply { isDaemon = true; start() }

    private fun serverHandshake(width: Int, height: Int) {
        server.writeBytes("RFB 003.008\n")
        assertEquals("RFB 003.008\n", ByteArray(12).also(client::readFully).decodeToString())
        server.write(byteArrayOf(1, 1))
        assertEquals(1, client.read())
        server.writeInt(0)
        assertEquals(1, client.read())
        server.writeShort(width); server.writeShort(height)
        server.write(ByteArray(16))
        server.writeInt(4); server.writeBytes("QEMU")
        server.flush()
        // SetPixelFormat
        assertEquals(0, client.read())
        client.skipBytes(3)
        assertArrayEquals(
            byteArrayOf(32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0),
            ByteArray(13).also(client::readFully),
        )
        client.skipBytes(3)
        // SetEncodings
        assertEquals(2, client.read())
        client.read()
        val encodings = List(client.readUnsignedShort()) { client.readInt() }
        assertTrue(encodings.containsAll(listOf(0, -223, -258, -259)))
        assertEquals(UpdateRequest(false, width, height), updateRequest())
    }

    private data class UpdateRequest(val incremental: Boolean, val width: Int, val height: Int)

    private fun updateRequest(): UpdateRequest {
        assertEquals(3, client.read())
        val incremental = client.readBoolean()
        assertEquals(0, client.readInt())
        return UpdateRequest(incremental, client.readUnsignedShort(), client.readUnsignedShort())
    }

    private fun update(vararg rectangles: () -> Unit) {
        server.write(byteArrayOf(0, 0))
        server.writeShort(rectangles.size)
        rectangles.forEach { it() }
        server.flush()
    }

    private fun rectangle(x: Int, y: Int, width: Int, height: Int, encoding: Int, vararg pixels: Int) = {
        listOf(x, y, width, height).forEach(server::writeShort)
        server.writeInt(encoding)
        pixels.forEach { server.writeInt(Integer.reverseBytes(it)) }
    }

    @Test(timeout = 20_000)
    fun `receives pictures and reports only the changed part`() {
        start()
        serverHandshake(4, 3)
        update(rectangle(0, 0, 4, 3, 0, *IntArray(12) { it }))
        assertEquals(UpdateRequest(true, 4, 3), updateRequest())
        assertTrue(screen.consume(0) { pixels, width, height, damage ->
            assertEquals(4 to 3, width to height)
            assertEquals(Region(0, 0, 4, 3), damage)
            assertArrayEquals(IntArray(12) { it or Framebuffer.OPAQUE }, pixels)
        })
        assertTrue(!screen.consume(0) { _, _, _, _ -> })

        update(rectangle(1, 0, 2, 1, 0, 0x112233, 0x445566), rectangle(3, 2, 1, 1, 0, 0x778899))
        updateRequest()
        screen.consume(1000) { pixels, _, _, damage ->
            assertEquals(Region(1, 0, 4, 3), damage)
            assertEquals(0xFF112233.toInt(), pixels[1])
            assertEquals(0xFF445566.toInt(), pixels[2])
            assertEquals(0xFF778899.toInt(), pixels[11])
            assertEquals(7 or Framebuffer.OPAQUE, pixels[7])
        }
        assertEquals(2L, screen.updates)
    }

    @Test(timeout = 20_000)
    fun `follows a change of the screen size`() {
        start()
        serverHandshake(4, 3)
        update(rectangle(0, 0, 6, 2, -223))
        assertEquals(UpdateRequest(true, 6, 2), updateRequest())
        assertEquals(6 to 2, screen.width to screen.height)
    }

    @Test(timeout = 20_000)
    fun `transfers sound once the server offers it`() {
        start()
        serverHandshake(4, 3)
        update(rectangle(0, 0, 4, 3, -259))
        assertArrayEquals(byteArrayOf(255.toByte(), 1, 0, 2, 3, 2, 0, 0, 0xBB.toByte(), 0x80.toByte()), ByteArray(10).also(client::readFully))
        assertArrayEquals(byteArrayOf(255.toByte(), 1, 0, 0), ByteArray(4).also(client::readFully))
        updateRequest()
        server.write(byteArrayOf(255.toByte(), 1, 0, 1))
        server.write(byteArrayOf(255.toByte(), 1, 0, 2, 0, 0, 0, 4, 9, 8, 7, 6))
        server.write(byteArrayOf(255.toByte(), 1, 0, 0))
        server.close()
        assertEquals(null, result.get(5, TimeUnit.SECONDS))
        assertEquals(listOf("begin 48000 2", "end"), soundEvents)
        assertArrayEquals(byteArrayOf(9, 8, 7, 6), sound.toByteArray())
    }

    @Test(timeout = 20_000)
    fun `sends touches and keys`() {
        start()
        serverHandshake(4, 3)
        rfb.key(Key(0xFFBE, 0x3B), true)
        assertArrayEquals(byteArrayOf(4, 1, 0, 0, 0, 0, 0xFF.toByte(), 0xBE.toByte()), ByteArray(8).also(client::readFully))
        update(rectangle(0, 0, 4, 3, -258))
        updateRequest()
        rfb.key(Key(0xFFBE, 0x3B), false)
        assertArrayEquals(
            byteArrayOf(255.toByte(), 0, 0, 0, 0, 0, 0xFF.toByte(), 0xBE.toByte(), 0, 0, 0, 0x3B), ByteArray(12).also(client::readFully),
        )
        rfb.pointer(2, 99, 1)
        assertArrayEquals(byteArrayOf(5, 1, 0, 2, 0, 2), ByteArray(6).also(client::readFully))
    }

    @Test(timeout = 20_000)
    fun `asks for no pictures while hidden`() {
        start()
        serverHandshake(4, 3)
        rfb.setVisible(false)
        update(rectangle(0, 0, 1, 1, 0, 1))
        // Without the update request in between, the next message is the pointer's.
        while (screen.updates == 0L) Thread.sleep(5)
        rfb.pointer(0, 0, 0)
        assertEquals(5, client.read())
        client.skipBytes(5)
        rfb.setVisible(true)
        assertEquals(UpdateRequest(false, 4, 3), updateRequest())
    }

    @Test(timeout = 20_000)
    fun `ends with an error when the server misbehaves`() {
        start()
        serverHandshake(4, 3)
        update(rectangle(3, 0, 2, 1, 0, 1, 2))
        assertTrue(result.get(5, TimeUnit.SECONDS) is IllegalArgumentException)
    }

    @Test(timeout = 20_000)
    fun `reports a refused connection`() {
        server.writeBytes("RFB 003.008\n")
        server.writeByte(0); server.writeInt(4); server.writeBytes("busy")
        val error = assertThrows(IOException::class.java) { rfb.run() }
        assertEquals("VNC server refused: busy", error.message)
    }
}
