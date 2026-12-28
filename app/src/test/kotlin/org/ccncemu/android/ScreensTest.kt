package org.ccncemu.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import org.ccncemu.android.ui.CcncTheme
import org.ccncemu.android.ui.CheckDialog
import org.ccncemu.android.ui.ConsoleView
import org.ccncemu.android.ui.HelpScreen
import org.ccncemu.android.ui.MachineActions
import org.ccncemu.android.ui.MachineScreen
import org.ccncemu.android.ui.SetupActions
import org.ccncemu.android.ui.SetupScreen
import org.ccncemu.android.ui.SetupState
import org.ccncemu.android.vm.DocumentProblem
import org.ccncemu.android.vm.FirmwareState
import org.ccncemu.android.vm.StartProblem
import org.ccncemu.core.Accelerator
import org.ccncemu.core.BootMode
import org.ccncemu.core.BootStep
import org.ccncemu.core.Brand
import org.ccncemu.core.GuestMessage
import org.ccncemu.core.ImageFormat
import org.ccncemu.core.ImageInfo
import org.ccncemu.core.ImageProblem
import org.ccncemu.core.VmCrash
import org.ccncemu.core.VmPhase
import org.ccncemu.core.VmStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

private const val PHONE = "w412dp-h915dp-420dpi"
private const val PHONE_SIDEWAYS = "w915dp-h412dp-land-420dpi"

