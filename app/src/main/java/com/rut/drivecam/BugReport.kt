package com.rut.drivecam

import android.content.Context
import android.os.Build
import androidx.work.WorkManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Sends a problem report that becomes a GitHub issue in Alexli18/drivecam-android.
 * The app posts to a small Google Apps Script relay; the GitHub token lives only
 * in that script, never in the app.
 */
object BugReport {
    const val RELAY_URL = "https://script.google.com/macros/s/AKfycbyt4vKRxxWKEu6gR1VA-9yG8mH7yOb_0x-m4y1BwZP9gzTFBtJxL_CbBDoBWzOv1UiA/exec"
    private const val MAX_BODY = 60_000

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun deviceInfo(ctx: Context, reason: String?): String {
        val version = try {
            val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            @Suppress("DEPRECATION")
            "${p.versionName} (${if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()})"
        } catch (_: Exception) { "?" }
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val uploads = try {
            WorkManager.getInstance(ctx).getWorkInfosByTag(UploadWorker.TAG).get()
                .groupingBy { it.state }.eachCount().entries.joinToString { "${it.key}=${it.value}" }
        } catch (_: Exception) { "?" }
        return buildString {
            appendLine("Reason: ${reason ?: "user report"}")
            appendLine("App: DriveCam $version")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Language: ${Locale.getDefault()}")
            appendLine("Signed in: ${GoogleAuth.account(ctx) != null}")
            appendLine("Quality: ${if (prefs.getBoolean("hd720", false)) "720p" else "1080p"}, Wi-Fi only: ${prefs.getBoolean("wifiOnly", false)}, front camera: ${prefs.getBoolean("front", false)}")
            append("Uploads: ").append(uploads.ifEmpty { "none" })
        }
    }

    private fun title(reason: String?, description: String): String {
        val first = description.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(70)
        return "[Report] ${first ?: reason ?: "Problem report"} — ${Build.MANUFACTURER} ${Build.MODEL}"
    }

    private fun body(ctx: Context, reason: String?, description: String): String {
        val log = AppLog.read(ctx).lines().filter { it.isNotBlank() }.takeLast(200)
            .joinToString("\n").replace("```", "'''")
        val text = buildString {
            appendLine("### What happened")
            appendLine(AppLog.redact(description).ifBlank { "_(no description)_" })
            appendLine()
            appendLine("### Device")
            appendLine("```")
            appendLine(deviceInfo(ctx, reason))
            appendLine("```")
            appendLine()
            appendLine("<details><summary>App log (last 200 lines)</summary>")
            appendLine()
            appendLine("```")
            appendLine(log)
            appendLine("```")
            appendLine("</details>")
        }
        return if (text.length <= MAX_BODY) text else text.take(MAX_BODY - 20) + "\n```\n(truncated)"
    }

    /** Blocking network call: run off the main thread. Returns the new issue number. */
    fun post(ctx: Context, reason: String?, description: String): Int {
        val json = JSONObject()
            .put("app", "DriveCam")
            .put("title", title(reason, description))
            .put("body", body(ctx, reason, description))
            .toString()
        val req = Request.Builder()
            .url(RELAY_URL)
            .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { r ->
            val s = r.body?.string().orEmpty()
            val j = try { JSONObject(s) } catch (_: Exception) { throw IOException("Relay HTTP ${r.code}") }
            if (!j.optBoolean("ok")) throw IOException("Relay error: ${j.optString("error")}")
            return j.optInt("number")
        }
    }
}
