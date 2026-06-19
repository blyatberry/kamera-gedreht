package com.example.kameragedreht

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.LifecycleService
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Erkennt Volume-Down-Drücke auf zwei Wegen:
 *  - Entsperrter Bildschirm: VolumeKeyAccessibilityService konsumiert das Event direkt
 *  - Gesperrter Bildschirm: stiller AudioTrack hält den Musik-Stream aktiv,
 *    ContentObserver auf "volume_music" erkennt Änderungen.
 */
class TriggerService : LifecycleService() {

    inner class TriggerBinder : Binder() {
        fun getService() = this@TriggerService
    }

    private val binder = TriggerBinder()
    private lateinit var cameraPrefs: CameraPreferences
    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var requiredPresses = 2
    private var pressCount = 0
    private var lastPressTime = 0L
    private val pressWindowMs = 1500L

    private var photoCount = 0
    private var wakeLock: PowerManager.WakeLock? = null

    private lateinit var audioManager: AudioManager
    private var originalMusicVolume = -1
    private val workingVolume = 5
    private var lastKnownMusicVol = -1

    private var silentTrack: AudioTrack? = null
    @Volatile private var silentRunning = false
    private var silentThread: Thread? = null

    private var volumeObserver: ContentObserver? = null
    private var observerRegistered = false

