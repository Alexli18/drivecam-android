package com.rut.drivecam

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Minimal Google Drive v3 REST client: find/create folder, resumable upload. */
object DriveApi {
    const val FOLDER_NAME = "DriveCam"
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val VIDEO = "video/mp4".toMediaType()

    class HttpError(val code: Int, body: String) : IOException("HTTP $code: $body")

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(15, TimeUnit.MINUTES)
        .build()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("drive", Context.MODE_PRIVATE)

    fun forgetFolder(ctx: Context, email: String) {
        prefs(ctx).edit().remove("folder_$email").apply()
    }

    /** Returns the id of the "DriveCam" folder in this user's Drive, creating it if needed. */
    fun ensureFolder(ctx: Context, email: String, token: String): String {
        prefs(ctx).getString("folder_$email", null)?.let { return it }

        val q = "name='$FOLDER_NAME' and mimeType='application/vnd.google-apps.folder' and trashed=false"
        val url = "https://www.googleapis.com/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("fields", "files(id)")
            .addQueryParameter("spaces", "drive")
            .build()
        val found = JSONObject(call(Request.Builder().url(url).auth(token).build()))
            .getJSONArray("files")

        val id = if (found.length() > 0) {
            found.getJSONObject(0).getString("id")
        } else {
            val body = JSONObject()
                .put("name", FOLDER_NAME)
                .put("mimeType", "application/vnd.google-apps.folder")
                .toString().toRequestBody(JSON)
            val req = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/files?fields=id")
                .auth(token).post(body).build()
            JSONObject(call(req)).getString("id")
        }
        prefs(ctx).edit().putString("folder_$email", id).apply()
        return id
    }

    /** All folders this app created in the user's Drive (drive.file scope only sees those). */
    fun listFolders(token: String): List<Pair<String, String>> {
        val url = "https://www.googleapis.com/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", "mimeType='application/vnd.google-apps.folder' and trashed=false")
            .addQueryParameter("fields", "files(id,name)")
            .addQueryParameter("orderBy", "name")
            .addQueryParameter("pageSize", "200")
            .addQueryParameter("spaces", "drive")
            .build()
        val arr = JSONObject(call(Request.Builder().url(url).auth(token).build())).getJSONArray("files")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            o.getString("id") to o.getString("name")
        }
    }

    /** Creates a folder at the top level of My Drive and returns its id. */
    fun createFolder(token: String, name: String): String {
        val body = JSONObject()
            .put("name", name)
            .put("mimeType", "application/vnd.google-apps.folder")
            .toString().toRequestBody(JSON)
        val req = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files?fields=id")
            .auth(token).post(body).build()
        return JSONObject(call(req)).getString("id")
    }

    /** Folder chosen by the user for new clips (null = default "DriveCam" folder). */
    fun selectedFolderId(ctx: Context, email: String): String? =
        prefs(ctx).getString("target_$email", null)

    fun selectedFolderName(ctx: Context, email: String): String =
        prefs(ctx).getString("target_name_$email", null) ?: FOLDER_NAME

    fun defaultFolderId(ctx: Context, email: String): String? =
        prefs(ctx).getString("folder_$email", null)

    fun selectFolder(ctx: Context, email: String, id: String, name: String) {
        prefs(ctx).edit().putString("target_$email", id).putString("target_name_$email", name).apply()
    }

    fun clearSelectedFolder(ctx: Context, email: String) {
        prefs(ctx).edit().remove("target_$email").remove("target_name_$email").apply()
    }

    /** Resumable upload (works for big files, streams from disk). */
    fun upload(token: String, folderId: String, file: File) {
        val meta = JSONObject()
            .put("name", file.name)
            .put("parents", JSONArray().put(folderId))
            .toString().toRequestBody(JSON)
        val init = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id")
            .auth(token)
            .header("X-Upload-Content-Type", "video/mp4")
            .header("X-Upload-Content-Length", file.length().toString())
            .post(meta)
            .build()
        val location = http.newCall(init).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code, r.body?.string().orEmpty())
            r.header("Location") ?: throw IOException("Drive did not return an upload URL")
        }
        call(Request.Builder().url(location).put(file.asRequestBody(VIDEO)).build())
    }

    private fun Request.Builder.auth(token: String) = header("Authorization", "Bearer $token")

    private fun call(req: Request): String = http.newCall(req).execute().use { r ->
        val s = r.body?.string().orEmpty()
        if (!r.isSuccessful) throw HttpError(r.code, s)
        s
    }
}
