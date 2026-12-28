package org.ccncemu.android.vm

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.ccncemu.android.Document
import org.ccncemu.android.SettingsStore
import org.ccncemu.core.Accelerator
import org.ccncemu.core.BootMode
import org.ccncemu.core.Disk
import org.ccncemu.core.DiskImage
import org.ccncemu.core.DiskSource
import org.ccncemu.core.ImageFormat
import org.ccncemu.core.ImageInfo
import org.ccncemu.core.QemuCommand
import org.ccncemu.core.VmConfig
import org.ccncemu.core.VmPhase
import org.ccncemu.core.VmSession
import org.ccncemu.core.VmStatus
import java.io.File
import java.io.IOException

/** Why a chosen document cannot be used. */
sealed interface DocumentProblem {
    /** Deleted, moved, or on a card that is not inserted. */
    data object Unreadable : DocumentProblem

    /** A cloud service that cannot read at arbitrary positions. */
    data object Stream : DocumentProblem
    data class Image(val info: ImageInfo.Unusable, val actualSize: Long) : DocumentProblem
}

sealed interface FirmwareState {
    data object None : FirmwareState
    data object Checking : FirmwareState
    data class Usable(val document: Document, val info: ImageInfo.Usable, val savedStateBytes: Long) : FirmwareState
    data class Unusable(val document: Document, val problem: DocumentProblem) : FirmwareState
}

sealed interface StartProblem {
    data object NoFirmware : StartProblem
    data class Firmware(val problem: DocumentProblem) : StartProblem
    data class Usb(val problem: DocumentProblem) : StartProblem

    /** The app was built without the compatibility layer. */
    data object NoPayload : StartProblem
    data class Other(val message: String) : StartProblem
}

/** A machine that is running, or without [status] one that is about to be started. */
data class RunningMachine(val status: VmStatus?)

