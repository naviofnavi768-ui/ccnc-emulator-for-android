package org.ccncemu.android

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.ccncemu.android.vm.AndroidPlatform
import org.ccncemu.android.vm.NativeProcess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class NativeProcessTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun shell(script: String, vararg files: ParcelFileDescriptor) = NativeProcess.start(listOf("/system/bin/sh", "-c", script), files.toList())

    @Test
    fun passesFilesAndStandardStreams() {
        val files = listOf("first", "second").map { text ->
            File(context.cacheDir, text).apply { writeText(text) }.let { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        }
        val process = shell("read line; echo \"\$line\" \$(cat <&3) \$(cat <&4); echo problem >&2; exit 3", *files.toTypedArray())
        files.forEach { it.close() }
        process.input.use { it.write("hello\n".toByteArray()) }
        assertEquals("hello first second\n", process.output.reader().readText())
        assertEquals("problem\n", process.errors.reader().readText())
        assertEquals(3, process.waitFor())
        process.kill() // does nothing any more
    }

    @Test
    fun inheritsNothingElse() {
        val process = shell("ls -l /proc/self/fd")
        process.input.close()
        // ls itself opens the directory that it lists.
        val open = process.output.reader().readLines().filter { "->" in it && "-> /proc/" !in it }
        process.waitFor()
        assertEquals(open.joinToString("\n"), 3, open.size)
    }

    @Test
    fun reportsSignals() {
        val process = shell("sleep 100")
        process.kill()
        assertEquals(-9, process.waitFor())
    }

    @Test
    fun explainsWhyAProgramDoesNotStart() {
        val error = assertThrows(IOException::class.java) { NativeProcess.start(listOf("/nonexistent/program")) }
        assertTrue(error.message, "No such file" in error.message!!)
    }

    @Test
    fun runsTheToolsInThePackage() {
        val image = File(context.cacheDir, "test.qcow2")
        AndroidPlatform(context).runQemuImg(listOf("create", "-q", "-f", "qcow2", image.path, "12G"))
        assertTrue(image.length() in 1..1_000_000)
        val error = assertThrows(IOException::class.java) { AndroidPlatform(context).runQemuImg(listOf("info", "/nonexistent.qcow2")) }
        assertTrue(error.message, "nonexistent" in error.message!!)
    }
}
