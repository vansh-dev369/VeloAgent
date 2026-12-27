package com.phoneuse.velo

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight local crash & error recorder (no network uploads, never stores tokens/keys).
 * Lets the user copy the latest readable report in 1 tap from the VeloAgent Hub if anything goes wrong.
 */
object CrashGuard {
    private const val FILE_NAME = "velo_crash_log.txt"
    private const val MAX_BYTES = 24_000L

    @Volatile
    private var logFile: File? = null

    fun install(context: Context) {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        logFile = file
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record("UNCAUGHT[${thread.name}]", throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun record(tag: String, error: Throwable) {
        val file = logFile ?: return
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            val entry = buildString {
                appendLine("=== $stamp | $tag | ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}) ===")
                appendLine(sw.toString().take(3000))
                appendLine()
            }
            if (file.exists() && file.length() > MAX_BYTES) {
                val tail = file.readText().takeLast((MAX_BYTES / 2).toInt())
                file.writeText(tail)
            }
            file.appendText(entry)
        }
    }

    fun read(): String = runCatching {
        logFile?.takeIf { it.exists() }?.readText().orEmpty().trim()
    }.getOrDefault("")

    fun clear() {
        runCatching { logFile?.delete() }
    }
}
