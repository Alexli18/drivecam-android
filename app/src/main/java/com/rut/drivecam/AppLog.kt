package com.rut.drivecam

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small diagnostic log kept in the app's private storage (max ~256 KB).
 * Email addresses are masked. The log leaves the phone only when the user
 * taps "Report a problem" and sends the email themselves.
 */
object AppLog {
    private const val TAG = "DriveCam"
    private const val MAX_BYTES = 256 * 1024
    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile private var file: File? = null

    fun init(ctx: Context) {
        if (file == null) file = File(ctx.applicationContext.filesDir, "drivecam.log")
    }

    fun i(ctx: Context, msg: String) = write(ctx, "I", msg, null)
    fun w(ctx: Context, msg: String, t: Throwable? = null) = write(ctx, "W", msg, t)
    fun e(ctx: Context, msg: String, t: Throwable? = null) = write(ctx, "E", msg, t)

    @Synchronized
    private fun write(ctx: Context, level: String, msg: String, t: Throwable?) {
        init(ctx)
        val text = redact(msg) + (t?.let { "\n" + redact(Log.getStackTraceString(it).ifEmpty { it.toString() }) } ?: "")
        when (level) {
            "E" -> Log.e(TAG, text)
            "W" -> Log.w(TAG, text)
            else -> Log.i(TAG, text)
        }
        val f = file ?: return
        try {
            if (f.length() > MAX_BYTES) f.writeText(f.readText().takeLast(MAX_BYTES / 2))
            f.appendText("${time.format(Date())} $level $text\n")
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun read(ctx: Context): String {
        init(ctx)
        return try { file?.takeIf { it.exists() }?.readText().orEmpty() } catch (_: Exception) { "" }
    }

    fun redact(s: String) = EMAIL.replace(s, "<email>")

    /** Records crashes so the next launch can offer to send a report. */
    fun installCrashHandler(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            try {
                e(app, "CRASH in thread ${thread.name}", ex)
                app.getSharedPreferences("diag", Context.MODE_PRIVATE).edit().putBoolean("crashed", true).commit()
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, ex)
        }
    }
}
