package com.example.kameragedreht

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Observer
import com.example.kameragedreht.databinding.ActivityMainBinding
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraPrefs: CameraPreferences
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private lateinit var gestureDetector: GestureDetector

    private var imageCapture: ImageCapture? = null
    private var cameraProvider: ProcessCameraProvider? = null

    // Aktive Kamera-Instanz (Activity-owned, null während Service die Kamera hält)
    private var camera: Camera? = null

    private var isUsingFrontCamera = false
    private var isVideoMode = false
    private var currentRotation = 0
    private var currentFlashMode = ImageCapture.FLASH_MODE_OFF
    private var recordingSeconds = 0

    // ── Foreground Service für Aufnahme bei Bildschirmsperre ──────────────────

    private var recordingService: VideoRecordingService? = null
    private var isServiceBound = false

    // ── Foreground Services für Foto-Makro / Auslöser ────────────────────────

    private var macroService: PhotoMacroService? = null
    private var isMacroBound = false

    private var triggerService: TriggerService? = null
    private var isTriggerBound = false

    private var motionService: MotionTriggerService? = null
    private var isMotionBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
            val service = (binder as VideoRecordingService.RecordingBinder).getService()
            recordingService = service

            service.onRecordingStarted = {
                recordingSeconds = 0
                binding.tvRecordingTime.text = "⏺ 00:00"
                binding.tvRecordingTime.visibility = View.VISIBLE
                recordingHandler.postDelayed(recordingTick, 1000)
                updateCaptureButton(recording = true)
            }

            service.onRecordingFinalized = { errorCode ->
                recordingHandler.removeCallbacks(recordingTick)
                binding.tvRecordingTime.visibility = View.GONE
                updateCaptureButton(recording = false)
                if (errorCode != -1) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.record_error, errorCode),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(this@MainActivity, getString(R.string.video_saved), Toast.LENGTH_SHORT).show()
                }
                safeUnbindService()
                recordingService = null
                // Kamera wieder an Activity binden
                startCamera()
            }

            service.startCameraAndRecord(
                binding.previewView.surfaceProvider,
                isUsingFrontCamera,
                hasAudioPermission()
            )
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            recordingService = null
            isServiceBound = false
        }
    }

    private fun safeUnbindService() {
        if (isServiceBound) {
            unbindService(serviceConnection)
            isServiceBound = false
        }
    }

    private val macroServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
            val service = (binder as PhotoMacroService.MacroBinder).getService()
            macroService = service

            service.onPhotoTaken = { count ->
                binding.tvMacroStatus.text = getString(R.string.macro_active, count)
            }
            service.onMacroFinished = { total ->
                binding.tvMacroStatus.visibility = View.GONE
                updateMacroButton(running = false)
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.macro_done, total),
                    Toast.LENGTH_SHORT
                ).show()
                safeUnbindMacroService()
                macroService = null
                startCamera()
            }

            service.start(cameraPrefs.macroIntervalSeconds, cameraPrefs.macroPhotoCount)
            binding.tvMacroStatus.text = getString(R.string.macro_active, 0)
            binding.tvMacroStatus.visibility = View.VISIBLE
            updateMacroButton(running = true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            macroService = null
            isMacroBound = false
        }
    }

    private fun safeUnbindMacroService() {
        if (isMacroBound) {
            unbindService(macroServiceConnection)
            isMacroBound = false
        }
    }

    private val triggerServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
            val service = (binder as TriggerService.TriggerBinder).getService()
            triggerService = service

            service.onPhotoTaken = { count ->
                binding.tvMacroStatus.text = getString(R.string.macro_active, count)
            }
            service.onStopped = { total ->
                binding.tvMacroStatus.visibility = View.GONE
                updateMacroButton(running = false)
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.macro_done, total),
                    Toast.LENGTH_SHORT
                ).show()
                safeUnbindTriggerService()
                triggerService = null
                startCamera()
            }

            service.start(cameraPrefs.triggerRequiredPresses)
            binding.tvMacroStatus.text = getString(R.string.macro_active, 0)
            binding.tvMacroStatus.visibility = View.VISIBLE
            updateMacroButton(running = true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            triggerService = null
            isTriggerBound = false
        }
    }

    private fun safeUnbindTriggerService() {
        if (isTriggerBound) {
            unbindService(triggerServiceConnection)
            isTriggerBound = false
        }
    }

    private val motionServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
            val service = (binder as MotionTriggerService.MotionBinder).getService()
            motionService = service

            service.onPhotoTaken = { count ->
                binding.tvMacroStatus.text = getString(R.string.macro_active, count)
            }
            service.onStopped = { total ->
                binding.tvMacroStatus.visibility = View.GONE
                updateMacroButton(running = false)
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.macro_done, total),
                    Toast.LENGTH_SHORT
                ).show()
                safeUnbindMotionService()
                motionService = null
                startCamera()
            }

            service.start(cameraPrefs.motionThreshold)
            binding.tvMacroStatus.text = getString(R.string.macro_active, 0)
            binding.tvMacroStatus.visibility = View.VISIBLE
            updateMacroButton(running = true)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            motionService = null
            isMotionBound = false
        }
    }

    private fun safeUnbindMotionService() {
        if (isMotionBound) {
            unbindService(motionServiceConnection)
            isMotionBound = false
        }
    }

    // ── Zoom-Anzeige ──────────────────────────────────────────────────────────

    private val zoomHideHandler = Handler(Looper.getMainLooper())
    private val zoomHideRunnable = Runnable {
        binding.tvZoom.animate().alpha(0f).setDuration(400).withEndAction {
            binding.tvZoom.visibility = View.GONE
            binding.tvZoom.alpha = 1f
        }.start()
    }
    private val zoomObserver = Observer<ZoomState> { state ->
        binding.tvZoom.text = "%.1f×".format(state.zoomRatio)
        if (binding.tvZoom.visibility != View.VISIBLE) {
            binding.tvZoom.alpha = 1f
            binding.tvZoom.visibility = View.VISIBLE
        }
        zoomHideHandler.removeCallbacks(zoomHideRunnable)
        zoomHideHandler.postDelayed(zoomHideRunnable, 2000)
    }

    // ── Aufnahme-Timer ────────────────────────────────────────────────────────

    private val recordingHandler = Handler(Looper.getMainLooper())
    private val recordingTick = object : Runnable {
        override fun run() {
            recordingSeconds++
            binding.tvRecordingTime.text =
                "⏺ %02d:%02d".format(recordingSeconds / 60, recordingSeconds % 60)
            recordingHandler.postDelayed(this, 1000)
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        cameraPrefs = CameraPreferences(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        currentFlashMode = cameraPrefs.flashMode
        updateFlashButton()
        updateGridButton()
        setupGestureDetectors()

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnCapture.setOnClickListener { onCaptureClicked() }
        binding.btnSwitchCamera.setOnClickListener {
            if (recordingService != null || macroService != null || triggerService != null || motionService != null) return@setOnClickListener
            isUsingFrontCamera = !isUsingFrontCamera
            startCamera()
        }
        binding.btnFlash.setOnClickListener { cycleFlashMode() }
        binding.btnGrid.setOnClickListener { toggleGrid() }
        binding.btnMacro.setOnClickListener { onMacroClicked() }
        binding.btnPhotoMode.setOnClickListener { setVideoMode(false) }
        binding.btnVideoMode.setOnClickListener { setVideoMode(true) }

        if (!hasCameraPermission()) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO),
                REQUEST_CODE_PERMISSIONS
            )
        }
    }

    override fun onResume() {
        super.onResume()
        when {
            recordingService != null -> {
                recordingService?.attachSurfaceProvider(binding.previewView.surfaceProvider)
                applyPreviewRotation()
            }
            macroService != null || triggerService != null || motionService != null -> {
                // Makro/Auslöser/Bewegung läuft: Kamera bleibt im Service
            }
            hasCameraPermission() -> startCamera()
        }
    }

    override fun onPause() {
        super.onPause()
        // Kein Recording-Stop: falls Service aktiv, läuft die Aufnahme weiter
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        zoomHideHandler.removeCallbacks(zoomHideRunnable)
        recordingHandler.removeCallbacks(recordingTick)
        safeUnbindService()
        safeUnbindMacroService()
        safeUnbindTriggerService()
        safeUnbindMotionService()
    }

    // ── Modus-Wechsel ─────────────────────────────────────────────────────────

    private fun setVideoMode(video: Boolean) {
        if (recordingService != null || macroService != null || triggerService != null || motionService != null) return
        isVideoMode = video
        binding.btnPhotoMode.alpha = if (video) 0.45f else 1f
        binding.btnVideoMode.alpha = if (video) 1f else 0.45f
        binding.btnPhotoMode.setTypeface(null, if (video) android.graphics.Typeface.NORMAL else android.graphics.Typeface.BOLD)
        binding.btnVideoMode.setTypeface(null, if (video) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        updateCaptureButton()
        startCamera()
    }

    private fun updateCaptureButton(recording: Boolean = false) {
        when {
            !isVideoMode -> {
                binding.btnCapture.setImageResource(android.R.drawable.ic_menu_camera)
                binding.btnCapture.setBackgroundResource(R.drawable.circle_button_capture_bg)
            }
            recording -> {
                binding.btnCapture.setImageResource(R.drawable.ic_stop_recording)
                binding.btnCapture.setBackgroundResource(R.drawable.circle_button_video_bg)
            }
            else -> {
                binding.btnCapture.setImageResource(R.drawable.ic_video_record)
                binding.btnCapture.setBackgroundResource(R.drawable.circle_button_video_bg)
            }
        }
    }

    private fun onCaptureClicked() {
        if (isVideoMode) {
            if (recordingService != null) stopRecording() else startRecording()
        } else {
            takePhoto()
        }
    }

    // ── Gestures ──────────────────────────────────────────────────────────────

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestureDetectors() {
        scaleGestureDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = recordingService?.camera ?: camera ?: return true
                    val state = cam.cameraInfo.zoomState.value ?: return true
                    cam.cameraControl.setZoomRatio(
                        (state.zoomRatio * detector.scaleFactor)
                            .coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    )
                    return true
                }
            })

        gestureDetector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    val cam = recordingService?.camera ?: camera ?: return true
                    val point = binding.previewView.meteringPointFactory.createPoint(e.x, e.y)
                    cam.cameraControl.startFocusAndMetering(
                        FocusMeteringAction.Builder(point).build()
                    )
                    showFocusRing(e.rawX, e.rawY)
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val cam = recordingService?.camera ?: camera ?: return true
                    cam.cameraControl.setZoomRatio(1f)
                    return true
                }
            })

        binding.previewView.setOnTouchListener { _, event ->
            scaleGestureDetector.onTouchEvent(event)
            if (!scaleGestureDetector.isInProgress) gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun showFocusRing(rawX: Float, rawY: Float) {
        val loc = IntArray(2).also { binding.root.getLocationOnScreen(it) }
        binding.focusRing.apply {
            post {
                x = rawX - loc[0] - width / 2f
                y = rawY - loc[1] - height / 2f
                scaleX = 1.6f; scaleY = 1.6f; alpha = 1f
                visibility = View.VISIBLE
                animate().scaleX(1f).scaleY(1f).setDuration(250).start()
                postDelayed({
                    animate().alpha(0f).setDuration(350).withEndAction {
                        visibility = View.GONE; alpha = 1f
                    }.start()
                }, 1500)
            }
        }
    }

    // ── Blitz + Raster ────────────────────────────────────────────────────────

    private fun cycleFlashMode() {
        currentFlashMode = when (currentFlashMode) {
            ImageCapture.FLASH_MODE_OFF  -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else                         -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = currentFlashMode
        cameraPrefs.flashMode = currentFlashMode
        updateFlashButton()
    }

    private fun updateFlashButton() {
        binding.btnFlash.text = when (currentFlashMode) {
            ImageCapture.FLASH_MODE_AUTO -> getString(R.string.flash_auto)
            ImageCapture.FLASH_MODE_ON   -> getString(R.string.flash_on)
            else                         -> getString(R.string.flash_off)
        }
    }

    private fun toggleGrid() {
        cameraPrefs.showGrid = !cameraPrefs.showGrid
        updateGridButton()
    }

    private fun updateGridButton() {
        val show = cameraPrefs.showGrid
        binding.gridOverlay.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnGrid.text = getString(if (show) R.string.grid_on else R.string.grid_off)
    }

    // ── Kamera starten (Activity-owned) ───────────────────────────────────────

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            Toast.makeText(this, getString(R.string.permission_denied), Toast.LENGTH_SHORT).show()
        }
    }

    private fun startCamera() {
        currentRotation = if (isUsingFrontCamera) cameraPrefs.frontCameraRotation
                          else cameraPrefs.backCameraRotation

        val preview = Preview.Builder().build()
            .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

        val cameraSelector = if (isUsingFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
                              else CameraSelector.DEFAULT_BACK_CAMERA

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                cameraProvider?.unbindAll()

                imageCapture = if (!isVideoMode) {
                    ImageCapture.Builder()
                        .setFlashMode(currentFlashMode)
                        .setTargetRotation(Surface.ROTATION_0)
                        .build()
                } else null

                camera = if (imageCapture != null) {
                    cameraProvider?.bindToLifecycle(this, cameraSelector, preview, imageCapture!!)
                } else {
                    // Video-Modus ohne aktive Aufnahme: nur Preview binden
                    cameraProvider?.bindToLifecycle(this, cameraSelector, preview)
                }

                camera?.cameraInfo?.zoomState?.observe(this, zoomObserver)
                applyPreviewRotation()
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.camera_error), Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun applyPreviewRotation() {
        binding.previewView.post {
            val w = binding.previewView.width.toFloat()
            val h = binding.previewView.height.toFloat()
            val scale = if (currentRotation % 180 != 0) h / w else 1f
            binding.previewView.scaleX = if (isUsingFrontCamera) -scale else scale
            binding.previewView.scaleY = scale
            binding.previewView.rotation = currentRotation.toFloat()
        }
    }

    // ── Foto aufnehmen ────────────────────────────────────────────────────────

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return
        val fileName = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val tempFile = File(cacheDir, "temp_$fileName.jpg")

        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(tempFile).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (currentRotation != 0) rotateImageFile(tempFile, currentRotation)
                    if (cameraPrefs.stripExif) ImageProcessing.stripExif(tempFile)
                    val savedPath = moveToPermanentStorage(tempFile, fileName)
                    tempFile.delete()
                    Toast.makeText(
                        this@MainActivity,
                        if (savedPath != null) getString(R.string.photo_saved, savedPath)
                        else getString(R.string.saf_error),
                        Toast.LENGTH_LONG
                    ).show()
                }

                override fun onError(e: ImageCaptureException) {
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.capture_error, e.message),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    private fun moveToPermanentStorage(tempFile: File, fileName: String): String? {
        val storageUri = cameraPrefs.storageUri
        return if (storageUri.isEmpty()) {
            val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: return null
            val dest = File(dir, "IMG_$fileName.jpg")
            tempFile.copyTo(dest, overwrite = true)
            dest.absolutePath
        } else {
            val treeUri = Uri.parse(storageUri)
            val docDir = DocumentFile.fromTreeUri(this, treeUri) ?: return null
            val docFile = docDir.createFile("image/jpeg", "IMG_$fileName.jpg") ?: return null
            contentResolver.openOutputStream(docFile.uri)?.use { out ->
                tempFile.inputStream().use { it.copyTo(out) }
            }
            docFile.uri.lastPathSegment ?: docFile.uri.toString()
        }
    }

    private fun rotateImageFile(file: File, additionalRotation: Int) {
        try {
            val exif = ExifInterface(file.absolutePath)
            val exifDegrees = exifOrientationToDegrees(
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            )
            val totalRotation = (exifDegrees + additionalRotation) % 360
            if (totalRotation == 0) return

            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            val matrix = Matrix().apply {
                postRotate(totalRotation.toFloat(), bitmap.width / 2f, bitmap.height / 2f)
            }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            FileOutputStream(file).use { rotated.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bitmap.recycle()
            rotated.recycle()

            val exifAfter = ExifInterface(file.absolutePath)
            exifAfter.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exifAfter.saveAttributes()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.rotation_error, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    private fun exifOrientationToDegrees(orientation: Int) = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90  -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }

    // ── Video aufnehmen (über Service) ────────────────────────────────────────

    private fun startRecording() {
        // Kamera von der Activity freigeben; Service übernimmt
        cameraProvider?.unbindAll()
        camera = null

        val intent = Intent(this, VideoRecordingService::class.java)
        startForegroundService(intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        isServiceBound = true
    }

    private fun stopRecording() {
        recordingService?.stopRecording()
    }

    // ── Foto-Makro ────────────────────────────────────────────────────────────

    private fun onMacroClicked() {
        when {
            macroService != null   -> macroService?.stop()
            triggerService != null -> triggerService?.stop()
            motionService != null  -> motionService?.stop()
            recordingService != null -> return
            else -> startMacro()
        }
    }

    private fun startMacro() {
        when (cameraPrefs.macroType) {
            CameraPreferences.MACRO_TYPE_TRIGGER -> {
                if (!isAccessibilityServiceEnabled()) {
                    showAccessibilityRequiredDialog()
                    return
                }
                cameraProvider?.unbindAll()
                camera = null
                val intent = Intent(this, TriggerService::class.java)
                startForegroundService(intent)
                bindService(intent, triggerServiceConnection, Context.BIND_AUTO_CREATE)
                isTriggerBound = true
            }
            CameraPreferences.MACRO_TYPE_MOTION -> {
                cameraProvider?.unbindAll()
                camera = null
                val intent = Intent(this, MotionTriggerService::class.java)
                startForegroundService(intent)
                bindService(intent, motionServiceConnection, Context.BIND_AUTO_CREATE)
                isMotionBound = true
            }
            else -> {
                cameraProvider?.unbindAll()
                camera = null
                val intent = Intent(this, PhotoMacroService::class.java)
                startForegroundService(intent)
                bindService(intent, macroServiceConnection, Context.BIND_AUTO_CREATE)
                isMacroBound = true
            }
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val enabledServices = android.provider.Settings.Secure.getString(
            contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val serviceClass = VolumeKeyAccessibilityService::class.java.name
        val targetId = "$packageName/$serviceClass"
        android.util.Log.d("MainActivity",
            "A11y enabled list: $enabledServices  looking for: $targetId")
        return enabledServices.split(":").any {
            it.equals(targetId, ignoreCase = true) ||
            it.equals("$packageName/.${VolumeKeyAccessibilityService::class.java.simpleName}", ignoreCase = true)
        }
    }

    private fun showAccessibilityRequiredDialog() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.a11y_required_title)
            .setMessage(R.string.a11y_required_message)
            .setPositiveButton(R.string.a11y_open_settings) { _, _ ->
                startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateMacroButton(running: Boolean) {
        binding.btnMacro.text = if (running) "■ Makro" else getString(R.string.macro_button)
        binding.btnMacro.setTextColor(
            if (running) getColor(android.R.color.holo_red_light)
            else getColor(android.R.color.white)
        )
        updateDisguise(running)
    }

    // ── Tarn-Bildschirm ──────────────────────────────────────────────────────

    private var disguiseTapCount = 0
    private var disguiseTapTimestamp = 0L

    private fun updateDisguise(macroRunning: Boolean) {
        if (macroRunning && cameraPrefs.disguiseEnabled) {
            // ActionBar verbergen, damit der App-Titel nicht über dem Overlay sichtbar bleibt
            supportActionBar?.hide()
            binding.disguiseOverlay.visibility = View.VISIBLE
            binding.disguiseNote.visibility = when (cameraPrefs.disguiseType) {
                CameraPreferences.DISGUISE_NOTE -> View.VISIBLE
                else -> View.GONE
            }
            // Bei Schwarz-Tarnung auch Statusleiste und Navigationsleiste verbergen
            if (cameraPrefs.disguiseType == CameraPreferences.DISGUISE_BLACK) {
                setSystemBarsVisible(false)
            } else {
                setSystemBarsVisible(true)
            }
            // 5 schnelle Taps innerhalb 2 Sek. blenden Overlay aus
            binding.disguiseOverlay.setOnClickListener {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - disguiseTapTimestamp > 2000) disguiseTapCount = 0
                disguiseTapTimestamp = now
                disguiseTapCount++
                if (disguiseTapCount >= 5) {
                    binding.disguiseOverlay.visibility = View.GONE
                    disguiseTapCount = 0
                    supportActionBar?.show()
                    setSystemBarsVisible(true)
                }
            }
        } else {
            binding.disguiseOverlay.visibility = View.GONE
            binding.disguiseOverlay.setOnClickListener(null)
            supportActionBar?.show()
            setSystemBarsVisible(true)
        }
    }

    private fun setSystemBarsVisible(visible: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(!visible)
            window.insetsController?.let { c ->
                if (visible) {
                    c.show(android.view.WindowInsets.Type.systemBars())
                } else {
                    c.hide(android.view.WindowInsets.Type.systemBars())
                    c.systemBarsBehavior =
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (visible) {
                View.SYSTEM_UI_FLAG_VISIBLE
            } else {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
        }
    }

    companion object {
        private const val REQUEST_CODE_PERMISSIONS = 100
    }
}