/** Owns the one virtual machine of the app, independently of what is on the screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class VmController(private val app: Application, private val settings: SettingsStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val currentSession = MutableStateFlow<VmSession?>(null)
    private val currentlyStarting = MutableStateFlow(false)
    private val currentProblem = MutableStateFlow<StartProblem?>(null)
    private val savedStates = MutableStateFlow(0)
    private val foreground = MutableStateFlow(false)
    private val serviceReady = MutableStateFlow(false)

    /** The machine stands still only because nobody is looking. */
    @Volatile private var pausedInBackground = false

    /** The user wants it to run although nobody is looking. */
    @Volatile private var continuedInBackground = false

    /** Stays after the machine stopped, until [dismiss]. */
    val session: StateFlow<VmSession?> = currentSession.asStateFlow()
    val starting: StateFlow<Boolean> = currentlyStarting.asStateFlow()

    /** What the service shows and lives for; null when there is no machine and none is coming. */
    val runningMachine: Flow<RunningMachine?> = combine(session.flatMapLatest { it?.status ?: flowOf(null) }, starting) { status, starting ->
        val running = status?.takeIf { it.phase != VmPhase.STOPPED }
        if (running != null || starting) RunningMachine(running) else null
    }.distinctUntilChanged()
    val problem: StateFlow<StartProblem?> = currentProblem.asStateFlow()

    val firmware: StateFlow<FirmwareState> =
        combine(settings.settings.map { it.firmware }.distinctUntilChanged(), savedStates) { document, _ -> document }
            .flatMapLatest(::inspect)
            .stateIn(scope, SharingStarted.Eagerly, FirmwareState.Checking)

    /** Whether the processor can run the guest itself. */
    val accelerator: Accelerator by lazy {
        if (Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a" && kvmIsUsable()) Accelerator.KVM else Accelerator.TCG
    }

    init {
        scope.launch {
            combine(session.flatMapLatest { it?.status ?: flowOf(null) }, foreground, ::Pair).collect { (status, inFront) ->
                followVisibility(status, inFront)
            }
        }
    }

    /** Has to be called while the app is in front; Android starts no services from the background. */
    fun start(mode: BootMode) {
        if (isActive() || !currentlyStarting.compareAndSet(expect = false, update = true)) return
        currentProblem.value = null
        serviceReady.value = false
        try {
            ContextCompat.startForegroundService(app, Intent(app, VmService::class.java))
        } catch (error: IllegalStateException) {
            currentProblem.value = StartProblem.Other(error.message ?: error.toString())
            currentlyStarting.value = false
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val session = prepare(mode)
                // Android ends apps whose service takes too long to show its notification. Do not
                // keep the main thread busy with a new screen before that.
                withTimeoutOrNull(SERVICE_START_MILLIS) { serviceReady.first { it } }
                pausedInBackground = false
                currentSession.value = session
                session.setVisible(foreground.value)
                session.start()
            } catch (error: StartException) {
                currentProblem.value = error.problem
            } catch (error: IOException) {
                Log.w(TAG, "cannot start", error)
                currentProblem.value = StartProblem.Other(error.message ?: error.toString())
            } finally {
                currentlyStarting.value = false
            }
        }
    }

    fun onServiceReady() {
        serviceReady.value = true
    }

    fun powerOff() {
        session.value?.powerOff()
    }

    fun setPaused(paused: Boolean) {
        pausedInBackground = false
        continuedInBackground = !paused && !foreground.value
        session.value?.setPaused(paused)
    }

    /** Forgets a machine that has stopped. */
    fun dismiss() {
        if (!isActive()) currentSession.value = null
    }

    fun dismissProblem() {
        currentProblem.value = null
    }

    fun setForeground(value: Boolean) {
        foreground.value = value
    }

    /** Deletes the changes saved for the chosen firmware. */
    fun resetSavedState() {
        val firmware = firmware.value as? FirmwareState.Usable ?: return
        if (isActive()) return
        stateFile(firmware.info).delete()
        savedStates.value++
    }

    private fun isActive() = session.value?.let { it.status.value.phase != VmPhase.STOPPED } ?: false

    private fun followVisibility(status: VmStatus?, inFront: Boolean) {
        val session = session.value ?: return
        if (status == null) return
        if (status.phase == VmPhase.STOPPED) {
            savedStates.value++
            return
        }
        session.setVisible(inFront)
        if (inFront) {
            continuedInBackground = false
            if (pausedInBackground) {
                pausedInBackground = false
                session.setPaused(false)
            }
        } else if (settings.settings.value.pauseInBackground && !continuedInBackground &&
            status.phase == VmPhase.READY && !status.paused
        ) {
            // The start-up may go on in the background; it takes minutes on slow devices.
            pausedInBackground = true
            session.setPaused(true)
        }
    }

    private fun inspect(document: Document?): Flow<FirmwareState> = flow {
        if (document == null) {
            emit(FirmwareState.None)
            return@flow
        }
        emit(FirmwareState.Checking)
        emit(
            try {
                openImage(document).use { FirmwareState.Usable(document, it.info, stateFile(it.info).length()) }
            } catch (error: UnusableDocument) {
                FirmwareState.Unusable(document, error.problem)
            },
        )
    }.flowOn(Dispatchers.IO)

    private class OpenImage(val descriptor: ParcelFileDescriptor, val info: ImageInfo.Usable) : AutoCloseable {
        override fun close() = descriptor.close()
    }

    private class UnusableDocument(val problem: DocumentProblem) : Exception()
    private class StartException(val problem: StartProblem) : Exception()

    private fun open(document: Document): ParcelFileDescriptor = try {
        Documents.open(app, document.uri.toUri())
    } catch (_: Documents.NotSeekableException) {
        throw UnusableDocument(DocumentProblem.Stream)
    } catch (error: IOException) {
        Log.w(TAG, "cannot open ${document.uri}", error)
        throw UnusableDocument(DocumentProblem.Unreadable)
    }

    private fun openImage(document: Document): OpenImage {
        val descriptor = open(document)
        val info = try {
            DiskImage.inspect(DescriptorSource(descriptor))
        } catch (error: IOException) {
            Log.w(TAG, "cannot read ${document.uri}", error)
            descriptor.close()
            throw UnusableDocument(DocumentProblem.Unreadable)
        }
        if (info is ImageInfo.Usable) return OpenImage(descriptor, info)
        val size = descriptor.statSize
        descriptor.close()
        throw UnusableDocument(DocumentProblem.Image(info as ImageInfo.Unusable, size))
    }

    private fun prepare(mode: BootMode): VmSession {
        val settings = settings.settings.value
        val files = mutableListOf<ParcelFileDescriptor>()
        fun pass(file: ParcelFileDescriptor): DiskSource {
            files += file
            return DiskSource.Descriptor(files.size)
        }
        try {
            val assets = GuestAssets.prepare(app)
            var firmware: Disk? = null
            var payload: Disk? = null
            var state: Disk? = null
            var usb: Disk? = null
            if (mode.needsFirmware) {
                val image = try {
                    openImage(settings.firmware ?: throw StartException(StartProblem.NoFirmware))
                } catch (error: UnusableDocument) {
                    throw StartException(StartProblem.Firmware(error.problem))
                }
                firmware = Disk(pass(image.descriptor), image.info.format)
                val asset = assets.openPayload() ?: throw StartException(StartProblem.NoPayload)
                payload = Disk(pass(asset.parcelFileDescriptor), slice = Disk.Slice(asset.startOffset, asset.length))
                if (settings.saveState && mode != BootMode.CHECK_FIRMWARE) {
                    val file = stateFile(image.info)
                    if (!file.exists()) createState(file, image.info.virtualSize)
                    state = Disk(DiskSource.Path(file.path), ImageFormat.QCOW2)
                }
                if (settings.usb != null && mode != BootMode.CHECK_FIRMWARE) {
                    usb = try {
                        Disk(pass(open(settings.usb)))
                    } catch (error: UnusableDocument) {
                        throw StartException(StartProblem.Usb(error.problem))
                    }
                }
            }
            val directory = File(app.noBackupFilesDir, "run").apply { deleteRecursively(); mkdirs() }
            val small = !mode.needsFirmware || mode == BootMode.CHECK_FIRMWARE
            val config = VmConfig(
                mode = mode,
                kernel = assets.kernel.path,
                initramfs = assets.initramfs.path,
                payload = payload,
                firmware = firmware,
                state = state,
                usb = usb,
                brand = settings.brand.takeIf { mode == BootMode.DASHBOARD },
                audio = settings.sound && mode != BootMode.CHECK_FIRMWARE && mode != BootMode.SHELL,
                memoryMib = if (small) SMALL_MEMORY_MIB else settings.memoryMib,
                cpus = if (small) minOf(2, settings.cpus) else settings.cpus,
                accelerator = accelerator,
                clockDivisor = if (accelerator == Accelerator.TCG && !small) settings.bootClockDivisor else 1,
                epochSeconds = System.currentTimeMillis() / 1000,
                runDirectory = directory.path,
                dataDirectory = assets.qemuData.path,
            )
            val sound = if (config.audio) SpeakerSink() else null
            val runClockDivisor = if (accelerator == Accelerator.TCG && !small) settings.runClockDivisor else 1
            return VmSession(AndroidPlatform(app, files), config, runClockDivisor, sound)
        } catch (error: Exception) {
            files.forEach { it.close() }
            throw error
        }
    }

    private fun stateFile(info: ImageInfo.Usable) = File(app.noBackupFilesDir, "state/${info.fingerprint}.qcow2")

    private fun createState(file: File, virtualSize: Long) {
        file.parentFile!!.mkdirs()
        val unfinished = File(file.path + ".new")
        unfinished.delete()
        AndroidPlatform(app).runQemuImg(QemuCommand.createState(unfinished.path, virtualSize))
        if (!unfinished.renameTo(file)) throw IOException("cannot create $file")
    }

    private fun kvmIsUsable() = try {
        Os.close(Os.open("/dev/kvm", OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 0))
        true
    } catch (_: ErrnoException) {
        false
    }

    private companion object {
        const val TAG = "ccnc"
        const val SMALL_MEMORY_MIB = 1024
        const val SERVICE_START_MILLIS = 5000L
    }
}
