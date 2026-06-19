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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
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
 * Foreground Service für intervallbasierte Frontkamera-Aufnahmen.
 * Läuft unabhängig vom Activity-Lifecycle weiter (auch bei Bildschirmsperre).
 */
class PhotoMacroService : LifecycleService() {

    inner class MacroBinder : Binder() {
        fun getService() = this@PhotoMacroService
    }

    private val binder = MacroBinder()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var cameraPrefs: CameraPreferences
    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var intervalMs = 10_000L
    private var maxPhotos = 0
    private var photoCount = 0

    /** Aufgerufen nach jeder gespeicherten Aufnahme (Main-Thread). */
    var onPhotoTaken: ((count: Int) -> Unit)? = null
    /** Aufgerufen wenn das Makro beendet ist (Main-Thread). */
    var onMacroFinished: ((totalCount: Int) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        cameraPrefs = CameraPreferences(this)
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    fun start(intervalSeconds: Int, maxPhotos: Int) {
        this.intervalMs = intervalSeconds * 1000L
        this.maxPhotos = maxPhotos
        this.photoCount = 0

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
                // Kamera ~1,5 s aufwärmen lassen, dann erste Aufnahme
                handler.postDelayed(shootRunnable, 1500)
            }, ContextCompat.getMainExecutor(this))
        }

        showOrUpdateNotification(0)
    }

    fun stop() {
        handler.removeCallbacks(shootRunnable)
        finish()
    }

    private val shootRunnable = Runnable { takePhoto() }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault()).format(Date())
        val tmp = File(cacheDir, "macro_$ts.jpg")

        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(tmp).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                    val rotation = cameraPrefs.frontCameraRotation
                    if (rotation != 0) applyRotation(tmp, rotation)
                    if (cameraPrefs.stripExif) ImageProcessing.stripExif(tmp)
                    saveToFinalStorage(tmp, ts)
                    tmp.delete()

                    photoCount++
                    showOrUpdateNotification(photoCount)
                    onPhotoTaken?.invoke(photoCount)

                    if (maxPhotos == 0 || photoCount < maxPhotos) {
                        handler.postDelayed(shootRunnable, intervalMs)
                    } else {
                        finish()
                    }
                }

                override fun onError(e: ImageCaptureException) {
                    handler.postDelayed(shootRunnable, intervalMs)
                }
            }
        )
    }

    private fun finish() {
        cameraProvider?.unbindAll()
        onMacroFinished?.invoke(photoCount)
        stopSelf()
    }

    private fun saveToFinalStorage(file: File, ts: String) {
        try {
            val storageUri = cameraPrefs.storageUri
            if (storageUri.isEmpty()) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "IMG_$ts.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_PICTURES + "/KameraGedreht")
                }
                val uri = contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: return
                contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
            } else {
                val docDir = DocumentFile.fromTreeUri(this, Uri.parse(storageUri)) ?: return
                val docFile = docDir.createFile("image/jpeg", "IMG_$ts.jpg") ?: return
                contentResolver.openOutputStream(docFile.uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
            }
        } catch (_: Exception) {}
    }

    private fun applyRotation(file: File, additionalDegrees: Int) {
        try {
            val exif = ExifInterface(file.absolutePath)
            val exifDeg = when (exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90  -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
            val total = (exifDeg + additionalDegrees) % 360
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
        val channelId = "macro"
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Foto-Makro", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopPi = PendingIntent.getService(
            this, 0,
            Intent(this, PhotoMacroService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )
        val body = if (maxPhotos == 0) "Makro läuft… $count Fotos aufgenommen"
                   else "Makro läuft… $count / $maxPhotos Fotos"
        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(body)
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
        handler.removeCallbacks(shootRunnable)
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 1002
        const val ACTION_STOP = "stop_macro"
    }
}
