package org.ccncemu.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Client for QEMU's machine protocol: one JSON object per line in each direction. */
class QmpClient(input: InputStream, private val output: OutputStream, private val timeoutMillis: Long = 10_000) {
    private val reader = input.bufferedReader()
    private val replies = LinkedBlockingQueue<JSONObject>()
    private var lastId = 0
    @Volatile private var ended = false

    /** Handles incoming messages until the connection ends; call it on a thread of its own. */
    fun run() {
        try {
            while (true) {
                val message = JSONObject(reader.readLine() ?: return)
                if (message.has("return") || message.has("error")) replies.add(message)
            }
        } catch (error: JSONException) {
            throw IOException("unexpected answer from QEMU", error)
        } finally {
            ended = true
            replies.add(JSONObject())
        }
    }

    /** Must be the first command of a connection. */
    fun negotiate() = execute("qmp_capabilities")

    @Synchronized
    fun execute(command: String, arguments: JSONObject? = null) {
        if (ended) throw IOException("QEMU is gone")
        val id = ++lastId
        val request = JSONObject().put("execute", command).put("id", id)
        if (arguments != null) request.put("arguments", arguments)
        output.write("$request\n".toByteArray())
        output.flush()
        while (true) {
            val reply = replies.poll(timeoutMillis, TimeUnit.MILLISECONDS) ?: throw IOException("QEMU does not answer")
            // The late answer to a command that was given up.
            if (reply.has("id") && reply.getInt("id") != id) continue
            if (reply.has("return")) return
            throw IOException(reply.optJSONObject("error")?.optString("desc") ?: "QEMU is gone")
        }
    }

    fun setClockDivisor(divisor: Int) = execute(
        "qom-set",
        JSONObject().put("path", "/machine").put("property", "x-clock-divisor").put("value", divisor),
    )
}
