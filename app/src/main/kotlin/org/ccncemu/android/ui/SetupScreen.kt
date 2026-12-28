package org.ccncemu.android.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ccncemu.android.DeviceLimits
import org.ccncemu.android.Document
import org.ccncemu.android.R
import org.ccncemu.android.Settings
import org.ccncemu.android.SettingsStore
import org.ccncemu.android.vm.Documents
import org.ccncemu.android.vm.FirmwareState
import org.ccncemu.android.vm.StartProblem
import org.ccncemu.android.vm.VmController
import org.ccncemu.core.Accelerator
import org.ccncemu.core.BootMode
import org.ccncemu.core.Brand
import org.ccncemu.core.VmPhase
import org.ccncemu.core.VmStatus

data class SetupState(
    val settings: Settings,
    val firmware: FirmwareState,
    val limits: DeviceLimits,
    val accelerator: Accelerator,
    val starting: Boolean = false,
    val problem: StartProblem? = null,
)

interface SetupActions {
    fun chooseFirmware()
    fun forgetFirmware()
    fun chooseUsb()
    fun change(change: (Settings) -> Settings)
    fun resetSavedState()
    fun start(mode: BootMode)
    fun dismissProblem()
}

/** Opens the file chooser at the current document or in the downloads; by itself it starts with recent files, where a copied image is missing. */
private object ChooseDocument : ActivityResultContract<Document?, Uri?>() {
    private val chooser = ActivityResultContracts.OpenDocument()

    override fun createIntent(context: Context, input: Document?): Intent = chooser.createIntent(context, arrayOf("*/*")).putExtra(
        DocumentsContract.EXTRA_INITIAL_URI,
        input?.uri?.toUri() ?: DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:${Environment.DIRECTORY_DOWNLOADS}"),
    )

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = chooser.parseResult(resultCode, intent)
}

