package org.ccncemu.android.ui

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.StringRes
import org.ccncemu.android.R
import org.ccncemu.android.vm.DocumentProblem
import org.ccncemu.android.vm.StartProblem
import org.ccncemu.core.BootStep
import org.ccncemu.core.GuestMessage
import org.ccncemu.core.ImageProblem

@get:StringRes
val BootStep.label: Int
    get() = when (this) {
        BootStep.KERNEL -> R.string.step_kernel
        BootStep.FIRMWARE -> R.string.step_firmware
        BootStep.PAYLOAD -> R.string.step_payload
        BootStep.USB -> R.string.step_usb
        BootStep.GRAPHICS -> R.string.step_graphics
        BootStep.SERVICES -> R.string.step_services
        BootStep.HOME -> R.string.step_home
        BootStep.APPS -> R.string.step_apps
        BootStep.CHECKS -> R.string.step_checks
        BootStep.SELF_TEST -> R.string.step_self_test
    }

/** Names of the checks in guest/rootfs/init; others are shown as they are. */
private val checkLabels = mapOf(
    "firmware programs run (ARM64)" to R.string.check_programs,
    "firmware release file" to R.string.check_release,
    "applications directory" to R.string.check_applications,
    "Python for the lab services" to R.string.check_python,
    "original compositor" to R.string.check_compositor,
    "writes stay out of the firmware" to R.string.check_read_only,
)

fun GuestMessage.Check.describe(context: Context): String = checkLabels[name]?.let(context::getString) ?: name

/** What the function keys do in the firmware, starting with F1. */
val functionKeyLabels = listOf(
    R.string.key_home, R.string.key_media, R.string.key_phone, R.string.key_audio, R.string.key_settings,
    R.string.key_welcome, R.string.key_goodbye, R.string.key_tone, R.string.key_engineering,
)

fun DocumentProblem.describe(context: Context): String = when (this) {
    DocumentProblem.Unreadable -> context.getString(R.string.problem_unreadable)
    DocumentProblem.Stream -> context.getString(R.string.problem_stream)
    is DocumentProblem.Image -> when (info.problem) {
        ImageProblem.EMPTY -> context.getString(R.string.problem_empty)
        ImageProblem.TRUNCATED -> context.getString(
            R.string.problem_truncated, context.formatBytes(info.expectedSize), context.formatBytes(actualSize),
        )
        ImageProblem.SPARSE_ANDROID -> context.getString(R.string.problem_sparse)
        ImageProblem.COMPRESSED -> context.getString(R.string.problem_compressed)
        ImageProblem.BOOT_IMAGE -> context.getString(R.string.problem_boot_image)
        ImageProblem.WHOLE_DISK -> context.getString(R.string.problem_whole_disk)
        ImageProblem.QCOW2_BACKING_FILE, ImageProblem.QCOW2_ENCRYPTED -> context.getString(R.string.problem_qcow2)
        ImageProblem.NOT_EXT4 -> context.getString(R.string.problem_not_ext4)
    }
}

fun StartProblem.describe(context: Context): String = when (this) {
    StartProblem.NoFirmware -> context.getString(R.string.problem_no_firmware)
    is StartProblem.Firmware -> problem.describe(context)
    is StartProblem.Usb -> context.getString(R.string.problem_usb, problem.describe(context))
    StartProblem.NoPayload -> context.getString(R.string.problem_no_payload)
    is StartProblem.Other -> message
}

fun Context.formatBytes(bytes: Long): String = Formatter.formatFileSize(this, bytes)
