package org.ccncemu.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A running QEMU. */
interface GuestProcess {
    /** Its standard input: the guest's serial console. */
    val input: OutputStream
    val output: InputStream
    val errors: InputStream

    /** Blocks until the process is over. Returns its exit code, or minus the signal that ended it. */
    fun waitFor(): Int
    fun kill()
}

interface Connection : Closeable {
    val input: InputStream
    val output: OutputStream
}

/** What differs between an Android device and a test on a computer. */
interface VmPlatform {
    /**
     * Starts qemu-system-aarch64. QEMU ends together with the *thread* that calls this, so that
     * thread has to live as long as the virtual machine is wanted.
     */
    @Throws(IOException::class)
    fun startQemu(arguments: List<String>): GuestProcess

    /** Connects to a local socket. */
    @Throws(IOException::class)
    fun connect(path: String): Connection

    fun nowMillis(): Long
}

enum class VmPhase { BOOTING, READY, STOPPING, STOPPED }

/** Why a virtual machine is no longer running although nobody switched it off. */
data class VmCrash(
    /** Exit code, or minus the signal number. */
    val exitCode: Int,
    /** The end of QEMU's own messages. */
    val messages: String,
) {
    /** Signal 9 is how Android ends processes when memory runs out. */
    val outOfMemory get() = exitCode == -9
}

data class VmStatus(
    val phase: VmPhase = VmPhase.BOOTING,
    val steps: List<BootStep>,
    val step: BootStep = BootStep.KERNEL,
    val startedAt: Long,
    /** How long the start-up took; null while it is going on. */
    val bootMillis: Long? = null,
    val paused: Boolean = false,
    val clockDivisor: Int = 1,
    val firmwareName: String? = null,
    val checks: List<GuestMessage.Check> = emptyList(),
    /** Result of [BootMode.CHECK_FIRMWARE]. */
    val checksPassed: Boolean? = null,
    /** What the guest reported as wrong; it may still run and its console may still work. */
    val guestFailure: String? = null,
    val crash: VmCrash? = null,
) {
    /** The screen shows something worth looking at. */
    val screenUsable get() = phase == VmPhase.READY || step == BootStep.APPS

    /** The function keys do something. */
    val keysUsable get() = phase == VmPhase.READY && guestFailure == null
}

