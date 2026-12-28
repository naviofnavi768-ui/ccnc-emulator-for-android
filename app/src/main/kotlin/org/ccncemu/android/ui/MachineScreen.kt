package org.ccncemu.android.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.ccncemu.android.R
import org.ccncemu.android.SettingsStore
import org.ccncemu.android.vm.VmController
import org.ccncemu.core.BootMode
import org.ccncemu.core.BootStep
import org.ccncemu.core.VmConfig
import org.ccncemu.core.VmPhase
import org.ccncemu.core.VmSession
import org.ccncemu.core.VmStatus

@Composable
fun MachineRoute(session: VmSession, controller: VmController, store: SettingsStore) {
    val status by session.status.collectAsStateWithLifecycle()
    val settings by store.settings.collectAsStateWithLifecycle()
    var frameRate by remember { mutableIntStateOf(-1) }
    var asking by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current

    KeepScreenOn()
    LaunchedEffect(session) {
        // A dashboard is wide. The user can turn it with the button if the device is locked upright.
        if (session.config.hasDisplay) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    DisposableEffect(Unit) { onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
    LaunchedEffect(settings.showFrameRate, session) {
        frameRate = -1
        while (settings.showFrameRate) {
            val before = session.screen.updates
            delay(1000)
            frameRate = (session.screen.updates - before).toInt()
        }
    }
    // The guest shows its pointer from the start, long before the first touch.
    LaunchedEffect(status.screenUsable) { if (status.screenUsable && settings.hidePointer) session.hidePointer() }
    LaunchedEffect(status.phase, status.crash) {
        if (status.phase == VmPhase.STOPPED && status.crash == null) controller.dismiss()
    }
    BackHandler { if (status.phase == VmPhase.STOPPED) controller.dismiss() else asking = true }

    val actions = object : MachineActions {
        override fun functionKey(number: Int) = session.pressFunctionKey(number)
        override fun pause(paused: Boolean) = controller.setPaused(paused)
        override fun powerOff() { asking = true }
        override fun close() = controller.dismiss()
        override fun rotate(landscape: Boolean) {
            activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }
    MachineScreen(
        status, session.config.mode, frameRate, actions,
        picture = { modifier ->
            AndroidView(
                factory = { GuestScreenView(it, session) },
                modifier = modifier,
                update = { it.hidePointer = settings.hidePointer },
            )
        },
        console = { modifier -> ConsolePanel(session, modifier) },
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.power_off_title)) },
            text = { Text(stringResource(if (session.config.state != null) R.string.power_off_text_saved else R.string.power_off_text)) },
            confirmButton = {
                TextButton(onClick = { asking = false; controller.powerOff() }) { Text(stringResource(R.string.action_power_off)) }
            },
            dismissButton = {
                TextButton(onClick = { asking = false; activity?.moveTaskToBack(true) }) { Text(stringResource(R.string.action_background)) }
                TextButton(onClick = { asking = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

interface MachineActions {
    fun functionKey(number: Int)
    fun pause(paused: Boolean)
    fun powerOff()
    fun close()
    fun rotate(landscape: Boolean)
}

/** The guest's screen with its keys: above the console when held upright, on its own otherwise. */
@Composable
fun MachineScreen(
    status: VmStatus,
    mode: BootMode,
    /** Negative if it should not be shown. */
    frameRate: Int,
    actions: MachineActions,
    picture: @Composable (Modifier) -> Unit,
    console: @Composable (Modifier) -> Unit,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val hasPicture = mode != BootMode.SHELL
    var consoleOpen by rememberSaveable { mutableStateOf(false) }
    FullScreen(landscape && !consoleOpen)
    BackHandler(consoleOpen && landscape) { consoleOpen = false }

    val framedPicture: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.aspectRatio(VmConfig.WIDTH.toFloat() / VmConfig.HEIGHT)) {
            picture(Modifier.fillMaxSize())
            Overlay(status, mode, frameRate, onConsole = if (landscape) ({ consoleOpen = true }) else null, onClose = actions::close)
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Controls(status, mode, landscape, consoleOpen, actions, onConsole = { consoleOpen = !consoleOpen }, modifier)
    }
    Surface(
        Modifier.fillMaxSize(),
        color = if (landscape && hasPicture) Color.Black else MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        when {
            !hasPicture -> Column(Modifier.safeDrawingPadding()) {
                console(Modifier.weight(1f).fillMaxWidth())
                controls(Modifier.fillMaxWidth())
            }
            landscape -> Column(Modifier.fillMaxSize().displayCutoutPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                    if (consoleOpen) console(Modifier.fillMaxSize()) else framedPicture(Modifier)
                }
                controls(Modifier.fillMaxWidth())
            }
            else -> Column(Modifier.safeDrawingPadding()) {
                framedPicture(Modifier.fillMaxWidth())
                controls(Modifier.fillMaxWidth())
                console(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Controls(
    status: VmStatus, mode: BootMode, landscape: Boolean, consoleOpen: Boolean, actions: MachineActions, onConsole: () -> Unit, modifier: Modifier,
) {
    Row(
        modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 8.dp, vertical = 4.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            if (mode == BootMode.DASHBOARD) {
                functionKeyLabels.forEachIndexed { index, label ->
                    FilledTonalButton(
                        onClick = { actions.functionKey(index + 1) }, enabled = status.keysUsable && !status.paused,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                    ) { Text(stringResource(label), maxLines = 1) }
                }
            } else if (mode == BootMode.SELF_TEST) {
                (1..8).forEach { number ->
                    FilledTonalButton(
                        onClick = { actions.functionKey(number) }, enabled = status.keysUsable && !status.paused,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                    ) { Text("F$number") }
                }
            }
        }
        if (landscape && mode != BootMode.SHELL) {
            Tool(if (consoleOpen) R.drawable.ic_dashboard else R.drawable.ic_console, if (consoleOpen) R.string.action_screen else R.string.action_console, onClick = onConsole)
        }
        if (mode != BootMode.SHELL) {
            Tool(R.drawable.ic_rotate, if (landscape) R.string.action_portrait else R.string.action_landscape) { actions.rotate(!landscape) }
        }
        val pausable = status.phase == VmPhase.READY || status.phase == VmPhase.BOOTING
        if (status.paused) Tool(R.drawable.ic_play, R.string.action_continue, pausable) { actions.pause(false) }
        else Tool(R.drawable.ic_pause, R.string.action_pause, pausable) { actions.pause(true) }
        Tool(R.drawable.ic_power, R.string.action_power_off, status.phase != VmPhase.STOPPED) { actions.powerOff() }
    }
}

@Composable
private fun Tool(@DrawableRes icon: Int, @StringRes label: Int, enabled: Boolean = true, onClick: () -> Unit) =
    FilledTonalIconButton(onClick, enabled = enabled) { Icon(painterResource(icon), stringResource(label), Modifier.size(22.dp)) }

/** Progress and problems, on top of the picture. [onConsole] is null while the console is visible anyway. */
@Composable
private fun BoxScope.Overlay(status: VmStatus, mode: BootMode, frameRate: Int, onConsole: (() -> Unit)?, onClose: () -> Unit) {
    val failure = status.guestFailure
    when {
        status.crash != null -> Panel {
            val crash = status.crash!!
            Text(stringResource(R.string.crash_title), style = MaterialTheme.typography.titleMedium)
            Text(
                if (crash.outOfMemory) stringResource(R.string.crash_memory) else crash.messages.ifEmpty { stringResource(R.string.crash_unknown, crash.exitCode) },
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onClose) { Text(stringResource(R.string.action_close)) }
                if (onConsole != null) TextButton(onClick = onConsole) { Text(stringResource(R.string.action_console)) }
            }
        }
        status.phase == VmPhase.STOPPING -> Panel {
            Text(stringResource(R.string.notification_stopping), style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        failure != null -> Banner(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer) {
            Text(stringResource(R.string.guest_failure, failure), Modifier.weight(1f, fill = false), maxLines = 3, style = MaterialTheme.typography.bodyMedium)
            if (onConsole != null) {
                TextButton(onClick = onConsole, colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current)) {
                    Text(stringResource(R.string.action_console))
                }
            }
        }
        status.paused -> Banner { Text(stringResource(R.string.notification_paused)) }
        status.phase == VmPhase.BOOTING && status.screenUsable -> Banner { Text(stringResource(R.string.step_apps), style = MaterialTheme.typography.bodyMedium) }
        status.phase == VmPhase.BOOTING -> Panel { BootProgress(status, mode) }
    }
    if (frameRate >= 0) {
        Text(
            stringResource(R.string.frames_per_second, frameRate),
            Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            color = Color.White, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun BootProgress(status: VmStatus, mode: BootMode) {
    var seconds by remember(status.startedAt) { mutableLongStateOf(0L) }
    LaunchedEffect(status.startedAt) {
        while (true) {
            seconds = maxOf(0, (SystemClock.elapsedRealtime() - status.startedAt) / 1000)
            delay(500)
        }
    }
    val position = status.steps.indexOf(status.step).coerceAtLeast(0)
    Text(stringResource(status.step.label), style = MaterialTheme.typography.titleMedium)
    LinearProgressIndicator(progress = { (position + 1f) / (status.steps.size + 1) }, modifier = Modifier.fillMaxWidth())
    Text(
        stringResource(R.string.boot_progress, position + 1, status.steps.size, seconds / 60, seconds % 60),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (mode == BootMode.DASHBOARD && status.step >= BootStep.GRAPHICS) {
        Text(stringResource(R.string.boot_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BoxScope.Panel(content: @Composable ColumnScope.() -> Unit) = Surface(
    Modifier.align(Alignment.Center).padding(8.dp).widthIn(max = 420.dp).fillMaxWidth(0.9f),
    shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
    contentColor = MaterialTheme.colorScheme.onSurface,
) { Column(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp), content = content) }

@Composable
private fun BoxScope.Banner(
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable RowScope.() -> Unit,
) = Surface(
    Modifier.align(Alignment.BottomCenter).padding(8.dp).widthIn(max = 640.dp),
    shape = MaterialTheme.shapes.medium, color = color.copy(alpha = 0.94f), contentColor = contentColor,
) { Row(Modifier.padding(14.dp, 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically, content) }

@Composable
private fun KeepScreenOn() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable
private fun FullScreen(enabled: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, enabled) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
