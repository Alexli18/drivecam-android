package com.rut.drivecam

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Uploads one finished 30-second clip to the Drive of the account that recorded it.
 * WorkManager keeps the queue even if the app is closed or the phone restarts,
 * and retries when the internet comes back. The local file is deleted only
 * after a successful upload.
 */
class UploadWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val path = inputData.getString(KEY_PATH) ?: return Result.failure()
        val email = inputData.getString(KEY_EMAIL) ?: return Result.failure()
        val file = File(path)
        if (!file.exists()) return Result.success()

        var token: String? = null
        return try {
            token = GoogleAuth.token(applicationContext, email)
            val chosen = inputData.getString(KEY_FOLDER)
            val folder = chosen ?: DriveApi.ensureFolder(applicationContext, email, token)
            try {
                DriveApi.upload(token, folder, file)
            } catch (e: DriveApi.HttpError) {
                if (e.code != 404) throw e
                // Folder was deleted by the user: fall back to the default "DriveCam" folder
                if (chosen != null && DriveApi.selectedFolderId(applicationContext, email) == chosen) {
                    DriveApi.clearSelectedFolder(applicationContext, email)
                }
                DriveApi.forgetFolder(applicationContext, email)
                DriveApi.upload(token, DriveApi.ensureFolder(applicationContext, email, token), file)
            }
            file.delete()
            Result.success()
        } catch (e: DriveApi.HttpError) {
            Log.w(TAG, "Upload failed for ${file.name}", e)
            if (e.code == 401 && token != null) GoogleAuth.invalidate(applicationContext, token)
            Result.retry()
        } catch (e: Exception) {
            Log.w(TAG, "Upload failed for ${file.name}", e)
            Result.retry()
        }
    }

    companion object {
        const val TAG = "drive_upload"
        private const val KEY_PATH = "path"
        private const val KEY_EMAIL = "email"
        private const val KEY_FOLDER = "folder"

        fun enqueue(ctx: Context, file: File, email: String, folderId: String?, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setInputData(workDataOf(KEY_PATH to file.absolutePath, KEY_EMAIL to email, KEY_FOLDER to folderId))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(TAG)
                .build()
            WorkManager.getInstance(ctx).enqueue(request)
        }
    }
}