/** Shows every screen in its main states; pictures are stored in app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ko-rKR-$PHONE")
class ScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val firmware = Document("content://firmware", "1_gos1-fs_7_ext4.img")
    private val limits = DeviceLimits(totalMemoryMib = 7600, processors = 8)
    private val settings = Settings(firmware = firmware, memoryMib = limits.defaultMemoryMib, cpus = limits.defaultCpus)
    private val usable = FirmwareState.Usable(firmware, ImageInfo.Usable(ImageFormat.RAW, 12_348_030_976, "rootfs", "f"), 23_592_960)
    private val log = mutableListOf<String>()

    private val setupActions = object : SetupActions {
        override fun chooseFirmware() { log += "firmware" }
        override fun forgetFirmware() { log += "forget" }
        override fun chooseUsb() { log += "usb" }
        override fun change(change: (Settings) -> Settings) { log += change(settings).toString() }
        override fun resetSavedState() { log += "reset" }
        override fun start(mode: BootMode) { log += "start $mode" }
        override fun dismissProblem() { log += "dismiss" }
    }
    private val machineActions = object : MachineActions {
        override fun functionKey(number: Int) { log += "F$number" }
        override fun pause(paused: Boolean) { log += "pause $paused" }
        override fun powerOff() { log += "power off" }
        override fun close() { log += "close" }
        override fun rotate(landscape: Boolean) { log += "rotate $landscape" }
    }

    private fun show(name: String?, dark: Boolean? = null, content: @Composable () -> Unit) {
        compose.setContent { CcncTheme(dark ?: isSystemInDarkTheme()) { content() } }
        name?.let(::save)
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val main = compose.activity.window.decorView
        val bitmap = createBitmap(main.width, main.height)
        val canvas = Canvas(bitmap)
        // Dialogs are windows of their own, on top of a darkened screen.
        WindowInspector.getGlobalWindowViews().sortedBy { it !== main }.forEach { view ->
            if (view !== main) canvas.drawColor(0x99000000.toInt())
            canvas.withTranslation((main.width - view.width) / 2f, (main.height - view.height) / 2f) { view.draw(this) }
        }
        val directory = File(System.getProperty("ccnc.screenshots")!!).apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun setup(firmware: FirmwareState, settings: Settings = this.settings, problem: StartProblem? = null) =
        SetupState(settings, firmware, limits, Accelerator.TCG, problem = problem)

    @Test
    fun `starts out asking for a firmware`() {
        show("setup-empty") { SetupScreen(setup(FirmwareState.None, settings.copy(firmware = null)), setupActions) {} }
        compose.onNodeWithText("대시보드 시작").assertIsNotEnabled()
        compose.onNodeWithText("이미지 선택").performClick()
        compose.onNodeWithText("자가 진단").performScrollTo()
        save("setup-empty-end")
        compose.onAllNodes(hasText("실행"))[0].performClick()
        assertEquals(listOf("firmware", "start SELF_TEST"), log)
    }

    @Test
    fun `offers the dashboard for a usable image`() {
        show("setup-ready") { SetupScreen(setup(usable, settings.copy(brand = Brand.KIA)), setupActions) {} }
        compose.onNodeWithText("대시보드 시작").assertIsEnabled().performClick()
        compose.onNodeWithText("점검").performClick()
        compose.onNodeWithText("현대").performClick()
        compose.onNodeWithText("초기화").performScrollTo()
        save("setup-ready-middle")
        compose.onNodeWithText("초기화").performClick()
        compose.onNodeWithText("저장된 변경 사항을 지울까요?").assertExists()
        assertEquals(listOf("start DASHBOARD", "start CHECK_FIRMWARE", settings.copy(brand = Brand.HYUNDAI).toString()), log)
    }

    @Test
    fun `explains an unusable image`() {
        val problem = DocumentProblem.Image(ImageInfo.Unusable(ImageProblem.TRUNCATED, 12_348_030_976), 4_294_967_295)
        show("setup-truncated") { SetupScreen(setup(FirmwareState.Unusable(firmware, problem)), setupActions) {} }
        compose.onNodeWithText("파일이 잘렸습니다", substring = true).assertExists()
        compose.onNodeWithText("대시보드 시작").assertIsNotEnabled()
    }

    @Test
    fun `explains why nothing starts`() {
        show("setup-problem") { SetupScreen(setup(usable, problem = StartProblem.NoPayload), setupActions) {} }
        compose.onNodeWithText("닫기").performClick()
        assertEquals(listOf("dismiss"), log)
    }

    @Test
    @Config(qualifiers = "+night")
    fun `help in dark colours, with licences`() {
        show("help") { HelpScreen {} }
        compose.onNodeWithText("Kotlin and AndroidX").performScrollTo()
        save("help-end")
        compose.onNodeWithText("Kotlin and AndroidX").performClick()
        compose.onNodeWithText("Apache License", substring = true).assertExists()
        save("licence")
    }

    @Test
    fun `lists the results of a check`() {
        val checks = listOf("firmware programs run (ARM64)", "firmware release file", "applications directory", "Python for the lab services", "original compositor")
        val status = status(BootMode.CHECK_FIRMWARE, BootStep.CHECKS, VmPhase.STOPPED).copy(
            firmwareName = "Mock ccNC", checks = checks.map { GuestMessage.Check(it, true) }, checksPassed = true,
        )
        show("check") { CheckDialog(status, {}, {}) }
        compose.onNodeWithText("✓ 순정 화면 합성기").assertExists()
        compose.onNodeWithText("이 펌웨어로 대시보드를 시작해 볼 수 있습니다.").assertExists()
    }

    private fun status(mode: BootMode, step: BootStep, phase: VmPhase = VmPhase.BOOTING): VmStatus {
        val steps = when (mode) {
            BootMode.DASHBOARD -> BootStep.entries - listOf(BootStep.USB, BootStep.CHECKS, BootStep.SELF_TEST)
            BootMode.SELF_TEST -> listOf(BootStep.KERNEL, BootStep.SELF_TEST)
            else -> listOf(BootStep.KERNEL, BootStep.FIRMWARE, BootStep.PAYLOAD, BootStep.CHECKS)
        }
        return VmStatus(phase, steps, step, startedAt = android.os.SystemClock.elapsedRealtime() - 83_000)
    }

    @Composable
    private fun Machine(status: VmStatus, mode: BootMode = BootMode.DASHBOARD, picture: String? = "media.png", frameRate: Int = -1) = MachineScreen(
        status, mode, frameRate, machineActions,
        picture = { modifier ->
            val file = File(System.getProperty("user.dir"), "../core/build/screenshots/$picture")
            android.graphics.BitmapFactory.decodeFile(file.path)?.takeIf { picture != null }?.let { Image(it.asImageBitmap(), null, modifier) }
        },
        console = { modifier ->
            ConsoleView(
                listOf("CCNC_STAGE: firmware", "CCNC_STAGE: payload", "CCNC_STAGE: graphics", "CCNC_BRAND_READY: KIA", "CCNC_ROUTING_READY: original SOME/IP router, guest-local transport", "~ # "),
                { log += "command $it" }, modifier,
            )
        },
    )

    @Test
    @Config(qualifiers = "+$PHONE_SIDEWAYS")
    fun `shows progress while booting`() {
        show("machine-booting", dark = true) { Machine(status(BootMode.DASHBOARD, BootStep.SERVICES), picture = null) }
        compose.onNodeWithText("차량 서비스 시작").assertExists()
        compose.onNodeWithText("홈").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "+$PHONE_SIDEWAYS")
    fun `offers the function keys once everything is ready`() {
        show("machine-ready", dark = true) { Machine(status(BootMode.DASHBOARD, BootStep.APPS, VmPhase.READY), frameRate = 7) }
        compose.onNodeWithText("미디어").assertIsEnabled().performClick()
        compose.onNodeWithContentDescription("일시정지").performClick()
        compose.onNodeWithContentDescription("세로 화면으로").performClick()
        compose.onNodeWithContentDescription("끄기").performClick()
        compose.onNodeWithContentDescription("콘솔").performClick()
        save("machine-console")
        assertEquals(listOf("F2", "pause true", "rotate false", "power off"), log)
    }

    @Test
    fun `shows the console below the picture when held upright`() {
        show("machine-upright", dark = true) { Machine(status(BootMode.DASHBOARD, BootStep.APPS)) }
        compose.onNodeWithText("명령 입력", substring = true).performTextInput("ccnc")
        compose.onNodeWithContentDescription("보내기").performClick()
        assertEquals(listOf("command ccnc"), log)
    }

    @Test
    @Config(qualifiers = "+$PHONE_SIDEWAYS")
    fun `explains a failed start-up`() {
        val failed = status(BootMode.DASHBOARD, BootStep.APPS, VmPhase.READY).copy(guestFailure = "phonehmi did not become ready")
        show("machine-failure", dark = true) { Machine(failed) }
        compose.onNodeWithText("미디어").assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "+$PHONE_SIDEWAYS")
    fun `explains a sudden end`() {
        val crashed = status(BootMode.DASHBOARD, BootStep.APPS, VmPhase.STOPPED).copy(crash = VmCrash(-9, ""))
        show("machine-crash", dark = true) { Machine(crashed) }
        compose.onNodeWithText("메모리를 줄이거나", substring = true).assertExists()
        compose.onNodeWithText("닫기").performClick()
        assertEquals(listOf("close"), log)
    }
}
