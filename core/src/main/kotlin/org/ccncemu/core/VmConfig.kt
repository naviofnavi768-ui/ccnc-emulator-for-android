package org.ccncemu.core

/** What the guest should do after starting. */
enum class BootMode(val needsFirmware: Boolean) {
    /** The original dashboard. */
    DASHBOARD(true),

    /** Only the firmware's compositor and a demo client; shows whether graphics work at all. */
    COMPOSITOR(true),

    /** A shell on the serial console, no graphics. */
    SHELL(true),

    /** Checks that the firmware image is usable, then powers off. */
    CHECK_FIRMWARE(true),

    /** Test card, touch and sound; works without any firmware. */
    SELF_TEST(false),
}

enum class Brand(val id: String) { HYUNDAI("hyundai"), KIA("kia") }

/** Where a disk's contents come from, as the QEMU process sees it. */
sealed interface DiskSource {
    data class Path(val path: String) : DiskSource

    /**
     * A file without a path that the app opened itself; [number] is its position, counted from 1,
     * among the files handed to [VmPlatform.startQemu].
     */
    data class Descriptor(val number: Int) : DiskSource {
        /** After standard input, output and error. */
        val childDescriptor get() = 2 + number
    }
}

data class Disk(
    val source: DiskSource,
    val format: ImageFormat = ImageFormat.RAW,
    /** The part of the file that is the disk, for an image inside the app's package. */
    val slice: Slice? = null,
) {
    data class Slice(val offset: Long, val size: Long)
}

enum class Accelerator { KVM, TCG }

data class VmConfig(
    val mode: BootMode,
    val kernel: String,
    val initramfs: String,
    /** Compatibility layer; required whenever a firmware is used. */
    val payload: Disk? = null,
    val firmware: Disk? = null,
    /** Overlay that keeps changes; null keeps them in guest memory until power off. */
    val state: Disk? = null,
    /** Presented to the guest as a read-only USB stick. */
    val usb: Disk? = null,
    /** Null keeps the brand stored in the saved state or in the firmware. */
    val brand: Brand? = null,
    val audio: Boolean = true,
    val memoryMib: Int = 4096,
    val cpus: Int = 4,
    val accelerator: Accelerator = Accelerator.TCG,
    /**
     * Runs the guest clock this many times slower than real time. The firmware's start-up has
     * fixed time-outs that software emulation would otherwise miss. Only for [Accelerator.TCG].
     */
    val clockDivisor: Int = 1,
    val epochSeconds: Long,
    /** Directory for the sockets; must be private to the app. */
    val runDirectory: String,
    /** QEMU's data directory, holding keymaps/en-us. */
    val dataDirectory: String? = null,
) {
    init {
        require(!mode.needsFirmware || (firmware != null && payload != null)) { "$mode needs firmware and payload" }
        require(clockDivisor in 1..64)
        require(cpus in 1..8)
        require(memoryMib >= 512)
    }

    val vncSocket get() = "$runDirectory/vnc.sock"
    val qmpSocket get() = "$runDirectory/qmp.sock"
    val controlSocket get() = "$runDirectory/control.sock"

    val hasDisplay get() = mode != BootMode.SHELL && mode != BootMode.CHECK_FIRMWARE

    companion object {
        const val WIDTH = 1920
        const val HEIGHT = 720
    }
}
