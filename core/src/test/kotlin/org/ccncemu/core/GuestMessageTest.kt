package org.ccncemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuestMessageTest {
    @Test
    fun `understands the messages of a successful start`() {
        val lines = """
            CCNC_STAGE: firmware
            CCNC_STAGE: payload
            CCNC_STAGE: graphics
            CCNC_BRAND_READY: KIA
            CCNC_ROUTING_READY: original SOME/IP router, guest-local transport
            CCNC_AUDIO_POLICY_STARTED: QEMU output HAL; OEM route/focus policy, ALSA HDA playback
            method return time=1798427612.186753 sender=:1.1 -> destination=:1.12 serial=3 reply_serial=2
            CCNC_HMI_READY: original homehmi foreground; guest 0; saved system language; simulated boot completion
            CCNC_UPDATE_SERVICE_READY: original com.mobis.swupdate
            CCNC_SETTINGS_READY: original setupmanager language/preferences backend
            CCNC_APPS_READY: Media, Phone, Audio and Settings preloaded; F1-F5 navigation, F6 welcome
            CCNC_STAGE: ready
        """.trimIndent().lines()
        assertEquals(
            listOf(
                GuestMessage.Step(BootStep.FIRMWARE), GuestMessage.Step(BootStep.PAYLOAD), GuestMessage.Step(BootStep.GRAPHICS),
                GuestMessage.Step(BootStep.SERVICES), GuestMessage.Step(BootStep.HOME), GuestMessage.Step(BootStep.APPS),
                GuestMessage.Ready, GuestMessage.ConsoleReady,
            ),
            lines.mapNotNull(GuestMessage::parse),
        )
    }

    @Test
    fun `understands the firmware check`() {
        assertEquals(GuestMessage.Check("original compositor", true), GuestMessage.parse("ok: original compositor"))
        assertEquals(GuestMessage.Check("applications directory", false), GuestMessage.parse("FAILED: applications directory"))
        assertEquals(GuestMessage.Firmware("Mock ccNC 1.0: test"), GuestMessage.parse("CCNC_FIRMWARE: Mock ccNC 1.0: test"))
        assertEquals(GuestMessage.ChecksDone(true), GuestMessage.parse("CCNC_SMOKE_EXIT=0"))
        assertEquals(GuestMessage.ChecksDone(false), GuestMessage.parse("CCNC_SMOKE_EXIT=1"))
    }

    @Test
    fun `reports failures with their description`() {
        assertEquals(
            GuestMessage.Failure("this ext4 image is not a ccNC root file system (no /ccos)"),
            GuestMessage.parse("CCNC_SETUP_FAILED: this ext4 image is not a ccNC root file system (no /ccos)"),
        )
        assertEquals(GuestMessage.Failure("phonehmi did not become ready"), GuestMessage.parse("CCNC_HMI_ERROR: phonehmi did not become ready"))
        assertEquals(GuestMessage.Failure("exit code 1"), GuestMessage.parse("CCNC_SELFTEST_FAILED: exit code 1"))
    }

    @Test
    fun `ignores messages about single requests and ordinary output`() {
        assertNull(GuestMessage.parse("CCNC_ANIMATION_ERROR: timed out"))
        assertNull(GuestMessage.parse("CCNC_MOCK_FPS: homehmi 3.0"))
        assertNull(GuestMessage.parse("echo CCNC_HMI_ERROR"))
        assertNull(GuestMessage.parse("~ # "))
        assertNull(GuestMessage.parse(""))
    }
}
