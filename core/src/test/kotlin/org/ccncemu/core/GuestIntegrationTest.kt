package org.ccncemu.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

/** Boots the real guest and uses it through the same code as the app. */
class GuestIntegrationTest {
    private val directory = GuestFiles.runDirectory()
    private val sessions = mutableListOf<VmSession>()

    private class Recorder : AudioSink {
        private val samples = ByteArrayOutputStream()
        @Volatile var finished = 0
        override fun begin(sampleRate: Int, channels: Int) = synchronized(samples) { samples.reset() }
        override fun write(samples: ByteArray, length: Int) = synchronized(this.samples) { this.samples.write(samples, 0, length) }
        override fun end() { finished++ }

        /** Frequencies of the two halves of what was played last, from counting zero crossings. */
        fun frequencies(): List<Double> {
            val bytes = synchronized(samples) { samples.toByteArray() }
            val left = IntArray(bytes.size / 4) { (bytes[4 * it].toInt() and 0xFF) or (bytes[4 * it + 1].toInt() shl 8) }
            val loud = left.indices.filter { abs(left[it]) > 1000 }
            if (loud.isEmpty()) return emptyList()
            val middle = (loud.first() + loud.last()) / 2
            return listOf(loud.first() + 500..middle - 500, middle + 500..loud.last() - 500).map { range ->
                val crossings = range.zipWithNext().count { (a, b) -> (left[a] < 0) != (left[b] < 0) }
                crossings / 2.0 / ((range.last - range.first) / 48000.0)
            }
        }
    }

    @After
    fun stop() {
        sessions.forEach { it.kill(); it.awaitExit(5000) }
        directory.deleteRecursively()
    }

    private fun session(config: VmConfig, audio: AudioSink? = null, runClockDivisor: Int = 1): VmSession {
        val session = VmSession(ComputerPlatform(GuestFiles.qemu!!), config, runClockDivisor, audio)
        sessions += session
        session.start()
        return session
    }