    var onPhotoTaken: ((count: Int) -> Unit)? = null
    var onStopped: ((totalCount: Int) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        cameraPrefs = CameraPreferences(this)
        Log.d(TAG, "onCreate")
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    fun start(pressCount: Int) {
        requiredPresses = pressCount
        photoCount = 0
        this.pressCount = 0
        lastPressTime = 0L
        Log.d(TAG, "start: requiredPresses=$requiredPresses")

        // Musik-Volume auf Arbeitspegel setzen
        audioManager = getSystemService(AudioManager::class.java)
        originalMusicVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, workingVolume, 0)
        lastKnownMusicVol = workingVolume
        Log.d(TAG, "Volume set to $workingVolume (was $originalMusicVolume)")

        // Stille Audio-Wiedergabe → Volume-Tasten routen auf STREAM_MUSIC, auch bei Sperre
        startSilentAudio()

        // ContentObserver auf Musik-Volume
        volumeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val newVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                Log.d(TAG, "ContentObserver onChange: $lastKnownMusicVol → $newVol")
                if (lastKnownMusicVol >= 0 && newVol < lastKnownMusicVol) {
                    handleVolumeDownPress()
                    // Volume sofort zurücksetzen, sonst geht es runter bis 0
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, workingVolume, 0)
                    lastKnownMusicVol = workingVolume
                } else {
                    lastKnownMusicVol = newVol
                }
            }
        }
        contentResolver.registerContentObserver(
            Settings.System.getUriFor("volume_music"), false, volumeObserver!!
        )
        observerRegistered = true
        Log.d(TAG, "ContentObserver registered")

        // Kamera binden
        imageCapture = ImageCapture.Builder()
            .setTargetRotation(Surface.ROTATION_0)
            .build()

        ProcessCameraProvider.getInstance(this).also { future ->
            future.addListener({
                cameraProvider = future.get()
                cameraProvider?.unbindAll()
                cameraProvider?.bindToLifecycle(
                    this, CameraSelector.DEFAULT_FRONT_CAMERA, imageCapture!!
                )
                Log.d(TAG, "Camera bound")
            }, ContextCompat.getMainExecutor(this))
        }

        // AccessibilityService-Callback (greift, wenn entsperrt)
        VolumeKeyAccessibilityService.volumeDownCallback = { handleVolumeDownPress() }
        Log.d(TAG, "A11y callback registered")

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KameraGedreht:TriggerWake")
        wakeLock?.acquire(4 * 60 * 60 * 1000L)

        showOrUpdateNotification(0)
    }

    fun stop() {
        finish()
    }

    private fun startSilentAudio() {
        val sampleRate = 22050
        val bufSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        silentTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val silence = ShortArray(bufSize / 2)  // alle Werte 0 = absolute Stille
        silentTrack?.play()
        silentRunning = true
        silentThread = Thread {
            while (silentRunning) {
                try {
                    silentTrack?.write(silence, 0, silence.size)
                } catch (_: Exception) { break }
            }
        }.also { it.isDaemon = true; it.start() }
        Log.d(TAG, "Silent AudioTrack playing")
    }

    private fun stopSilentAudio() {
        silentRunning = false
        try { silentTrack?.stop() } catch (_: Exception) {}
        try { silentTrack?.release() } catch (_: Exception) {}
        silentTrack = null
        silentThread = null
    }

    private fun handleVolumeDownPress() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPressTime > pressWindowMs) {
            pressCount = 1
        } else {
            pressCount++
        }
        lastPressTime = now
        Log.d(TAG, "Down-press #$pressCount / $requiredPresses")

        if (pressCount >= requiredPresses) {
            pressCount = 0
            Log.d(TAG, "Trigger reached → starting burst")
            startBurst()
        }
    }

    private fun startBurst() {
        val count = cameraPrefs.burstCount
        val delay = cameraPrefs.burstDelayMs
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        for (i in 0 until count) {
            handler.postDelayed({ takeSinglePhoto() }, i * delay)
        }
    }

    private fun takeSinglePhoto() {
        val ic = imageCapture ?: run { Log.w(TAG, "imageCapture null"); return }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault()).format(Date())
        val tmp = File(cacheDir, "trigger_$ts.jpg")

        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(tmp).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                    Log.d(TAG, "Photo saved: ${photoCount + 1}")
                    val rotation = cameraPrefs.frontCameraRotation
                    if (rotation != 0) applyRotation(tmp, rotation)
                    if (cameraPrefs.stripExif) ImageProcessing.stripExif(tmp)
                    saveToFinalStorage(tmp, ts)
                    tmp.delete()
                    photoCount++
                    showOrUpdateNotification(photoCount)
                    onPhotoTaken?.invoke(photoCount)
                }
                override fun onError(e: ImageCaptureException) {
                    Log.e(TAG, "Photo error: ${e.message}", e)
                }
            }
        )
    }

    private fun finish() {
        Log.d(TAG, "finish: totalPhotos=$photoCount")
        VolumeKeyAccessibilityService.volumeDownCallback = null
        if (observerRegistered) {
            try { contentResolver.unregisterContentObserver(volumeObserver!!) } catch (_: Exception) {}
            observerRegistered = false
        }
        stopSilentAudio()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        if (originalMusicVolume >= 0) {
            try { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, originalMusicVolume, 0) } catch (_: Exception) {}
        }
        cameraProvider?.unbindAll()
        onStopped?.invoke(photoCount)
        stopSelf()
    }

    private fun saveToFinalStorage(file: File, ts: String) {
        try {
            val uri = cameraPrefs.storageUri
            if (uri.isEmpty()) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "IMG_$ts.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_PICTURES + "/KameraGedreht")
                }
                val dest = contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: return
                contentResolver.openOutputStream(dest)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
            } else {
                val docDir = DocumentFile.fromTreeUri(this, Uri.parse(uri)) ?: return
                val docFile = docDir.createFile("image/jpeg", "IMG_$ts.jpg") ?: return
                contentResolver.openOutputStream(docFile.uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun applyRotation(file: File, degrees: Int) {
        try {
            val exif = ExifInterface(file.absolutePath)
            val exifDeg = when (exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90  -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
            val total = (exifDeg + degrees) % 360
            if (total == 0) return
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            val m = Matrix().apply { postRotate(total.toFloat(), bmp.width / 2f, bmp.height / 2f) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            FileOutputStream(file).use { rotated.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bmp.recycle(); rotated.recycle()
            val exifOut = ExifInterface(file.absolutePath)
            exifOut.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exifOut.saveAttributes()
        } catch (_: Exception) {}
    }

    private fun showOrUpdateNotification(count: Int) {
        val channelId = "trigger"
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Foto-Auslöser", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopPi = PendingIntent.getService(
            this, 0,
            Intent(this, TriggerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        val label = CameraPreferences.TRIGGER_PRESS_LABELS[
            cameraPrefs.triggerPressIndex.coerceIn(0, CameraPreferences.TRIGGER_PRESS_LABELS.lastIndex)
        ]
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Auslöser aktiv ($label) — $count Fotos")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .addAction(android.R.drawable.ic_media_pause, "Stoppen", stopPi)
            .setOngoing(true)
            .build()

        if (count == 0) startForeground(NOTIFICATION_ID, notif)
        else nm.notify(NOTIFICATION_ID, notif)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) stop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        VolumeKeyAccessibilityService.volumeDownCallback = null
        if (observerRegistered) {
            try { contentResolver.unregisterContentObserver(volumeObserver!!) } catch (_: Exception) {}
        }
        stopSilentAudio()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TriggerService"
        private const val NOTIFICATION_ID = 1003
        const val ACTION_STOP = "stop_trigger"
    }
}
