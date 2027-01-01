package com.pocketledger.app

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Saves the last crash to a private file so the app can show it on the next launch.
 * Contains only the error and stack trace, never statement data.
 */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "last-crash.txt")

    fun install(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { file(ctx).writeText(describe(e)) }
            previous?.uncaughtException(thread, e)
        }
    }

    fun describe(e: Throwable): String {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        return "Pocket Ledger ${BuildInfo.VERSION} on Android ${android.os.Build.VERSION.RELEASE} " +
            "(${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL})\n\n" + sw.toString().take(6000)
    }

    /** Returns the saved crash once, then forgets it. */
    fun takeLast(ctx: Context): String? {
        val f = file(ctx)
        if (!f.exists()) return null
        return runCatching { f.readText() }.getOrNull().also { f.delete() }
    }
}

object BuildInfo { const val VERSION = "0.2.0" }
