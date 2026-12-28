package org.ccncemu.android

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.ccncemu.android.ui.MainActivity
import org.ccncemu.core.BootMode
import org.ccncemu.core.Brand
import org.ccncemu.core.VmPhase
import org.ccncemu.core.VmSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * Uses the installed app like a person would: starts QEMU, touches the picture, reads the console.
 *
 * Instrumentation arguments:
 *   firmware  path of an image made by tests/mock-firmware, readable by the app
 *   document  name of a copy of it in the Download folder
 *   slowness  factor for all time limits, for devices without hardware acceleration
 */
@RunWith(AndroidJUnit4::class)
class MachineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val application = CcncApplication.of(context)
    private val controller = application.controller
    private val slowness = arguments.getString("slowness")?.toInt() ?: 1

    @Before
    fun open() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        find(R.string.firmware_title)
    }

    @After
    fun stop() {
        controller.session.value?.run {
            kill()
            awaitExit(10_000)
        }
        controller.dismiss()
    }

    private fun text(id: Int) = context.getString(id)

    private fun find(id: Int): UiObject2 =
        checkNotNull(device.wait(Until.findObject(By.text(text(id))), 30_000L * slowness)) { "not on the screen: ${text(id)}" }

    private fun await(description: String, seconds: Int, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1000L * slowness
        while (!condition()) {
            val session = controller.session.value
            if (SystemClock.elapsedRealtime() > end || session?.status?.value?.phase == VmPhase.STOPPED) {
                save("failure")
                throw AssertionError(
                    "no $description; ${controller.problem.value}; ${session?.status?.value}; windows: ${windows()}\n" +
                        session?.console?.snapshot()?.takeLast(40)?.joinToString("\n"),
                )
            }
            Thread.sleep(50)
        }
    }

    private fun windows() = Regex("""Window #\d+ Window\{\S+ \S+ (\S+)\}""").findAll(device.executeShellCommand("dumpsys window windows")).map { it.groupValues[1] }.toList()

    /** Android explains the full screen once to everyone, in a window that keeps all touches to itself. */
    private fun confirmFullScreen() {
        if (Settings.Secure.getString(context.contentResolver, "immersive_mode_confirmations") == "confirmed") return
        device.wait(Until.findObject(By.res(Pattern.compile(".*:id/ok"))), 5000)?.click()
    }

    private fun started(mode: BootMode, seconds: Int): VmSession {
        await("machine", 60) { controller.session.value != null }
        confirmFullScreen()
        val session = controller.session.value!!
        assertEquals(mode, session.config.mode)
        await("start of $mode", seconds) { session.status.value.phase == VmPhase.READY }
        assertNull(session.status.value.guestFailure)
        Log.i("ccnc-test", "$mode ready after ${session.status.value.bootMillis} ms")
        return session
    }

    private fun VmSession.said(text: String) = console.snapshot().any { text in it }

    /** A tap at a position of the guest's 1920x720 screen, through Android's own input system. */
    private fun tapGuest(x: Int, y: Int) {
        val corner = IntArray(2)
        lateinit var picture: View
        instrumentation.runOnMainSync {
            picture = WindowInspector.getGlobalWindowViews().flatMap { (it as? ViewGroup)?.descendants?.toList().orEmpty() }.single { it is SurfaceView }
            picture.getLocationOnScreen(corner)
        }
        // The view may be larger than the picture, which is centred and keeps its shape.
        val scale = minOf(picture.width / 1920f, picture.height / 720f)
        device.click(
            corner[0] + (picture.width / 2 + (x - 960) * scale).toInt(),
            corner[1] + (picture.height / 2 + (y - 360) * scale).toInt(),
        )
    }

    private fun save(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val directory = File(context.filesDir, "screenshots").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun selfTest() {
        scrollIntoView(R.string.tool_self_test)
        runButtonNextTo(R.string.tool_self_test).click()
        val session = started(BootMode.SELF_TEST, 60)
        await("picture", 20) { session.screen.width == 1920 }
        assertEquals("one QEMU child process", 1, qemuProcesses())
        tapGuest(700, 250)
        await("touch", 20) { session.said("CCNC_SELFTEST_TOUCH: up") }
        val touched = session.console.snapshot().first { "CCNC_SELFTEST_TOUCH: down" in it }.trim().split(' ')
        assertTrue(touched.toString(), touched[2].toInt() in 690..710 && touched[3].toInt() in 240..260)
        checkNotNull(device.findObject(By.text("F2"))) { "no F2 button" }.click()
        await("key", 20) { session.said("CCNC_SELFTEST_KEY: 60") }
        await("sound", 20) { session.said("CCNC_SELFTEST_SOUND: played") }
        Thread.sleep(1000L * slowness)
        save("self-test")

        device.findObject(By.desc(text(R.string.action_power_off))).click()
        device.wait(Until.findObject(By.text(text(R.string.action_power_off))), 10_000L * slowness).click()
        assertTrue("power off", session.awaitExit(20_000L * slowness))
        find(R.string.firmware_title)
        assertEquals("no QEMU left behind", 0, qemuProcesses())
    }

    private fun qemuProcesses() = File("/proc").listFiles().orEmpty().count {
        it.name.toIntOrNull() != null && runCatching { "libqemu-system" in File(it, "cmdline").readText() }.getOrDefault(false)
    }

    private fun scrollIntoView(id: Int) {
        repeat(10) {
            if (device.findObject(By.text(text(id))) != null) return
            device.swipe(device.displayWidth / 2, device.displayHeight * 2 / 3, device.displayWidth / 2, device.displayHeight / 3, 20)
        }
    }

    private fun runButtonNextTo(id: Int): UiObject2 {
        val row = device.findObject(By.text(text(id))).visibleBounds
        return device.findObjects(By.text(text(R.string.action_run))).minBy { kotlin.math.abs(it.visibleBounds.centerY() - row.centerY()) }
    }

    /** Sets the mock firmware without Android's file chooser, which not every test device has. */
    private fun chooseMockFirmware() {
        val path = arguments.getString("firmware")
        assumeTrue("pass -e firmware PATH", path != null)
        application.settings.update {
            it.copy(
                firmware = Document("file://$path", "mock.img"), brand = Brand.KIA, memoryMib = 2048, saveState = true, showFrameRate = true,
            )
        }
        find(R.string.firmware_check)
    }

    private fun checkFirmware() {
        find(R.string.firmware_check).click()
        await("machine", 60) { controller.session.value != null }
        await("result", 90) { controller.session.value!!.status.value.phase == VmPhase.STOPPED }
        val session = controller.session.value!!
        assertEquals(session.console.snapshot().joinToString("\n"), true, session.status.value.checksPassed)
        find(R.string.check_passed)
        find(R.string.action_close).click()
    }

    @Test
    fun checksMockFirmware() {
        chooseMockFirmware()
        checkFirmware()
    }

    /** The way that every real image takes: Android's file chooser and the descriptor that it grants. */
    @Test
    fun checksDocumentFromFileChooser() {
        val name = arguments.getString("document")
        assumeTrue("pass -e document NAME", name != null)
        application.settings.update { it.copy(firmware = null) }
        find(R.string.firmware_choose).click()
        val entry = device.wait(Until.findObject(By.text(name!!)), 30_000L * slowness)
        save("file-chooser")
        checkNotNull(entry) { "the file chooser does not show $name; ${windows()}" }.click()
        find(R.string.firmware_check)
        assertEquals("content", Uri.parse(application.settings.settings.value.firmware!!.uri).scheme)
        checkFirmware()
        save("checked")
    }

    @Test
    fun dashboardWithMockFirmware() {
        chooseMockFirmware()
        find(R.string.action_start).click()
        val session = started(BootMode.DASHBOARD, 300)
        tapGuest(960, 420)
        await("touch", 30) { session.said("CCNC_MOCK_TOUCH: homehmi B") }
        save("dashboard")
        find(R.string.key_media).click()
        await("media screen", 30) { session.said("CCNC_MOCK_SHOWN: mediahomehmi") }
        Thread.sleep(2000L * slowness)
        save("media")

        device.pressHome()
        await("pause in the background", 20) { session.status.value.paused }
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        await("continue in front", 20) { !session.status.value.paused }
        session.powerOff()
        assertTrue("power off", session.awaitExit(30_000L * slowness))
        find(R.string.firmware_title)
    }
}
