package org.ccncemu.core

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** Turns the bytes of the serial console into plain lines and keeps the latest of them. */
class ConsoleLog(private val capacity: Int = 3000) {
    private enum class Escape { NONE, STARTED, SEQUENCE, TITLE }

    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val undecoded = ByteBuffer.allocate(16 * 1024)
    private val characters = CharBuffer.allocate(16 * 1024)
    private val lines = ArrayDeque<String>()
    private val current = StringBuilder()
    private var column = 0
    private var escape = Escape.NONE

    /** Grows with every change, so that a reader can tell whether to look again. */
    @Volatile
    var revision = 0L
        private set

    /** Adds output and returns the lines completed by it. */
    @Synchronized
    fun append(bytes: ByteArray, length: Int = bytes.size): List<String> {
        val completed = mutableListOf<String>()
        var offset = 0
        while (offset < length) {
            val count = minOf(length - offset, undecoded.remaining())
            undecoded.put(bytes, offset, count)
            offset += count
            undecoded.flip()
            characters.clear()
            decoder.decode(undecoded, characters, false)
            undecoded.compact()
            characters.flip()
            while (characters.hasRemaining()) accept(characters.get(), completed)
        }
        revision++
        return completed
    }

    /** Adds a line that does not come from the guest. */
    @Synchronized
    fun note(line: String) {
        store(line)
        revision++
    }

    /** All stored lines; the last one is still being written. */
    @Synchronized
    fun snapshot(): List<String> = lines.toList() + current.toString()

    private fun accept(character: Char, completed: MutableList<String>) {
        when (escape) {
            Escape.STARTED -> {
                escape = when (character) {
                    '[' -> Escape.SEQUENCE
                    ']' -> Escape.TITLE
                    else -> Escape.NONE
                }
                return
            }
            Escape.SEQUENCE -> {
                if (character in '@'..'~') {
                    escape = Escape.NONE
                    if (character == 'J' || character == 'K') current.setLength(minOf(column, current.length))
                }
                return
            }
            Escape.TITLE -> {
                if (character == '\u0007') escape = Escape.NONE else if (character == ESC) escape = Escape.STARTED
                return
            }
            Escape.NONE -> Unit
        }
        when {
            character == ESC -> escape = Escape.STARTED
            character == '\n' -> {
                val line = current.toString()
                current.setLength(0)
                column = 0
                store(line)
                completed += line
            }
            character == '\r' -> column = 0
            character == '\b' -> column = maxOf(0, column - 1)
            character == '\t' -> repeat(8 - column % 8) { write(' ') }
            character >= ' ' -> write(character)
        }
    }

    private fun write(character: Char) {
        if (column < current.length) current.setCharAt(column, character) else current.append(character)
        column++
    }

    private fun store(line: String) {
        lines.addLast(line)
        if (lines.size > capacity) lines.removeFirst()
    }

    private companion object {
        const val ESC = '\u001B'
    }
}
