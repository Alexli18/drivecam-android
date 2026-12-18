package com.rut.drivecam

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "DriveCam"
        private const val SEGMENT_SEC = 30                     // clip length: short, so little is lost if the phone is taken
        private const val SEGMENT_MS = SEGMENT_SEC * 1000L
        private const val BITRATE_1080 = 5_000_000             // ~2.3 GB per hour
        private const val BITRATE_720 = 3_000_000              // ~1.4 GB per hour
    }

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var accountText: TextView
    private lateinit var loginButton: TextView
    private lateinit var langButton: TextView
    private lateinit var helpButton: TextView
    private lateinit var qualityChip: TextView
    private lateinit var wifiChip: TextView
    private lateinit var folderChip: TextView
    private lateinit var recordButton: View
    private lateinit var recInner: View
    private lateinit var recPill: LinearLayout
    private lateinit var recDot: View
    private lateinit var recText: TextView
    private lateinit var switchCamera: ImageButton

    private var cameraProvider: ProcessCameraProvider? = null
    private var useFrontCamera = false
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var currentFile: File? = null
    private var sessionActive = false
    private var startAfterFinalize = false
    private var segmentStartedAt = 0L
    private var segmentsDone = 0
    private var queueInfo = ""
    private var blink: ObjectAnimator? = null

    private val handler = Handler(Looper.getMainLooper())
    private val rotateRunnable = Runnable { rotateSegment() }
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 1000)
        }
    }

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val is720 get() = prefs.getBoolean("hd720", false)
    private val wifiOnly get() = prefs.getBoolean("wifiOnly", false)

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res[Manifest.permission.CAMERA] == true) startCamera()
            else statusText.text = getString(R.string.need_camera)
        }

    @Suppress("DEPRECATION")
    private val signInLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            try {
                GoogleSignIn.getSignedInAccountFromIntent(res.data).getResult(ApiException::class.java)
                updateAccount()
            } catch (e: ApiException) {
                val msg = when (e.statusCode) {
                    12501 -> getString(R.string.sign_in_cancelled)
                    10 -> getString(R.string.sign_in_dev_error)
                    7 -> getString(R.string.no_internet)
                    else -> getString(R.string.sign_in_failed, e.statusCode)
                }
                if (e.statusCode == 12501) {
                    AppLog.i(this, "Sign-in cancelled by user")
                    toast(msg)
                } else {
                    AppLog.e(this, "Sign-in failed, status ${e.statusCode}", e)
                    offerReport(msg, "sign-in failed (code ${e.statusCode})")
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = findViewById(R.id.preview)
        statusText = findViewById(R.id.statusText)
        accountText = findViewById(R.id.accountText)
        loginButton = findViewById(R.id.loginButton)
        langButton = findViewById(R.id.langButton)
        helpButton = findViewById(R.id.helpButton)
        helpButton.setOnClickListener { showHelp() }
        qualityChip = findViewById(R.id.qualityChip)
        wifiChip = findViewById(R.id.wifiChip)
        folderChip = findViewById(R.id.folderChip)
        folderChip.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_folder, 0, 0, 0)
        folderChip.setOnClickListener { onFolderClick() }
        recordButton = findViewById(R.id.recordButton)
        recInner = findViewById(R.id.recInner)
        recPill = findViewById(R.id.recPill)
        recDot = findViewById(R.id.recDot)
        recText = findViewById(R.id.recText)
        switchCamera = findViewById(R.id.switchCamera)

        useFrontCamera = prefs.getBoolean("front", false)

        qualityChip.setOnClickListener {
            if (sessionActive) return@setOnClickListener
            prefs.edit().putBoolean("hd720", !is720).apply()
            updateChips()
            if (hasCamera()) startCamera()
        }
        wifiChip.setOnClickListener {
            prefs.edit().putBoolean("wifiOnly", !wifiOnly).apply()
            updateChips()
        }
        switchCamera.setOnClickListener {
            if (sessionActive) return@setOnClickListener
            useFrontCamera = !useFrontCamera
            prefs.edit().putBoolean("front", useFrontCamera).apply()
            if (hasCamera()) startCamera()
        }
        langButton.setOnClickListener { toggleLanguage() }
        loginButton.setOnClickListener { onLoginClick() }
        recordButton.setOnClickListener { if (sessionActive) stopSession() else startSession() }

        WorkManager.getInstance(this).getWorkInfosByTagLiveData(UploadWorker.TAG).observe(this) { infos ->
            val done = infos.count { it.state == WorkInfo.State.SUCCEEDED }
            val running = infos.count { it.state == WorkInfo.State.RUNNING }
            val waiting = infos.count { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            queueInfo = if (infos.isEmpty()) "" else getString(R.string.queue_status, done, running, waiting)
            updateStatus()
        }

        updateAccount()
        updateChips()
        updateRecordUi()

        Thread {
            AppLog.i(applicationContext, "App opened: " + BugReport.deviceInfo(applicationContext, "start").lines().drop(1).joinToString(" | "))
        }.start()
        val diag = getSharedPreferences("diag", MODE_PRIVATE)
        if (savedInstanceState == null && diag.getBoolean("crashed", false)) {
            diag.edit().putBoolean("crashed", false).apply()
            offerReport(getString(R.string.crash_title), "crash on previous run")
        }

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { granted(it) }) startCamera() else permLauncher.launch(needed)
    }

    override fun onStart() {
        super.onStart()
        handler.post(tickRunnable)
    }

    override fun onStop() {
        // The camera is released when the app goes to background, so end the session cleanly;
        // the last clip is still saved and uploaded.
        if (sessionActive) {
            AppLog.w(this, "App went to background during recording")
            stopSession()
            toast(getString(R.string.stopped_background))
        }
        handler.removeCallbacks(tickRunnable)
        super.onStop()
    }

    // ---------- Help / problem reports ----------

    private fun showHelp() {
        val items = arrayOf(
            getString(R.string.report_problem),
            getString(R.string.install_guide),
            getString(R.string.privacy_policy)
        )
        val lang = if (isHebrew()) "he" else "en"
        AlertDialog.Builder(this)
            .setTitle(R.string.help_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showReportDialog(null)
                    1 -> openUrl("https://alexli18.github.io/drivecam-android/install.html#$lang")
                    2 -> openUrl("https://alexli18.github.io/drivecam-android/privacy.html" + if (lang == "he") "#he" else "")
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun offerReport(title: String, reason: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(R.string.send_report_question)
            .setPositiveButton(R.string.send_report) { _, _ -> showReportDialog(reason) }
            .setNegativeButton(R.string.not_now, null)
            .show()
    }

    private fun showReportDialog(reason: String?) {
        if (isFinishing) return
        val input = EditText(this).apply {
            hint = getString(R.string.report_hint)
            minLines = 3
            maxLines = 8
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.report_problem)
            .setMessage(R.string.report_public_note)
            .setView(box)
            .setPositiveButton(R.string.send) { _, _ ->
                val description = input.text.toString().trim()
                Toast.makeText(this, R.string.report_sending, Toast.LENGTH_SHORT).show()
                Thread {
                    try {
                        val number = BugReport.post(applicationContext, reason, description)
                        AppLog.i(applicationContext, "Problem report sent as issue #$number")
                        runOnUiThread { toast(getString(R.string.report_sent, number)) }
                    } catch (e: Exception) {
                        AppLog.w(applicationContext, "Problem report failed", e)
                        runOnUiThread { toast(getString(R.string.report_failed)) }
                    }
                }.start()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { }
    }

    // ---------- Language ----------

    private fun isHebrew(): Boolean {
        val app = AppCompatDelegate.getApplicationLocales()
        val lang = if (!app.isEmpty) app[0]?.language else Locale.getDefault().language
        return lang == "iw" || lang == "he"
    }

    private fun toggleLanguage() {
        if (sessionActive) { toast(getString(R.string.stop_first)); return }
        val next = if (isHebrew()) "en" else "he"
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(next))
    }

    // ---------- Login ----------

    private fun onLoginClick() {
        if (sessionActive) { toast(getString(R.string.stop_first)); return }
        if (GoogleAuth.account(this) != null) {
            GoogleAuth.client(this).signOut().addOnCompleteListener { updateAccount() }
        } else {
            signInLauncher.launch(GoogleAuth.client(this).signInIntent)
        }
    }

    private fun updateAccount() {
        val acc = GoogleAuth.account(this)
        accountText.text = acc?.email?.let { getString(R.string.account_connected, it) }
            ?: getString(R.string.account_none)
        loginButton.text = getString(if (acc != null) R.string.sign_out else R.string.sign_in)
        loginButton.isSelected = acc == null
        updateFolderChip()
    }

    // ---------- Drive folder ----------

    private fun updateFolderChip() {
        val email = GoogleAuth.account(this)?.email
        folderChip.visibility = if (email != null) View.VISIBLE else View.GONE
        if (email != null) folderChip.text = getString(R.string.folder_label, DriveApi.selectedFolderName(this, email))
    }

    /** Runs Drive calls off the main thread and reports back on it. */
    private fun driveTask(email: String, work: (String) -> Unit) {
        Thread {
            try {
                work(GoogleAuth.token(applicationContext, email))
            } catch (e: UserRecoverableAuthException) {
                AppLog.w(applicationContext, "Drive needs user consent again", e)
                runOnUiThread { e.intent?.let { startActivity(it) } }
            } catch (e: Exception) {
                AppLog.e(applicationContext, "Drive folder request failed", e)
                runOnUiThread { toast(getString(R.string.folders_error, e.message ?: "")) }
            }
        }.start()
    }

    private fun onFolderClick() {
        if (sessionActive) { toast(getString(R.string.stop_first)); return }
        val email = GoogleAuth.account(this)?.email ?: run { toast(getString(R.string.sign_in_first)); return }
        Toast.makeText(this, R.string.loading_folders, Toast.LENGTH_SHORT).show()
        driveTask(email) { token ->
            DriveApi.ensureFolder(applicationContext, email, token)
            val folders = DriveApi.listFolders(token)
            runOnUiThread { if (!isFinishing) showFolderDialog(email, folders) }
        }
    }

    private fun showFolderDialog(email: String, folders: List<Pair<String, String>>) {
        val current = DriveApi.selectedFolderId(this, email) ?: DriveApi.defaultFolderId(this, email)
        val items = folders.map { (id, name) -> if (id == current) "✓  $name" else "     $name" } +
            getString(R.string.new_folder)
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_folder)
            .setItems(items.toTypedArray()) { _, which ->
                if (which == folders.size) {
                    askNewFolder(email)
                } else {
                    val (id, name) = folders[which]
                    DriveApi.selectFolder(this, email, id, name)
                    updateFolderChip()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askNewFolder(email: String) {
        val input = EditText(this).apply {
            hint = getString(R.string.folder_name_hint)
            setSingleLine()
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.new_folder)
            .setView(box)
            .setPositiveButton(R.string.create) { _, _ ->
                val name = input.text.toString().trim().replace("'", "")
                if (name.isEmpty()) return@setPositiveButton
                driveTask(email) { token ->
                    val id = DriveApi.createFolder(token, name)
                    runOnUiThread {
                        DriveApi.selectFolder(this, email, id, name)
                        updateFolderChip()
                        toast(getString(R.string.folder_created, name))
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------- Camera ----------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.from(
                        if (is720) Quality.HD else Quality.FHD,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                    )
                )
                .setTargetVideoEncodingBitRate(if (is720) BITRATE_720 else BITRATE_1080)
                .build()
            val vc = VideoCapture.withOutput(recorder)

            var selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            if (!provider.hasCamera(selector)) {
                useFrontCamera = !useFrontCamera
                selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            }
            val bothCameras = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) &&
                provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
            switchCamera.visibility = if (bothCameras) View.VISIBLE else View.GONE

            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, vc)
                videoCapture = vc
                AppLog.i(this, "Camera ready: front=$useFrontCamera, quality=${if (is720) "720p" else "1080p"}")
            } catch (e: Exception) {
                AppLog.e(this, "Camera bind failed (front=$useFrontCamera, 720=$is720)", e)
                videoCapture = null
                statusText.text = getString(R.string.camera_failed, e.message ?: "")
            }
            updateRecordUi()
            updateStatus()
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- Recording ----------

    private fun startSession() {
        if (GoogleAuth.account(this) == null) { toast(getString(R.string.sign_in_first)); return }
        if (videoCapture == null) { toast(getString(R.string.camera_not_ready)); return }
        AppLog.i(this, "Recording started")
        sessionActive = true
        segmentsDone = 0
        startSegment()
        updateRecordUi()
    }

    private fun stopSession() {
        if (sessionActive) AppLog.i(this, "Recording stopped after $segmentsDone clip(s)")
        sessionActive = false
        startAfterFinalize = false
        handler.removeCallbacks(rotateRunnable)
        currentFile = null
        recording?.stop()
        recording = null
        updateRecordUi()
        updateStatus()
    }

    /** Every SEGMENT_SEC seconds: close the current clip and immediately open the next one. */
    private fun rotateSegment() {
        if (!sessionActive) return
        val old = recording
        recording = null
        currentFile = null
        old?.stop()
        startSegment()
    }

    private fun startSegment() {
        val vc = videoCapture ?: return
        val email = GoogleAuth.account(this)?.email ?: run { stopSession(); return }

        @Suppress("DEPRECATION")
        vc.targetRotation = windowManager.defaultDisplay.rotation

        val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val file = File(dir, "DriveCam_$stamp.mp4")

        var pending = vc.output.prepareRecording(this, FileOutputOptions.Builder(file).build())
        if (granted(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()

        try {
            recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) onClipFinished(event, file, email)
            }
        } catch (e: IllegalStateException) {
            AppLog.w(this, "Next clip start deferred: ${e.message}")
            // Previous clip is still closing: start right after it finalizes
            startAfterFinalize = true
            return
        }
        currentFile = file
        segmentStartedAt = SystemClock.elapsedRealtime()
        handler.removeCallbacks(rotateRunnable)
        handler.postDelayed(rotateRunnable, SEGMENT_MS)
    }

    private fun onClipFinished(event: VideoRecordEvent.Finalize, file: File, email: String) {
        AppLog.i(this, "Clip ${file.name} finished: ${file.length() / 1024} KB, error=${event.error}")
        if (event.hasError()) AppLog.w(this, "Clip ${file.name} finalized with error ${event.error}", event.cause)

        if (file.exists() && file.length() > 0) {
            segmentsDone++
            UploadWorker.enqueue(this, file, email, DriveApi.selectedFolderId(this, email), wifiOnly)
        } else {
            file.delete()
        }

        if (sessionActive && startAfterFinalize) {
            startAfterFinalize = false
            startSegment()
        } else if (sessionActive && file == currentFile) {
            // The clip stopped by itself (camera error): keep going with a new one
            AppLog.w(this, "Clip stopped unexpectedly, restarting")
            recording = null
            currentFile = null
            handler.postDelayed({ if (sessionActive) startSegment() }, 500)
        }
        updateStatus()
    }

    // ---------- UI ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun updateChips() {
        qualityChip.text = getString(if (is720) R.string.quality_720 else R.string.quality_1080)
        wifiChip.isSelected = wifiOnly
    }

    private fun updateRecordUi() {
        val size = dp(if (sessionActive) 30 else 60)
        val lp = recInner.layoutParams
        lp.width = size
        lp.height = size
        recInner.layoutParams = lp
        recInner.setBackgroundResource(if (sessionActive) R.drawable.rec_inner_active else R.drawable.rec_inner_idle)
        recordButton.contentDescription = getString(if (sessionActive) R.string.stop_recording else R.string.start_recording)
        recordButton.alpha = if (videoCapture != null) 1f else 0.4f

        val idleControls = if (sessionActive) 0.35f else 1f
        qualityChip.alpha = idleControls
        folderChip.alpha = idleControls
        switchCamera.alpha = idleControls
        langButton.alpha = idleControls
        helpButton.alpha = idleControls
        loginButton.alpha = idleControls

        recPill.visibility = if (sessionActive) View.VISIBLE else View.GONE
        if (sessionActive) {
            if (blink == null) {
                blink = ObjectAnimator.ofFloat(recDot, View.ALPHA, 1f, 0.15f).apply {
                    duration = 600
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
        } else {
            blink?.cancel()
            blink = null
            recDot.alpha = 1f
        }
    }

    private fun updateStatus() {
        if (sessionActive) {
            val s = ((SystemClock.elapsedRealtime() - segmentStartedAt) / 1000).coerceIn(0, SEGMENT_SEC.toLong())
            recText.text = String.format(Locale.US, "REC  %d:%02d / %d:%02d  #%d", s / 60, s % 60, SEGMENT_SEC / 60, SEGMENT_SEC % 60, segmentsDone + 1)
        }
        val line1 = when {
            sessionActive -> null
            videoCapture == null -> getString(R.string.status_camera_starting)
            else -> getString(R.string.status_ready)
        }
        statusText.text = listOfNotNull(line1, queueInfo.ifEmpty { null }).joinToString("\n")
    }

    private fun hasCamera() = granted(Manifest.permission.CAMERA)
    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
