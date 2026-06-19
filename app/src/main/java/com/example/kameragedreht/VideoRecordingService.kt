package com.example.kameragedreht

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.provider.MediaStore
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground Service, der die CameraX-Bindung besitzt und dadurch die
 * Videoaufnahme fortsetzt, wenn die Activity pausiert (Bildschirmsperre).
 */
class VideoRecordingService : LifecycleService() {

    inner class RecordingBinder : Binder() {
        fun getService() = this@VideoRecordingService
    }

    private val binder = RecordingBinder()

    private var preview: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var currentRecording: Recording? = null

    var camera: Camera? = null
        private set

    /** Wird auf dem Main-Thread aufgerufen, wenn die Aufnahme gestartet ist. */
    var onRecordingStarted: (() -> Unit)? = null

    /**
     * Wird auf dem Main-Thread aufgerufen, wenn die Aufnahme beendet ist.
     * Wert: -1 = kein Fehler, sonst VideoRecordEvent-Fehlercode.
     */
    var onRecordingFinalized: ((errorCode: Int) -> Unit)? = null

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    /**
     * Bindet die Kamera an den Service-Lifecycle und startet sofort die Aufnahme.
     * Muss nach onServiceConnected aufgerufen werden.
     */
    fun startCameraAndRecord(
        surfaceProvider: Preview.SurfaceProvider,
        useFrontCamera: Boolean,
        withAudio: Boolean
    ) {
        val cameraSelector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
                              else CameraSelector.DEFAULT_BACK_CAMERA

        preview = Preview.Builder().build().also { it.setSurfaceProvider(surfaceProvider) }

        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
            .build()
        videoCapture = VideoCapture.withOutput(recorder)

        ProcessCameraProvider.getInstance(this).also { future ->
            future.addListener({
                future.get().also { provider ->
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(
                        this, cameraSelector, preview!!, videoCapture!!
                    )
                }
                doStartRecording(withAudio)
            }, ContextCompat.getMainExecutor(this))
        }
    }

    /**
     * Setzt einen neuen SurfaceProvider (z. B. nach Bildschirm-Entsperrung).
     * Die Kamera-Bindung läuft im Service weiter — der Preview-View wird nur neu angehängt.
     */
    fun attachSurfaceProvider(surfaceProvider: Preview.SurfaceProvider) {
        preview?.setSurfaceProvider(surfaceProvider)
    }

    fun stopRecording() {
        currentRecording?.stop()
    }

    @SuppressLint("MissingPermission")
    private fun doStartRecording(withAudio: Boolean) {
        val vc = videoCapture ?: return
        val fileName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())

        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_$fileName.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH,
                android.os.Environment.DIRECTORY_MOVIES + "/KameraGedreht")
        }
        val outputOptions = MediaStoreOutputOptions.Builder(
            contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        val builder = vc.output.prepareRecording(this, outputOptions)
        if (withAudio) builder.withAudioEnabled()

        currentRecording = builder.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> onRecordingStarted?.invoke()
                is VideoRecordEvent.Finalize -> {
                    onRecordingFinalized?.invoke(if (event.hasError()) event.error else -1)
                    currentRecording = null
                    stopSelf()
                }
                else -> {}
            }
        }

        showForegroundNotification()
    }

    private fun showForegroundNotification() {
        val channelId = "recording"
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Videoaufnahme", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, VideoRecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        startForeground(
            NOTIFICATION_ID,
            NotificationCompat.Builder(this, channelId)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Videoaufnahme läuft…")
                .setSmallIcon(R.drawable.ic_video_record)
                .addAction(android.R.drawable.ic_media_pause, "Stoppen", stopIntent)
                .setOngoing(true)
                .build()
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) stopRecording()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        currentRecording?.stop()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "stop_recording"
    }
}
