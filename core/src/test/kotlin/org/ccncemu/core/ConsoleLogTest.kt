package org.ccncemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleLogTest {
    private val log = ConsoleLog(capacity = 5)

    private fun add(text: String) = log.append(text.toByteArray())

    @Test
    fun `returns completed lines without line ends`() {
        assertEquals(emptyList<String>(), add("CCNC_STAGE: fir"))
        assertEquals(listOf("CCNC_STAGE: firmware", ""), add("mware\r\n\r\nnext"))
        assertEquals(listOf("CCNC_STAGE: firmware", "", "next"), log.snapshot())
    }

    @Test
    fun `removes terminal control sequences`() {
        assertEquals(listOf("red plain"), add("\u001B[1;31mred\u001B[0m plain\r\n"))
        assertEquals(listOf("ab"), add("\u001B]0;title\u0007a\u001B[6nb\n"))
    }

    @Test
    fun `follows the cursor like a terminal`() {
        assertEquals(listOf("lt"), add("ls\b \bt\n"))
        assertEquals(listOf("100%"), add(" 50%\r100%\n"))
        assertEquals(listOf("~ # "), add("~ # wrong\r\u001B[J~ # \n"))
        assertEquals(listOf("a       b"), add("a\tb\n"))
    }

    @Test
    fun `joins characters that arrive in pieces`() {
        val bytes = "펌웨어\n".toByteArray()
        val lines = bytes.flatMap { log.append(byteArrayOf(it)) }
        assertEquals(listOf("펌웨어"), lines)
        assertEquals(1, log.append(byteArrayOf(0xFF.toByte(), '\n'.code.toByte())).size)
    }

    @Test
    fun `accepts more output at once than its buffers hold`() {
        val line = "x".repeat(100_000)
        assertEquals(listOf(line), add("$line\n"))
    }

    @Test
    fun `keeps only the latest lines`() {
        val before = log.revision
        repeat(8) { add("line $it\n") }
        assertEquals(listOf("line 3", "line 4", "line 5", "line 6", "line 7", ""), log.snapshot())
        assertTrue(log.revision > before)
    }
}
