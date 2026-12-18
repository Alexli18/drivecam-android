package com.rut.drivecam

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "DriveCam"
        private const val SEGMENT_MS = 2 * 60 * 1000L          // 2 minutes per clip
        private const val BITRATE_1080 = 5_000_000             // ~75 MB per 2 min
        private const val BITRATE_720 = 3_000_000              // ~45 MB per 2 min
    }

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var accountText: TextView
    private lateinit var loginButton: Button
    private lateinit var recordButton: Button
    private lateinit var qualityGroup: RadioGroup
    private lateinit var wifiOnly: CheckBox

    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var currentFile: File? = null
    private var sessionActive = false
    private var startAfterFinalize = false
    private var segmentStartedAt = 0L
    private var segmentsDone = 0
    private var queueInfo = ""

    private val handler = Handler(Looper.getMainLooper())
    private val rotateRunnable = Runnable { rotateSegment() }
    private val tickRunnable = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 1000)
        }
    }

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res[Manifest.permission.CAMERA] == true) startCamera()
            else statusText.text = "Нужно разрешение на камеру (Настройки → Приложения → DriveCam)"
        }

    @Suppress("DEPRECATION")
    private val signInLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            try {
                GoogleSignIn.getSignedInAccountFromIntent(res.data).getResult(ApiException::class.java)
                updateAccount()
            } catch (e: ApiException) {
                val msg = when (e.statusCode) {
                    12501 -> "Вход отменён"
                    10 -> "Ошибка настройки Google Cloud (код 10): проверьте SHA-1 и имя пакета"
                    7 -> "Нет интернета"
                    else -> "Вход не удался (код ${e.statusCode})"
                }
                toast(msg)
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
        recordButton = findViewById(R.id.recordButton)
        qualityGroup = findViewById(R.id.qualityGroup)
        wifiOnly = findViewById(R.id.wifiOnly)

        qualityGroup.check(if (prefs.getBoolean("hd720", false)) R.id.q720 else R.id.q1080)
        wifiOnly.isChecked = prefs.getBoolean("wifiOnly", false)

        qualityGroup.setOnCheckedChangeListener { _, id ->
            prefs.edit().putBoolean("hd720", id == R.id.q720).apply()
            if (!sessionActive && hasCamera()) startCamera()
        }
        wifiOnly.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("wifiOnly", checked).apply()
        }
        loginButton.setOnClickListener { onLoginClick() }
        recordButton.setOnClickListener { if (sessionActive) stopSession() else startSession() }

        WorkManager.getInstance(this).getWorkInfosByTagLiveData(UploadWorker.TAG).observe(this) { infos ->
            val done = infos.count { it.state == WorkInfo.State.SUCCEEDED }
            val running = infos.count { it.state == WorkInfo.State.RUNNING }
            val waiting = infos.count { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            queueInfo = "На Диске: $done · Загружается: $running · Ждёт: $waiting"
            updateStatus()
        }

        updateAccount()
        updateButtons()

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { granted(it) }) startCamera() else permLauncher.launch(needed)
    }

    override fun onStart() {
        super.onStart()
        handler.post(tickRunnable)
    }

    override fun onStop() {
        // Camera is released when the app goes to background, so end the session cleanly;
        // the last clip is still saved and uploaded.
        if (sessionActive) {
            stopSession()
            toast("Запись остановлена: приложение свернули")
        }
        handler.removeCallbacks(tickRunnable)
        super.onStop()
    }

    // ---------- Login ----------

    private fun onLoginClick() {
        if (sessionActive) { toast("Сначала остановите запись"); return }
        if (GoogleAuth.account(this) != null) {
            GoogleAuth.client(this).signOut().addOnCompleteListener { updateAccount() }
        } else {
            signInLauncher.launch(GoogleAuth.client(this).signInIntent)
        }
    }

    private fun updateAccount() {
        val acc = GoogleAuth.account(this)
        accountText.text = acc?.email?.let { "Google Диск: $it" } ?: "Войдите, чтобы ролики сохранялись на ваш Google Диск"
        loginButton.text = if (acc != null) "Выйти" else "Войти через Google"
    }

    // ---------- Camera ----------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val is720 = qualityGroup.checkedRadioButtonId == R.id.q720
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
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, vc)
                videoCapture = vc
            } catch (e: Exception) {
                Log.e(TAG, "bind failed", e)
                statusText.text = "Камера не запустилась: ${e.message}"
            }
            updateButtons()
            updateStatus()
        }, ContextCompat.getMainExecutor(this))
    }

    // ---------- Recording ----------

    private fun startSession() {
        if (GoogleAuth.account(this) == null) { toast("Сначала войдите через Google"); return }
        if (videoCapture == null) { toast("Камера ещё не готова"); return }
        sessionActive = true
        segmentsDone = 0
        startSegment()
        updateButtons()
    }

    private fun stopSession() {
        sessionActive = false
        startAfterFinalize = false
        handler.removeCallbacks(rotateRunnable)
        currentFile = null
        recording?.stop()
        recording = null
        updateButtons()
        updateStatus()
    }

    /** Every 2 minutes: close the current clip and immediately open the next one. */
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
        if (event.hasError()) Log.w(TAG, "Clip ${file.name} finalized with error ${event.error}", event.cause)

        if (file.exists() && file.length() > 0) {
            segmentsDone++
            UploadWorker.enqueue(this, file, email, wifiOnly.isChecked)
        } else {
            file.delete()
        }

        if (sessionActive && startAfterFinalize) {
            startAfterFinalize = false
            startSegment()
        } else if (sessionActive && file == currentFile) {
            // The clip stopped by itself (camera error): keep going with a new one
            recording = null
            currentFile = null
            handler.postDelayed({ if (sessionActive) startSegment() }, 500)
        }
        updateStatus()
    }

    // ---------- UI ----------

    private fun updateButtons() {
        recordButton.text = if (sessionActive) "■  Остановить запись" else "●  Начать запись"
        recordButton.isEnabled = videoCapture != null
        for (i in 0 until qualityGroup.childCount) qualityGroup.getChildAt(i).isEnabled = !sessionActive
    }

    private fun updateStatus() {
        val line1 = when {
            sessionActive -> {
                val s = ((SystemClock.elapsedRealtime() - segmentStartedAt) / 1000).coerceAtLeast(0)
                "● Запись · ролик ${segmentsDone + 1} · %d:%02d / 2:00".format(s / 60, s % 60)
            }
            videoCapture == null -> "Камера запускается…"
            else -> "Готово к записи"
        }
        statusText.text = if (queueInfo.isEmpty()) line1 else "$line1\n$queueInfo"
    }

    private fun hasCamera() = granted(Manifest.permission.CAMERA)
    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
