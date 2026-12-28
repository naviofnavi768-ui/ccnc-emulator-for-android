package org.ccncemu.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QemuCommandTest {
    private val dashboard = VmConfig(
        mode = BootMode.DASHBOARD, kernel = "/a/kernel.img", initramfs = "/a/initramfs.img",
        payload = Disk(DiskSource.Path("/a/payload.img")), firmware = Disk(DiskSource.Descriptor(1)),
        state = Disk(DiskSource.Path("/s/state.qcow2")), usb = Disk(DiskSource.Descriptor(2)),
        brand = Brand.KIA, memoryMib = 3072, cpus = 6, clockDivisor = 4, epochSeconds = 1_700_000_000, runDirectory = "/run,1",
    )

    private fun List<String>.values(option: String) = windowed(2).filter { it[0] == option }.map { it[1] }
    private fun blockdevs(config: VmConfig) =
        QemuCommand.build(config).values("-blockdev").map(::JSONObject).associateBy { it.getString("node-name") }

    @Test
    fun `passes documents as descriptors and never opens the firmware for writing`() {
        val command = QemuCommand.build(dashboard)
        assertEquals(listOf("fd=3,set=1", "fd=4,set=2"), command.values("-add-fd"))
        val nodes = blockdevs(dashboard)
        assertEquals("/dev/fdset/1", nodes.getValue("firmware-file").getString("filename"))
        assertEquals("/dev/fdset/2", nodes.getValue("usb-file").getString("filename"))
        listOf("firmware", "firmware-file", "payload", "payload-file", "usb", "usb-file").forEach {
            assertTrue(it, nodes.getValue(it).getBoolean("read-only"))
        }
        assertFalse(nodes.getValue("state-file").getBoolean("read-only"))
        assertEquals("firmware", nodes.getValue("state").getString("backing"))
    }

    @Test
    fun `uses only a part of the app's package`() {
        val slice = Disk(DiskSource.Path("/data/app/base.apk"), slice = Disk.Slice(4096, 512 * 1000))
        val node = blockdevs(dashboard.copy(payload = slice)).getValue("payload")
        assertEquals(4096, node.getLong("offset"))
        assertEquals(512_000, node.getLong("size"))
    }

    @Test
    fun `describes the mode to the guest`() {
        assertEquals(
            listOf(
                "console=ttyAMA0", "rdinit=/init", "loglevel=4", "panic=0", "ccnc.epoch=1700000000",
                "ccnc.gui=ccnc", "ccnc.brand=kia", "ccnc.state=1", "ccnc.usb=1", "ccnc.audio=1",
            ),
            QemuCommand.kernelCommandLine(dashboard),
        )
        val check = QemuCommand.kernelCommandLine(dashboard.copy(mode = BootMode.CHECK_FIRMWARE, brand = null, state = null, usb = null, audio = false))
        assertEquals("ccnc.smoke=1", check.last())
    }

    @Test
    fun `starts without any firmware for the self-test only`() {
        val selfTest = dashboard.copy(mode = BootMode.SELF_TEST, firmware = null, payload = null, state = null, usb = null)
        assertEquals(emptyMap<String, JSONObject>(), blockdevs(selfTest))
        assertThrows(IllegalArgumentException::class.java) { dashboard.copy(firmware = null) }
    }

    @Test
    fun `leaves out the screen where there is nothing to see`() {
        val command = QemuCommand.build(dashboard.copy(mode = BootMode.SHELL))
        assertEquals(emptyList<String>(), command.values("-vnc"))
        assertFalse(command.any { it.startsWith("virtio-gpu") })
    }

    @Test
    fun `uses the host processor only with KVM`() {
        assertEquals(listOf("cortex-a57"), QemuCommand.build(dashboard).values("-cpu"))
        val kvm = QemuCommand.build(dashboard.copy(accelerator = Accelerator.KVM))
        assertEquals(listOf("host"), kvm.values("-cpu"))
        assertEquals(listOf("virt,gic-version=max"), kvm.values("-machine"))
    }

    @Test
    fun `escapes commas in paths`() {
        assertEquals(listOf("unix:/run,,1/vnc.sock,audiodev=sound"), QemuCommand.build(dashboard).values("-vnc"))
    }
}