/** One run of the virtual machine from power on to power off. */
class VmSession(
    private val platform: VmPlatform,
    val config: VmConfig,
    /** Clock divisor after the start-up. */
    private val runClockDivisor: Int = 1,
    private val audio: AudioSink? = null,
) {
    private val state = MutableStateFlow(
        VmStatus(steps = BootStep.of(config), startedAt = platform.nowMillis(), clockDivisor = config.clockDivisor),
    )
    val status: StateFlow<VmStatus> = state.asStateFlow()
    val console = ConsoleLog()
    val screen = Framebuffer()

    private val exited = CountDownLatch(1)
    private val commands = Executors.newSingleThreadExecutor { task -> Thread(task, "ccnc-commands").apply { isDaemon = true } }
    private val errorLines = ArrayDeque<String>()
    @Volatile private var process: GuestProcess? = null
    @Volatile private var display: RfbClient? = null
    @Volatile private var monitor: QmpClient? = null
    @Volatile private var control: Connection? = null
    private var visible = true
    @Volatile private var stopRequested = false

    fun start() {
        console.note("qemu-system-aarch64 " + QemuCommand.build(config).joinToString(" ") { if (' ' in it) "'$it'" else it })
        thread("ccnc-vm", ::runMachine)
    }

    // Input

    /** Presses, moves or releases the finger; coordinates are pixels of the guest's screen. */
    fun touch(x: Int, y: Int, down: Boolean) {
        val display = display ?: return
        // QEMU drops input while the machine stands still.
        if (state.value.paused) return
        // The guest reads the button before the position. Move first, or it would press at the
        // place of the previous touch.
        if (down && !touching) display.pointer(x, y, 0)
        touching = down
        lastTouch = x to y
        display.pointer(x, y, if (down) 1 else 0)
    }

    @Volatile private var touching = false
    private var lastTouch = 0 to 0

    /** Moves the pointer of a real mouse. */
    fun hover(x: Int, y: Int) {
        if (!touching && !state.value.paused) display?.pointer(x, y, 0)
    }

    /** Moves the guest's mouse pointer out of sight, into the corner where only its tip shows. */
    fun hidePointer() {
        hover(screen.width - 1, screen.height - 1)
    }

    fun key(key: Key, down: Boolean) {
        display?.key(key, down)
    }

    /** F1 to F12. */
    fun pressFunctionKey(number: Int) {
        require(number in 1..12)
        val key = Key(0xFFBD + number, if (number <= 10) 0x3A + number else 0x4C + number)
        commands.execute {
            key(key, true)
            Thread.sleep(KEY_PRESS_MILLIS)
            key(key, false)
        }
    }

    /** Sends a line to the shell on the serial console. */
    fun typeConsole(line: String) = background {
        process?.input?.run { write("$line\n".toByteArray()); flush() }
    }

    // Control

    /** Without anybody watching, no pictures need to be transferred. */
    @Synchronized
    fun setVisible(value: Boolean) {
        visible = value
        display?.setVisible(value)
    }

    @Synchronized
    private fun attach(client: RfbClient) {
        client.setVisible(visible)
        display = client
    }

    fun setPaused(paused: Boolean) = background {
        val monitor = monitor ?: return@background
        if (state.value.paused == paused || state.value.phase >= VmPhase.STOPPING) return@background
        if (paused && touching) {
            // Otherwise the guest would never learn that the finger was lifted.
            touch(lastTouch.first, lastTouch.second, false)
            Thread.sleep(RETRY_MILLIS)
        }
        monitor.execute(if (paused) "stop" else "cont")
        state.update { it.copy(paused = paused) }
        if (!paused) request("clock")
    }

    fun setClockDivisor(divisor: Int) = background { changeClockDivisor(divisor) }

    /** Saves and switches off; ends the process if the guest does not react. */
    fun powerOff() {
        if (stopRequested) return
        stopRequested = true
        state.update { if (it.phase == VmPhase.STOPPED) it else it.copy(phase = VmPhase.STOPPING) }
        thread("ccnc-stop") {
            // Before the first step nobody listens in the guest, and there is nothing to save.
            if (state.value.step != BootStep.KERNEL) {
                // Slowed down, a guest that is busy starting would take too long to react.
                attempt { if (state.value.clockDivisor > 1) changeClockDivisor(1) }
                attempt { if (state.value.paused) monitor?.execute("cont") }
                attempt { request("poweroff") }
                if (exited.await(GUEST_POWER_OFF_SECONDS, TimeUnit.SECONDS)) return@thread
                console.note("The guest does not switch itself off; ending QEMU.")
            }
            attempt { monitor?.execute("quit") }
            if (!exited.await(QEMU_QUIT_SECONDS, TimeUnit.SECONDS)) process?.kill()
        }
    }

    /** Pulls the plug. */
    fun kill() {
        stopRequested = true
        process?.kill()
    }

    /** Waits for the end; for tests and orderly shutdown of the app. */
    fun awaitExit(timeoutMillis: Long) = exited.await(timeoutMillis, TimeUnit.MILLISECONDS)

    // Implementation

    private fun runMachine() {
        val qemu = try {
            platform.startQemu(QemuCommand.build(config))
        } catch (error: IOException) {
            finish(VmCrash(-1, error.message ?: error.toString()))
            return
        }
        process = qemu
        val readers = listOf(
            thread("ccnc-console") { readConsole(qemu.output) },
            thread("ccnc-errors") { readErrors(qemu.errors) },
        )
        thread("ccnc-qmp", ::runMonitor)
        thread("ccnc-control", ::openControl)
        if (config.hasDisplay) thread("ccnc-display", ::runDisplay)
        if (stopRequested) qemu.kill()

        val exitCode = qemu.waitFor()
        readers.forEach { it.join(READERS_JOIN_MILLIS) }
        val expected = exitCode == 0 || stopRequested
        finish(if (expected) null else VmCrash(exitCode, synchronized(errorLines) { errorLines.joinToString("\n") }))
    }

    private fun finish(crash: VmCrash?) {
        crash?.let { console.note("QEMU ended unexpectedly (${it.exitCode}). ${it.messages}") }
        exited.countDown()
        commands.shutdownNow()
        runCatching { control?.close() }
        screen.close()
        state.update { it.copy(phase = VmPhase.STOPPED, paused = false, crash = crash) }
    }

    private fun readConsole(output: InputStream) = attempt {
        val buffer = ByteArray(8192)
        while (true) {
            val count = output.read(buffer)
            if (count < 0) break
            console.append(buffer, count).forEach { line -> GuestMessage.parse(line)?.let(::handle) }
        }
    }

    private fun readErrors(errors: InputStream) = attempt {
        errors.bufferedReader().forEachLine { line ->
            console.note("qemu: $line")
            synchronized(errorLines) {
                errorLines.addLast(line)
                if (errorLines.size > MAX_ERROR_LINES) errorLines.removeFirst()
            }
        }
    }

    private fun handle(message: GuestMessage) {
        when (message) {
            is GuestMessage.Step -> state.update { it.copy(step = message.step) }
            is GuestMessage.Firmware -> state.update { it.copy(firmwareName = message.name) }
            is GuestMessage.Check -> if (config.mode == BootMode.CHECK_FIRMWARE) state.update { it.copy(checks = it.checks + message) }
            is GuestMessage.ChecksDone -> state.update { it.copy(checksPassed = message.passed) }
            is GuestMessage.Failure -> state.update { it.copy(guestFailure = it.guestFailure ?: message.description) }
            GuestMessage.Ready -> becomeReady()
            GuestMessage.ConsoleReady -> becomeReady()
        }
    }

    private fun becomeReady() {
        if (state.value.phase != VmPhase.BOOTING) return
        state.update {
            if (it.phase != VmPhase.BOOTING) it
            else it.copy(phase = VmPhase.READY, bootMillis = platform.nowMillis() - it.startedAt)
        }
        if (runClockDivisor != state.value.clockDivisor) setClockDivisor(runClockDivisor)
    }

    private fun changeClockDivisor(divisor: Int) {
        if (config.accelerator != Accelerator.TCG) return
        val monitor = monitor ?: return
        monitor.setClockDivisor(divisor)
        state.update { it.copy(clockDivisor = divisor) }
        request("clock")
    }

    private fun request(text: String) {
        control?.output?.run { write("$text\n".toByteArray()); flush() }
    }

    private fun runMonitor() {
        connect(config.qmpSocket)?.use { connection ->
            val client = QmpClient(connection.input, connection.output)
            val reader = thread("ccnc-qmp-reader") { attempt { client.run() } }
            attempt {
                client.negotiate()
                monitor = client
            }
            reader.join()
            monitor = null
        }
    }

    private fun openControl() {
        control = connect(config.controlSocket)
    }

    private fun runDisplay() {
        while (!isOver()) {
            connect(config.vncSocket)?.use { connection ->
                val client = RfbClient(connection.input, connection.output, screen, audio)
                attach(client)
                try {
                    client.run()
                } catch (error: IOException) {
                    if (!isOver()) console.note("display: ${error.message}")
                }
                display = null
            }
            if (!isOver()) Thread.sleep(RETRY_MILLIS)
        }
    }

    /** QEMU creates its sockets some time after it was started. */
    private fun connect(path: String): Connection? {
        while (!isOver()) {
            try {
                return platform.connect(path)
            } catch (_: IOException) {
                Thread.sleep(RETRY_MILLIS)
            }
        }
        return null
    }

    private fun isOver() = exited.count == 0L

    /** Runs something that must neither block the caller nor outlive the machine. */
    private fun background(action: () -> Unit) {
        if (!commands.isShutdown) runCatching { commands.execute { attempt(action) } }
    }

    /** Connections break when QEMU ends; that is no news. */
    private fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (error: IOException) {
            if (!isOver() && !stopRequested) console.note("app: ${error.message}")
        }
    }

    private fun thread(name: String, action: () -> Unit) = Thread(action, name).apply { isDaemon = true; start() }

    private companion object {
        const val RETRY_MILLIS = 50L
        const val KEY_PRESS_MILLIS = 80L
        const val READERS_JOIN_MILLIS = 2000L
        const val GUEST_POWER_OFF_SECONDS = 15L
        const val QEMU_QUIT_SECONDS = 3L
        const val MAX_ERROR_LINES = 30
    }
}
