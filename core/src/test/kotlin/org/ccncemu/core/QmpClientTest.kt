package org.ccncemu.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread

class QmpClientTest {
    private val requests = PipedInputStream()
    private val answers = PipedOutputStream()
    private val client = QmpClient(PipedInputStream(answers), PipedOutputStream(requests), timeoutMillis = 300)
    private val received = requests.bufferedReader()

    init {
        thread(isDaemon = true) { client.run() }
    }

    private fun answer(text: String) {
        answers.write("$text\n".toByteArray())
        answers.flush()
    }

    private fun answerNext(fields: String): JSONObject {
        val request = JSONObject(received.readLine())
        answer("""{"id": ${request["id"]}, $fields}""")
        return request
    }

    @Test
    fun `skips the greeting and events`() {
        answer("""{"QMP": {"version": {}, "capabilities": []}}""")
        val server = thread {
            answer("""{"event": "RESUME"}""")
            assertEquals("qmp_capabilities", answerNext(""""return": {}""")["execute"])
        }
        client.negotiate()
        server.join()
    }

    @Test
    fun `reports what QEMU says about an error`() {
        thread { answerNext(""""error": {"class": "GenericError", "desc": "no such property"}""") }
        assertEquals("no such property", assertThrows(IOException::class.java) { client.setClockDivisor(3) }.message)
    }

    @Test
    fun `does not take a late answer for the next one`() {
        assertThrows(IOException::class.java) { client.execute("stop") }
        val server = thread {
            answerNext(""""return": {}""")
            answerNext(""""error": {"desc": "second"}""")
        }
        assertEquals("second", assertThrows(IOException::class.java) { client.execute("cont") }.message)
        server.join()
    }

    @Test
    fun `ends with the connection`() {
        val server = thread { received.readLine(); answers.close() }
        assertEquals("QEMU is gone", assertThrows(IOException::class.java) { client.execute("stop") }.message)
        server.join()
        assertThrows(IOException::class.java) { client.execute("cont") }
    }
}
