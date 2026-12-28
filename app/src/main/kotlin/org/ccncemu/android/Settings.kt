package org.ccncemu.android

import android.app.ActivityManager
import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.ccncemu.core.Brand

/** A document chosen by the user; [name] is only for display. */
data class Document(val uri: String, val name: String)

data class Settings(
    val firmware: Document? = null,
    /** Shown to the guest as a read-only USB stick. */
    val usb: Document? = null,
    /** Null leaves the choice to the firmware or the saved state. */
    val brand: Brand? = null,
    val memoryMib: Int,
    val cpus: Int,
    val saveState: Boolean = true,
    val sound: Boolean = true,
    /** See VmConfig.clockDivisor; during the start-up and afterwards. */
    val bootClockDivisor: Int = 4,
    val runClockDivisor: Int = 1,
    val pauseInBackground: Boolean = true,
    val hidePointer: Boolean = true,
    val showFrameRate: Boolean = false,
)

/** What this device can offer to the virtual machine. */
class DeviceLimits(val totalMemoryMib: Int, val processors: Int) {
    val memoryChoices: List<Int> = MEMORY_STEPS.filter { it <= totalMemoryMib * 7 / 10 }.ifEmpty { listOf(MEMORY_STEPS.first()) }

    /** Less than half of the memory, or Android would soon end other apps and then this one. */
    val defaultMemoryMib: Int = memoryChoices.lastOrNull { it <= minOf(RECOMMENDED_MEMORY_MIB, totalMemoryMib * 47 / 100) } ?: memoryChoices.first()
    val defaultCpus: Int = (processors - 2).coerceIn(2, 4).coerceAtMost(processors)

    companion object {
        /** What the reference project gives its virtual machine. */
        const val RECOMMENDED_MEMORY_MIB = 4096
        private val MEMORY_STEPS = listOf(1536, 2048, 2560, 3072, 3584, 4096, 5120, 6144, 8192)

        fun of(context: Context): DeviceLimits {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            return DeviceLimits((info.totalMem shr 20).toInt(), Runtime.getRuntime().availableProcessors())
        }
    }
}

class SettingsStore(context: Context, val limits: DeviceLimits = DeviceLimits.of(context)) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val settings: StateFlow<Settings> = state.asStateFlow()

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val new = change(state.value)
        state.value = new
        preferences.edit {
            putDocument("firmware", new.firmware)
            putDocument("usb", new.usb)
            putString("brand", new.brand?.id)
            putInt("memory", new.memoryMib)
            putInt("cpus", new.cpus)
            putBoolean("saveState", new.saveState)
            putBoolean("sound", new.sound)
            putInt("bootClockDivisor", new.bootClockDivisor)
            putInt("runClockDivisor", new.runClockDivisor)
            putBoolean("pauseInBackground", new.pauseInBackground)
            putBoolean("hidePointer", new.hidePointer)
            putBoolean("showFrameRate", new.showFrameRate)
        }
    }

    private fun load(): Settings {
        val defaults = Settings(memoryMib = limits.defaultMemoryMib, cpus = limits.defaultCpus)
        return preferences.run {
            Settings(
                firmware = document("firmware"),
                usb = document("usb"),
                brand = Brand.entries.find { it.id == getString("brand", null) },
                memoryMib = getInt("memory", defaults.memoryMib).takeIf { it in limits.memoryChoices } ?: defaults.memoryMib,
                cpus = getInt("cpus", defaults.cpus).coerceIn(1, 8),
                saveState = getBoolean("saveState", defaults.saveState),
                sound = getBoolean("sound", defaults.sound),
                bootClockDivisor = getInt("bootClockDivisor", defaults.bootClockDivisor).coerceIn(1, 64),
                runClockDivisor = getInt("runClockDivisor", defaults.runClockDivisor).coerceIn(1, 64),
                pauseInBackground = getBoolean("pauseInBackground", defaults.pauseInBackground),
                hidePointer = getBoolean("hidePointer", defaults.hidePointer),
                showFrameRate = getBoolean("showFrameRate", defaults.showFrameRate),
            )
        }
    }

    private fun android.content.SharedPreferences.document(key: String): Document? =
        getString("$key.uri", null)?.let { Document(it, getString("$key.name", null) ?: it) }

    private fun android.content.SharedPreferences.Editor.putDocument(key: String, document: Document?) {
        putString("$key.uri", document?.uri)
        putString("$key.name", document?.name)
    }
}
