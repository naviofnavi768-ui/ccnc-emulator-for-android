package org.ccncemu.core

/** Parts of the start-up in the order in which they begin. */
enum class BootStep {
    /** The virtual machine and its kernel. */
    KERNEL,

    /** Mounting the user's image. */
    FIRMWARE,

    /** Adding the compatibility layer. */
    PAYLOAD,
    USB,
    GRAPHICS,

    /** Starting the firmware's own services and its compositor. */
    SERVICES,

    /** Starting the home screen. */
    HOME,

    /** The home screen is visible; the other applications are being loaded. */
    APPS,
    CHECKS,
    SELF_TEST,
    ;

    companion object {
        fun of(config: VmConfig): List<BootStep> = when (config.mode) {
            BootMode.DASHBOARD -> listOf(KERNEL, FIRMWARE, PAYLOAD, USB, GRAPHICS, SERVICES, HOME, APPS)
            BootMode.COMPOSITOR -> listOf(KERNEL, FIRMWARE, PAYLOAD, USB, GRAPHICS)
            BootMode.SHELL -> listOf(KERNEL, FIRMWARE, PAYLOAD, USB)
            BootMode.CHECK_FIRMWARE -> listOf(KERNEL, FIRMWARE, PAYLOAD, USB, CHECKS)
            BootMode.SELF_TEST -> listOf(KERNEL, SELF_TEST)
        }.filter { it != USB || config.usb != null }
    }
}

/** What a line of the serial console tells the app. */
sealed interface GuestMessage {
    data class Step(val step: BootStep) : GuestMessage

    /** The mode is up; for the dashboard, all applications and function keys work. */
    data object Ready : GuestMessage

    /** The console accepts commands, whether or not everything before it worked. */
    data object ConsoleReady : GuestMessage
    data class Firmware(val name: String) : GuestMessage
    data class Check(val name: String, val passed: Boolean) : GuestMessage
    data class ChecksDone(val passed: Boolean) : GuestMessage
    data class Failure(val description: String) : GuestMessage

    companion object {
        private val MARKER = Regex("""^(CCNC_[A-Z0-9_]+)(?:[:=]? ?(.*))?$""")
        private val STAGES = mapOf(
            "firmware" to Step(BootStep.FIRMWARE),
            "payload" to Step(BootStep.PAYLOAD),
            "usb" to Step(BootStep.USB),
            "graphics" to Step(BootStep.GRAPHICS),
            "smoke" to Step(BootStep.CHECKS),
            "selftest" to Step(BootStep.SELF_TEST),
            "ready" to ConsoleReady,
        )

        fun parse(line: String): GuestMessage? {
            val text = line.trim()
            if (text.startsWith("ok: ")) return Check(text.removePrefix("ok: "), true)
            if (text.startsWith("FAILED: ")) return Check(text.removePrefix("FAILED: "), false)
            val (marker, detail) = MARKER.matchEntire(text)?.destructured ?: return null
            return when (marker) {
                "CCNC_STAGE" -> STAGES[detail]
                "CCNC_FIRMWARE" -> Firmware(detail)
                "CCNC_BRAND_READY" -> Step(BootStep.SERVICES)
                "CCNC_AUDIO_POLICY_STARTED" -> Step(BootStep.HOME)
                "CCNC_HMI_READY" -> Step(BootStep.APPS)
                "CCNC_APPS_READY", "CCNC_DESKTOP_STARTED", "CCNC_SELFTEST_READY" -> Ready
                "CCNC_SMOKE_EXIT" -> ChecksDone(detail == "0")
                // These are about one application or one request, not about the start-up.
                "CCNC_APP_FAILED", "CCNC_ANIMATION_ERROR" -> null
                else -> if (marker.endsWith("_FAILED") || marker.endsWith("_ERROR")) Failure(detail) else null
            }
        }
    }
}
