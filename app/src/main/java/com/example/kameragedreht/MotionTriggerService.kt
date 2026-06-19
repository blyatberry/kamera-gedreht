package com.example.kameragedreht

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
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
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Analysiert kontinuierlich den Frontkamera-Feed und nimmt ein Foto auf,
 * sobald sich der Bildinhalt stark genug verändert (Bewegung).
 */
class MotionTriggerService : LifecycleService() {

    inner class MotionBinder : Binder() {
        fun getService() = this@MotionTriggerService
    }

    private val binder = MotionBinder()
    private lateinit var cameraPrefs: CameraPreferences
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val analyzerExecutor = Executors.newSingleThreadExecutor()

    private var threshold = 18
    private var prevSamples: IntArray? = null
    private var lastTriggerTime = 0L
    private val cooldownMs = 2000L
    @Volatile private var captureBusy = false

    private var photoCount = 0
    private var wakeLock: PowerManager.WakeLock? = null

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

    fun start(sensitivityThreshold: Int) {
        threshold = sensitivityThreshold
        photoCount = 0
        prevSamples = null
        lastTriggerTime = 0L
        captureBusy = false
        Log.d(TAG, "start: threshold=$threshold")

        imageCapture = ImageCapture.Builder()
            .setTargetRotation(Surface.ROTATION_0)
            .build()

        imageAnalysis = ImageAnalysis.Builder()
            .setTargetResolution(Size(320, 240))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(analyzerExecutor, ::analyzeFrame) }

        ProcessCameraProvider.getInstance(this).also { future ->
            future.addListener({
                cameraProvider = future.get()
                cameraProvider?.unbindAll()
                cameraProvider?.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    imageCapture!!,
                    imageAnalysis!!
                )
                Log.d(TAG, "Camera + analyzer bound")
            }, ContextCompat.getMainExecutor(this))
        }

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KameraGedreht:MotionWake")
        wakeLock?.acquire(4 * 60 * 60 * 1000L)

        showOrUpdateNotification(0)
    }

    fun stop() {
        finish()
    }

    /**
     * Sampelt ein 24×24-Raster aus der Y-Ebene (Helligkeit) und zählt
     * die Punkte, deren Helligkeit sich um > PIXEL_DIFF_NOISE geändert hat.
     * Übersteigt die Anzahl den Schwellenwert (= Sensitivität), wird
     * Bewegung erkannt und ein Foto ausgelöst.
     */
    private fun analyzeFrame(image: ImageProxy) {
        try {
            val yPlane = image.planes[0]
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val w = image.width
            val h = image.height

            val gridX = 24
            val gridY = 24
            val samples = IntArray(gridX * gridY)
            val xStep = w / gridX
            val yStep = h / gridY
            for (y in 0 until gridY) {
                val py = y * yStep
                for (x in 0 until gridX) {
                    val idx = py * rowStride + x * xStep
                    samples[y * gridX + x] = buffer.get(idx).toInt() and 0xFF
                }
            }

            val prev = prevSamples
            if (prev != null && prev.size == samples.size) {
                var changedPoints = 0
                var maxDiff = 0
                for (i in samples.indices) {
                    val d = abs(samples[i] - prev[i])
                    if (d > PIXEL_DIFF_NOISE) changedPoints++
                    if (d > maxDiff) maxDiff = d
                }
                if (changedPoints >= threshold) {
                    val now = SystemClock.elapsedRealtime()
                    if (!captureBusy && now - lastTriggerTime > cooldownMs) {
                        lastTriggerTime = now
                        captureBusy = true
                        Log.d(TAG, "Motion: changed=$changedPoints maxDiff=$maxDiff (threshold=$threshold)")
                        ContextCompat.getMainExecutor(this).execute { startBurst() }
                    }
                }
            }
            prevSamples = samples
        } catch (e: Exception) {
            Log.e(TAG, "analyzeFrame error: ${e.message}", e)
        } finally {
            image.close()
        }
    }

    private fun startBurst() {
        val count = cameraPrefs.burstCount
        val delay = cameraPrefs.burstDelayMs
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        for (i in 0 until count) {
            handler.postDelayed({ takeSinglePhoto(isLast = i == count - 1) }, i * delay)
        }
    }

    private fun takeSinglePhoto(isLast: Boolean = true) {
        val ic = imageCapture ?: run { captureBusy = false; return }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault()).format(Date())
        val tmp = File(cacheDir, "motion_$ts.jpg")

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
                    if (isLast) captureBusy = false
                }
                override fun onError(e: ImageCaptureException) {
                    Log.e(TAG, "Photo error: ${e.message}", e)
                    if (isLast) captureBusy = false
                }
            }
        )
    }

    private fun finish() {
        Log.d(TAG, "finish: totalPhotos=$photoCount")
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        cameraProvider?.unbindAll()
        analyzerExecutor.shutdown()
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
        val channelId = "motion"
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Bewegungs-Auslöser", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopPi = PendingIntent.getService(
            this, 0,
            Intent(this, MotionTriggerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        val label = CameraPreferences.MOTION_SENSITIVITY_LABELS[
            cameraPrefs.motionSensitivityIndex.coerceIn(0, CameraPreferences.MOTION_SENSITIVITY_LABELS.lastIndex)
        ]
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Bewegungs-Auslöser ($label) — $count Fotos")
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
        if (!analyzerExecutor.isShutdown) analyzerExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MotionTriggerService"
        private const val NOTIFICATION_ID = 1004
        const val ACTION_STOP = "stop_motion"

        // Helligkeitsdifferenz pro Pixel (0–255), oberhalb derer ein Sample als "verändert" zählt.
        // Wert deckt Sensor-Rauschen ab und reagiert dennoch auf echte Helligkeitsänderungen.
        private const val PIXEL_DIFF_NOISE = 12
    }
}
