package org.ccncemu.core

import org.json.JSONObject

/** Builds the arguments of qemu-system-aarch64 (without the program name). */
object QemuCommand {
    fun build(config: VmConfig): List<String> = buildList {
        fun option(vararg parts: String) = addAll(parts)

        option("-name", "ccnc")
        option("-nodefaults", "-no-user-config")
        // Never leave a virtual machine running without the app that shows it.
        option("-run-with", "exit-with-parent=on")
        config.dataDirectory?.let { option("-L", it) }

        when (config.accelerator) {
            Accelerator.KVM -> option("-machine", "virt,gic-version=max", "-accel", "kvm", "-cpu", "host")
            Accelerator.TCG -> option(
                "-machine", "virt,gic-version=3,x-clock-divisor=${config.clockDivisor}",
                "-accel", "tcg,thread=multi,tb-size=512", "-cpu", "cortex-a57",
            )
        }
        option("-smp", "${config.cpus}", "-m", "${config.memoryMib}")
        option("-display", "none", "-no-reboot", "-nic", "none")
        option("-kernel", config.kernel, "-initrd", config.initramfs)
        option("-append", kernelCommandLine(config).joinToString(" "))

        // The serial console is this process's standard input and output.
        option("-chardev", "stdio,id=console,signal=off", "-serial", "chardev:console")
        option("-qmp", "unix:${escape(config.qmpSocket)},server=on,wait=off")
        option("-chardev", "socket,id=control,path=${escape(config.controlSocket)},server=on,wait=off")
        option("-device", "virtio-serial-pci", "-device", "virtserialport,chardev=control,name=ccnc.control")
        option("-device", "qemu-xhci,id=ccnc-usb")

        listOfNotNull(config.firmware, config.payload, config.state, config.usb)
            .map { it.source }.filterIsInstance<DiskSource.Descriptor>()
            .forEach { option("-add-fd", "fd=${it.childDescriptor},set=${it.number}") }
        config.firmware?.let { addDisk("firmware", it) }
        config.payload?.let { addDisk("payload", it) }
        config.state?.let { state ->
            // The image is given here instead of in the overlay's header, where a path would
            // become stale as soon as the user moves the file.
            option("-blockdev", file("state-file", state.source, readOnly = false))
            option("-blockdev", JSONObject()
                .put("driver", "qcow2").put("node-name", "state")
                .put("file", "state-file").put("backing", "firmware").toString())
            option("-device", "virtio-blk-pci,drive=state,serial=ccnc-state")
        }
        config.usb?.let { usb ->
            option("-blockdev", file("usb-file", usb.source, readOnly = true))
            option("-blockdev", format("usb", usb))
            option("-device", "usb-storage,bus=ccnc-usb.0,drive=usb,removable=on,serial=CCNC-LAB-USB")
        }

        if (config.hasDisplay) {
            option("-device", "virtio-gpu-pci,xres=${VmConfig.WIDTH},yres=${VmConfig.HEIGHT}")
            option("-device", "usb-tablet,bus=ccnc-usb.0", "-device", "usb-kbd,bus=ccnc-usb.0")
            val audio = if (config.audio) ",audiodev=sound" else ""
            option("-vnc", "unix:${escape(config.vncSocket)}$audio")
        }
        if (config.audio) {
            // Samples reach the app through the VNC connection.
            option("-audiodev", "none,id=sound")
            option("-device", "intel-hda,id=ccnc-hda", "-device", "hda-output,bus=ccnc-hda.0,audiodev=sound")
        }
    }

    fun kernelCommandLine(config: VmConfig): List<String> = buildList {
        addAll(listOf("console=ttyAMA0", "rdinit=/init", "loglevel=4", "panic=0"))
        add("ccnc.epoch=${config.epochSeconds}")
        when (config.mode) {
            BootMode.DASHBOARD -> add("ccnc.gui=ccnc")
            BootMode.COMPOSITOR -> add("ccnc.gui=desktop")
            BootMode.SHELL -> Unit
            BootMode.CHECK_FIRMWARE -> add("ccnc.smoke=1")
            BootMode.SELF_TEST -> addAll(listOf("ccnc.selftest=1", "fbcon=font:TER16x32"))
        }
        config.brand?.let { add("ccnc.brand=${it.id}") }
        if (config.state != null) add("ccnc.state=1")
        if (config.usb != null) add("ccnc.usb=1")
        if (config.audio) add("ccnc.audio=1")
    }

    /** Arguments of qemu-img that create an empty overlay for a disk of [virtualSize] bytes. */
    fun createState(path: String, virtualSize: Long): List<String> =
        listOf("create", "-q", "-f", "qcow2", "-o", "lazy_refcounts=on", path, "$virtualSize")

    private fun MutableList<String>.addDisk(name: String, disk: Disk) {
        addAll(listOf("-blockdev", file("$name-file", disk.source, readOnly = true)))
        addAll(listOf("-blockdev", format(name, disk)))
        addAll(listOf("-device", "virtio-blk-pci,drive=$name,serial=ccnc-$name"))
    }

    private fun file(node: String, source: DiskSource, readOnly: Boolean): String = JSONObject()
        .put("driver", "file")
        .put("node-name", node)
        .put("filename", when (source) {
            is DiskSource.Path -> source.path
            is DiskSource.Descriptor -> "/dev/fdset/${source.number}"
        })
        .put("read-only", readOnly)
        // Android's shared storage does not support the locks QEMU would take.
        .put("locking", "off")
        .toString()

    private fun format(node: String, disk: Disk): String = JSONObject()
        .put("driver", disk.format.qemuDriver)
        .put("node-name", node)
        .put("file", "$node-file")
        .put("read-only", true)
        .apply { disk.slice?.let { put("offset", it.offset).put("size", it.size) } }
        .toString()

    /** Commas separate suboptions in QEMU's key=value syntax. */
    private fun escape(value: String) = value.replace(",", ",,")
}