@Composable
fun SetupRoute(controller: VmController, store: SettingsStore) {
    val context = LocalContext.current
    val settings by store.settings.collectAsStateWithLifecycle()
    val firmware by controller.firmware.collectAsStateWithLifecycle()
    val starting by controller.starting.collectAsStateWithLifecycle()
    val problem by controller.problem.collectAsStateWithLifecycle()
    val session by controller.session.collectAsStateWithLifecycle()

    fun remember(uri: Uri): Document {
        // Without this, access would end with the next restart of the device.
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return Document(uri.toString(), Documents.name(context, uri))
    }

    fun forget(document: Document?) {
        if (document == null || listOf(settings.firmware, settings.usb).count { it?.uri == document.uri } > 1) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(document.uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    val firmwarePicker = rememberLauncherForActivityResult(ChooseDocument) { uri ->
        if (uri != null) {
            if (settings.firmware?.uri != uri.toString()) forget(settings.firmware)
            val document = remember(uri)
            store.update { it.copy(firmware = document) }
        }
    }
    val usbPicker = rememberLauncherForActivityResult(ChooseDocument) { uri ->
        if (uri != null) {
            if (settings.usb?.uri != uri.toString()) forget(settings.usb)
            val document = remember(uri)
            store.update { it.copy(usb = document) }
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    val actions = object : SetupActions {
        override fun chooseFirmware() = firmwarePicker.launch(settings.firmware)
        override fun forgetFirmware() {
            forget(settings.firmware)
            store.update { it.copy(firmware = null) }
        }
        override fun chooseUsb() = usbPicker.launch(settings.usb)
        override fun change(change: (Settings) -> Settings) {
            val before = store.settings.value.usb
            store.update(change)
            if (before != null && store.settings.value.usb == null) forget(before)
        }
        override fun resetSavedState() = controller.resetSavedState()
        override fun start(mode: BootMode) {
            if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            controller.start(mode)
        }
        override fun dismissProblem() = controller.dismissProblem()
    }

    var help by rememberSaveable { mutableStateOf(false) }
    if (help) {
        BackHandler { help = false }
        HelpScreen(onBack = { help = false })
    } else {
        SetupScreen(
            SetupState(settings, firmware, store.limits, controller.accelerator, starting, problem), actions, onHelp = { help = true },
        )
    }
    session?.let { check ->
        val status by check.status.collectAsStateWithLifecycle()
        CheckDialog(status, onStop = controller::powerOff, onClose = controller::dismiss)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(state: SetupState, actions: SetupActions, onHelp: () -> Unit) {
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = onHelp) { Icon(painterResource(R.drawable.ic_help), stringResource(R.string.help_title)) }
                },
            )
        },
        bottomBar = { StartBar(state, actions) },
    ) { padding ->
        Box(Modifier.fillMaxWidth().padding(padding).verticalScroll(rememberScrollState()), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                Arrangement.spacedBy(16.dp),
            ) {
                FirmwareCard(state, actions)
                BrandCard(state.settings.brand) { brand -> actions.change { it.copy(brand = brand) } }
                MachineCard(state, actions)
                BehaviourCard(state, actions)
                ToolsCard(state, actions)
            }
        }
    }
    state.problem?.let {
        AlertDialog(
            onDismissRequest = actions::dismissProblem,
            title = { Text(stringResource(R.string.problem_title)) },
            text = { Text(it.describe(context)) },
            confirmButton = { TextButton(onClick = actions::dismissProblem) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun StartBar(state: SetupState, actions: SetupActions) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 12.dp), Alignment.Center) {
            Button(
                onClick = { actions.start(BootMode.DASHBOARD) },
                enabled = state.firmware is FirmwareState.Usable && !state.starting,
                modifier = Modifier.widthIn(max = 648.dp).fillMaxWidth(),
            ) {
                if (state.starting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Text(stringResource(R.string.action_start), Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun FirmwareCard(state: SetupState, actions: SetupActions) = Section(R.string.firmware_title) {
    val context = LocalContext.current
    when (val firmware = state.firmware) {
        FirmwareState.None -> Note(stringResource(R.string.firmware_none))
        FirmwareState.Checking -> Note(stringResource(R.string.firmware_checking))
        is FirmwareState.Unusable -> {
            Text(firmware.document.name, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            Text(firmware.problem.describe(context), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        is FirmwareState.Usable -> {
            Text(firmware.document.name, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            Note(
                listOfNotNull(context.formatBytes(firmware.info.virtualSize), firmware.info.format.name.lowercase(), firmware.info.label)
                    .joinToString(" · "),
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val chosen = state.settings.firmware != null
        if (chosen) OutlinedButton(onClick = actions::chooseFirmware) { Text(stringResource(R.string.firmware_change)) }
        else Button(onClick = actions::chooseFirmware) { Text(stringResource(R.string.firmware_choose)) }
        if (state.firmware is FirmwareState.Usable) {
            OutlinedButton(onClick = { actions.start(BootMode.CHECK_FIRMWARE) }, enabled = !state.starting) {
                Text(stringResource(R.string.firmware_check))
            }
        }
        if (chosen) TextButton(onClick = actions::forgetFirmware) { Text(stringResource(R.string.firmware_remove)) }
    }
}

@Composable
private fun BrandCard(selected: Brand?, onSelect: (Brand?) -> Unit) = Section(R.string.brand_title) {
    val choices = listOf(null to R.string.brand_saved, Brand.HYUNDAI to R.string.brand_hyundai, Brand.KIA to R.string.brand_kia)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        choices.forEachIndexed { index, (brand, label) ->
            SegmentedButton(
                selected = selected == brand,
                onClick = { onSelect(brand) },
                shape = SegmentedButtonDefaults.itemShape(index, choices.size),
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

@Composable
private fun MachineCard(state: SetupState, actions: SetupActions) = Section(R.string.machine_title) {
    val settings = state.settings
    val software = state.accelerator == Accelerator.TCG
    Note(stringResource(if (software) R.string.machine_software else R.string.machine_kvm))
    Choice(
        R.string.machine_memory,
        note = if (settings.memoryMib < DeviceLimits.RECOMMENDED_MEMORY_MIB) stringResource(R.string.machine_memory_note) else null,
        options = state.limits.memoryChoices, selected = settings.memoryMib, label = ::gibibytes,
    ) { value -> actions.change { it.copy(memoryMib = value) } }
    Choice(R.string.machine_cpus, options = (1..minOf(8, state.limits.processors)).toList(), selected = settings.cpus, label = { "$it" }) { value ->
        actions.change { it.copy(cpus = value) }
    }
    if (software) {
        Choice(
            R.string.machine_boot_clock, note = stringResource(R.string.machine_boot_clock_note),
            options = CLOCK_DIVISORS, selected = settings.bootClockDivisor, label = ::clockSpeed,
        ) { value -> actions.change { it.copy(bootClockDivisor = value) } }
        Choice(
            R.string.machine_run_clock, note = stringResource(R.string.machine_run_clock_note),
            options = CLOCK_DIVISORS, selected = settings.runClockDivisor, label = ::clockSpeed,
        ) { value -> actions.change { it.copy(runClockDivisor = value) } }
    }
}

private val CLOCK_DIVISORS = listOf(1, 2, 4, 8, 16, 32)

private fun gibibytes(mebibytes: Int) = "${(mebibytes / 1024.0).toString().removeSuffix(".0")} GB"

private fun clockSpeed(divisor: Int) = if (divisor == 1) "1×" else "1/$divisor"

@Composable
private fun BehaviourCard(state: SetupState, actions: SetupActions) = Section(R.string.behaviour_title) {
    val settings = state.settings
    Toggle(R.string.save_state, R.string.save_state_note, settings.saveState) { value -> actions.change { it.copy(saveState = value) } }
    if (state.firmware is FirmwareState.Usable && state.firmware.savedStateBytes > 0) SavedStateRow(state.firmware.savedStateBytes, actions)
    Toggle(R.string.sound, null, settings.sound) { value -> actions.change { it.copy(sound = value) } }
    Toggle(R.string.background_pause, R.string.background_pause_note, settings.pauseInBackground) { value ->
        actions.change { it.copy(pauseInBackground = value) }
    }
    Toggle(R.string.hide_pointer, null, settings.hidePointer) { value -> actions.change { it.copy(hidePointer = value) } }
    Toggle(R.string.frame_rate, null, settings.showFrameRate) { value -> actions.change { it.copy(showFrameRate = value) } }
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.usb_title))
            Note(settings.usb?.name ?: stringResource(R.string.usb_note))
        }
        if (settings.usb == null) OutlinedButton(onClick = actions::chooseUsb) { Text(stringResource(R.string.usb_choose)) }
        else TextButton(onClick = { actions.change { it.copy(usb = null) } }) { Text(stringResource(R.string.usb_remove)) }
    }
}

@Composable
private fun SavedStateRow(bytes: Long, actions: SetupActions) {
    var asking by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Note(stringResource(R.string.saved_state_size, LocalContext.current.formatBytes(bytes)), Modifier.weight(1f))
        TextButton(onClick = { asking = true }) { Text(stringResource(R.string.saved_state_reset)) }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.saved_state_reset_title)) },
            text = { Text(stringResource(R.string.saved_state_reset_text)) },
            confirmButton = {
                TextButton(onClick = { asking = false; actions.resetSavedState() }) { Text(stringResource(R.string.saved_state_reset)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun ToolsCard(state: SetupState, actions: SetupActions) = Section(R.string.tools_title) {
    val usable = state.firmware is FirmwareState.Usable
    Tool(R.string.tool_self_test, R.string.tool_self_test_note, !state.starting) { actions.start(BootMode.SELF_TEST) }
    Tool(R.string.tool_compositor, R.string.tool_compositor_note, usable && !state.starting) { actions.start(BootMode.COMPOSITOR) }
    Tool(R.string.tool_shell, R.string.tool_shell_note, usable && !state.starting) { actions.start(BootMode.SHELL) }
}

@Composable
private fun Tool(@StringRes title: Int, @StringRes note: Int, enabled: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            Note(stringResource(note))
        }
        OutlinedButton(onClick = onClick, enabled = enabled) { Text(stringResource(R.string.action_run)) }
    }
}

/** Progress and result of [BootMode.CHECK_FIRMWARE]. */
@Composable
fun CheckDialog(status: VmStatus, onStop: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val over = status.phase == VmPhase.STOPPED
    AlertDialog(
        onDismissRequest = { if (over) onClose() },
        title = { Text(stringResource(R.string.check_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                status.firmwareName?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                status.checks.forEach {
                    Text((if (it.passed) "✓ " else "✗ ") + it.describe(context), color = if (it.passed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                }
                when {
                    !over -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(status.step.label))
                    }
                    status.checksPassed == true -> Text(stringResource(R.string.check_passed), color = MaterialTheme.colorScheme.primary)
                    else -> Text(
                        status.guestFailure ?: status.crash?.messages?.ifEmpty { null } ?: stringResource(R.string.check_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            if (over) TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
            else TextButton(onClick = onStop) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun Section(@StringRes title: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(title), Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        )
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Toggle(@StringRes title: Int, @StringRes note: Int?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            note?.let { Note(stringResource(it)) }
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun <T> Choice(
    @StringRes title: Int, options: List<T>, selected: T, label: (T) -> String, note: String? = null, onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.DropdownList) { open = true },
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title))
            note?.let { Note(it) }
        }
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label(selected), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                Icon(painterResource(R.drawable.ic_expand), null, tint = MaterialTheme.colorScheme.primary)
            }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(label(option)) }, onClick = { open = false; onSelect(option) })
                }
            }
        }
    }
}