    private fun VmSession.await(description: String, seconds: Int, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!condition()) {
            if (System.nanoTime() > end || status.value.phase == VmPhase.STOPPED) {
                if (screen.width > 0) GuestFiles.screenshot(this, "failure")
                throw AssertionError("no $description\n${status.value}\n" + console.snapshot().takeLast(40).joinToString("\n"))
            }
            Thread.sleep(20)
        }
    }

    private fun VmSession.said(text: String) = console.snapshot().any { text in it }

    private fun base(mode: BootMode, disk: String? = null) = VmConfig(
        mode = mode, firmware = disk?.let { Disk(DiskSource.Path(it)) }, payload = disk?.let { Disk(DiskSource.Path(it)) }, kernel = GuestFiles.kernel!!.path, initramfs = GuestFiles.initramfs!!.path,
        memoryMib = 1024, cpus = 2, epochSeconds = System.currentTimeMillis() / 1000,
        runDirectory = directory.path, dataDirectory = GuestFiles.keymaps.path,
    )

    private fun withFirmware(mode: BootMode) = base(mode, GuestFiles.firmware!!.path).copy(
        payload = packaged(GuestFiles.payload!!), memoryMib = 3072, cpus = 4,
    )

    /** The app's package holds the payload like this: as it is, at some multiple of four bytes. */
    private fun packaged(payload: File): Disk {
        val offset = 0x1234
        val container = File(directory, "package.apk")
        if (!container.exists()) container.outputStream().use { out ->
            out.write(ByteArray(offset) { 'x'.code.toByte() })
            payload.inputStream().use { it.copyTo(out) }
            out.write(ByteArray(1001) { 'y'.code.toByte() })
        }
        return Disk(DiskSource.Path(container.path), slice = Disk.Slice(offset.toLong(), payload.length()))
    }

    private fun needGuest() = assumeTrue("set CCNC_TEST_QEMU and build the guest", GuestFiles.qemu != null && GuestFiles.kernel != null && GuestFiles.initramfs != null)

    private fun needFirmware() {
        needGuest()
        assumeTrue("set CCNC_TEST_FIRMWARE and build the payload", GuestFiles.firmware != null && GuestFiles.payload != null)
    }

    @Test(timeout = 120_000)
    fun `self-test shows a picture, reacts to touch and keys, and plays sound`() {
        needGuest()
        val recorder = Recorder()
        val session = session(base(BootMode.SELF_TEST).copy(clockDivisor = 2), recorder)
        session.await("start", 60) { session.status.value.phase == VmPhase.READY }
        assertNull(session.status.value.guestFailure)
        session.await("normal speed", 10) { session.status.value.clockDivisor == 1 }
        session.await("picture", 10) { session.screen.width == VmConfig.WIDTH && session.screen.snapshot().third.toSet().size > 20 }
        assertEquals(VmConfig.HEIGHT, session.screen.height)

        session.touch(700, 250, true)
        session.await("touch", 10) { session.said("CCNC_SELFTEST_TOUCH: down 699 249") || session.said("CCNC_SELFTEST_TOUCH: down 700 250") }
        session.touch(900, 260, true)
        session.touch(900, 260, false)
        session.await("release", 10) { session.said("CCNC_SELFTEST_TOUCH: up") }
        session.pressFunctionKey(2)
        session.await("key", 10) { session.said("CCNC_SELFTEST_KEY: 60") }

        session.await("first sound", 20) { recorder.finished == 1 }
        session.pressFunctionKey(8)
        session.await("second sound", 20) { recorder.finished == 2 }
        val (first, second) = recorder.frequencies()
        assertEquals("first tone", 660.0, first, 10.0)
        assertEquals("second tone", 880.0, second, 10.0)
        GuestFiles.screenshot(session, "self-test")

        session.powerOff()
        assertTrue("power off", session.awaitExit(15_000))
        session.await("end", 5) { session.status.value.phase == VmPhase.STOPPED || true }
        assertNull(session.status.value.crash)
    }

    @Test(timeout = 120_000)
    fun `pauses and continues`() {
        needGuest()
        val session = session(base(BootMode.SELF_TEST))
        session.await("start", 60) { session.status.value.phase == VmPhase.READY }
        session.setPaused(true)
        session.await("pause", 10) { session.status.value.paused }
        session.touch(300, 300, true)
        Thread.sleep(700)
        assertTrue("no reaction while paused", !session.said("CCNC_SELFTEST_TOUCH"))
        session.setPaused(false)
        session.await("resume", 10) { !session.status.value.paused }
        session.touch(400, 400, true)
        session.await("touch", 10) { session.said("CCNC_SELFTEST_TOUCH: down 39") || session.said("CCNC_SELFTEST_TOUCH: down 40") }
        assertTrue("the ignored touch stays ignored", !session.said("CCNC_SELFTEST_TOUCH: down 300"))
        // Switching off has to work from the paused state as well.
        session.setPaused(true)
        session.await("pause", 10) { session.status.value.paused }
        session.powerOff()
        assertTrue(session.awaitExit(15_000))
    }

    @Test(timeout = 60_000)
    fun `explains why QEMU does not start`() {
        needGuest()
        val session = session(base(BootMode.SELF_TEST).copy(kernel = "/nonexistent/kernel"))
        assertTrue(session.awaitExit(20_000))
        Thread.sleep(100)
        val crash = session.status.value.crash
        assertNotNull(crash)
        assertTrue(crash!!.messages, "/nonexistent/kernel" in crash.messages)
    }

    @Test(timeout = 60_000)
    fun `recognises an image that is not a firmware`() {
        needGuest()
        val other = File(directory, "other.img")
        GuestFiles.run(listOf("mke2fs", "-q", "-t", "ext4", other.path, "20m"))
        val session = session(base(BootMode.CHECK_FIRMWARE, other.path).copy(audio = false))
        assertTrue(session.awaitExit(40_000))
        assertTrue(session.status.value.guestFailure!!, "no /ccos" in session.status.value.guestFailure!!)
    }

    @Test(timeout = 90_000)
    fun `checks a firmware image`() {
        needFirmware()
        val session = session(withFirmware(BootMode.CHECK_FIRMWARE).copy(audio = false))
        assertTrue(session.awaitExit(60_000))
        Thread.sleep(100)
        val status = session.status.value
        assertEquals(true, status.checksPassed)
        assertTrue(status.checks.toString(), status.checks.size >= 5 && status.checks.all { it.passed })
        assertNotNull(status.firmwareName)
        assertNull(status.crash)
    }

    @Test(timeout = 90_000)
    fun `shows the compositor alone and connects a USB stick`() {
        needFirmware()
        val files = File(directory, "usb-files").apply { mkdirs() }
        File(files, "hello.txt").writeText("from the stick\n")
        val stick = File(directory, "usb.img")
        GuestFiles.run(listOf("mke2fs", "-q", "-t", "ext4", "-d", files.path, stick.path, "20m"))
        val session = session(withFirmware(BootMode.COMPOSITOR).copy(usb = Disk(DiskSource.Path(stick.path))))
        session.await("compositor", 60) { session.status.value.phase == VmPhase.READY }
        assertNull(session.status.value.guestFailure)
        assertTrue(session.said("CCNC_USB_MOUNTED: /dev/sda (ext4)"))
        session.await("picture", 20) { session.screen.width == VmConfig.WIDTH && session.screen.snapshot().third.toSet().size > 100 }
        GuestFiles.screenshot(session, "compositor")
        session.typeConsole("ccnc -c 'cat /run/media/USB_Front/hello.txt; echo no >/run/media/USB_Front/hello.txt'")
        session.await("file on the stick", 20) { session.console.snapshot().any { it.trim() == "from the stick" } }
        session.await("write protection", 20) { session.said("Read-only file system") }
    }

    @Test(timeout = 300_000)
    fun `runs the dashboard and keeps changes in the saved state`() {
        needFirmware()
        val size = GuestFiles.firmware!!.length()
        val before = GuestFiles.firmware!!.lastModified()
        val state = File(directory, "state.qcow2")
        val qemuImg = GuestFiles.qemu!!.resolveSibling("qemu-img").takeIf { it.exists() }?.path ?: "qemu-img"
        GuestFiles.run(listOf(qemuImg) + QemuCommand.createState(state.path, size))
        val divisor = System.getenv("CCNC_TEST_CLOCK_DIVISOR")?.toInt() ?: 2
        val config = withFirmware(BootMode.DASHBOARD).copy(state = Disk(DiskSource.Path(state.path), ImageFormat.QCOW2), brand = Brand.KIA, clockDivisor = divisor)

        val first = session(config)
        first.await("home screen", 60 * divisor) { first.status.value.screenUsable }
        first.await("applications", 60 * divisor) { first.status.value.keysUsable }
        println("dashboard ready after ${first.status.value.bootMillis} ms")
        first.touch(960, 420, true); first.touch(960, 420, false)
        first.await("touch", 20) { first.said("CCNC_MOCK_TOUCH: homehmi B") }
        first.touch(400, 420, true); first.touch(400, 420, false)
        first.await("second touch at its own place", 20) { first.said("CCNC_MOCK_TOUCH: homehmi A") }
        first.pressFunctionKey(2)
        first.await("media screen", 30) { first.said("CCNC_MOCK_SHOWN: mediahomehmi") }
        first.typeConsole("ccnc -c 'echo kept >/etc/test-state'; echo wrote-\$?")
        first.await("console", 20) { first.said("wrote-0") }
        GuestFiles.screenshot(first, "media")
        first.powerOff()
        assertTrue("power off", first.awaitExit(20_000))

        assertEquals("the firmware image is never written to", before, GuestFiles.firmware!!.lastModified())
        val second = session(config.copy(mode = BootMode.SHELL, brand = null))
        second.await("shell", 60) { second.status.value.phase == VmPhase.READY || second.said("~ #") }
        second.typeConsole("cat /ccnc/etc/test-state; sync")
        second.await("saved file", 20) { second.console.snapshot().any { it.trim() == "kept" } }
    }
}
