package com.mahmoudadel.masmirror.phone

import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * Every step of a pairing attempt, with the raw bytes the TV answered, in hex.
 *
 * Without a screen on the TV and without adb on his phone, this is the only way to see
 * what the TV actually said: which step was reached and what came back.
 */
object PairingTrace {
    private const val MAX = 400
    private val lines = Collections.synchronizedList(ArrayList<String>())

    fun clear() {
        lines.clear()
    }

    fun add(line: String) {
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(lines) {
            if (lines.size >= MAX) lines.removeAt(0)
            lines.add("$stamp  $line")
        }
    }

    fun hex(label: String, data: ByteArray) {
        val text = if (data.isEmpty()) "(فاضي)" else data.joinToString(" ") { String.format("%02x", it) }
        add("$label (${data.size} بايت): $text")
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    fun isEmpty(): Boolean = lines.isEmpty()
}
