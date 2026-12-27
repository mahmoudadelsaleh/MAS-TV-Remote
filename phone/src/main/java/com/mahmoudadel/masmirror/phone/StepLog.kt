package com.mahmoudadel.masmirror.phone

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A timestamped breadcrumb trail, so the next start can show what the last one reached. */
object StepLog {
    private const val FILE = "steps.txt"
    private const val MAX = 200

    fun add(context: Context, line: String) {
        try {
            val file = File(context.filesDir, FILE)
            val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            file.appendText("$stamp  $line\n")
            if (file.length() > 32_000) {
                val kept = file.readLines().takeLast(MAX)
                file.writeText(kept.joinToString("\n") + "\n")
            }
        } catch (_: Throwable) {
        }
    }

    fun read(context: Context): String = try {
        File(context.filesDir, FILE).takeIf { it.exists() }?.readText() ?: ""
    } catch (_: Throwable) {
        ""
    }

    fun clear(context: Context) {
        try { File(context.filesDir, FILE).delete() } catch (_: Throwable) {}
    }
}
