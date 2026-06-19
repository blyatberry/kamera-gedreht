package com.example.kameragedreht

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.kameragedreht.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var cameraPrefs: CameraPreferences

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        // Dauerhaften Zugriff auf den gewählten Ordner sichern
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        cameraPrefs.storageUri = uri.toString()
        updateStoragePathDisplay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraPrefs = CameraPreferences(this)

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            CameraPreferences.ROTATION_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        binding.spinnerBackCamera.adapter = adapter
        binding.spinnerFrontCamera.adapter = adapter

        val backIndex = CameraPreferences.ROTATION_OPTIONS.indexOf(cameraPrefs.backCameraRotation)
        val frontIndex = CameraPreferences.ROTATION_OPTIONS.indexOf(cameraPrefs.frontCameraRotation)
        binding.spinnerBackCamera.setSelection(if (backIndex >= 0) backIndex else 0)
        binding.spinnerFrontCamera.setSelection(if (frontIndex >= 0) frontIndex else 0)

        updateStoragePathDisplay()

        binding.btnPickFolder.setOnClickListener {
            folderPickerLauncher.launch(null)
        }

        binding.btnResetStorage.setOnClickListener {
            cameraPrefs.storageUri = ""
            updateStoragePathDisplay()
        }

        // ── Makro-Typ ──────────────────────────────────────────────────────────
        val macroTypeAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.MACRO_TYPE_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerMacroType.adapter = macroTypeAdapter
        binding.spinnerMacroType.setSelection(cameraPrefs.macroType)
        binding.spinnerMacroType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateMacroSections(pos)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateMacroSections(cameraPrefs.macroType)

        // ── Intervall ──────────────────────────────────────────────────────────
        val intervalAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.MACRO_INTERVAL_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerMacroInterval.adapter = intervalAdapter
        binding.spinnerMacroInterval.setSelection(cameraPrefs.macroIntervalIndex)

        val countAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.MACRO_COUNT_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerMacroCount.adapter = countAdapter
        binding.spinnerMacroCount.setSelection(cameraPrefs.macroCountIndex)

        // ── Auslöser ───────────────────────────────────────────────────────────
        val triggerAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.TRIGGER_PRESS_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerTriggerPress.adapter = triggerAdapter
        binding.spinnerTriggerPress.setSelection(cameraPrefs.triggerPressIndex)

        // ── Bewegung ───────────────────────────────────────────────────────────
        val motionAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.MOTION_SENSITIVITY_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerMotionSensitivity.adapter = motionAdapter
        binding.spinnerMotionSensitivity.setSelection(cameraPrefs.motionSensitivityIndex)

        // ── Burst + EXIF ───────────────────────────────────────────────────────
        val burstAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.BURST_COUNT_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerBurstCount.adapter = burstAdapter
        binding.spinnerBurstCount.setSelection(cameraPrefs.burstCountIndex)

        binding.switchStripExif.isChecked = cameraPrefs.stripExif

        // ── Tarn-Bildschirm ────────────────────────────────────────────────────
        val disguiseAdapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item, CameraPreferences.DISGUISE_TYPE_LABELS
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerDisguiseType.adapter = disguiseAdapter
        binding.spinnerDisguiseType.setSelection(cameraPrefs.disguiseType)
        binding.switchDisguise.isChecked = cameraPrefs.disguiseEnabled

        binding.btnSave.setOnClickListener {
            val backRotation = CameraPreferences.ROTATION_OPTIONS[binding.spinnerBackCamera.selectedItemPosition]
            val frontRotation = CameraPreferences.ROTATION_OPTIONS[binding.spinnerFrontCamera.selectedItemPosition]
            cameraPrefs.backCameraRotation        = backRotation
            cameraPrefs.frontCameraRotation       = frontRotation
            cameraPrefs.macroType                 = binding.spinnerMacroType.selectedItemPosition
            cameraPrefs.macroIntervalIndex        = binding.spinnerMacroInterval.selectedItemPosition
            cameraPrefs.macroCountIndex           = binding.spinnerMacroCount.selectedItemPosition
            cameraPrefs.triggerPressIndex         = binding.spinnerTriggerPress.selectedItemPosition
            cameraPrefs.motionSensitivityIndex    = binding.spinnerMotionSensitivity.selectedItemPosition
            cameraPrefs.burstCountIndex           = binding.spinnerBurstCount.selectedItemPosition
            cameraPrefs.stripExif                 = binding.switchStripExif.isChecked
            cameraPrefs.disguiseEnabled           = binding.switchDisguise.isChecked
            cameraPrefs.disguiseType              = binding.spinnerDisguiseType.selectedItemPosition
            finish()
        }
    }

    private fun updateMacroSections(macroType: Int) {
        val intervalVis = if (macroType == CameraPreferences.MACRO_TYPE_INTERVAL) View.VISIBLE else View.GONE
        val triggerVis  = if (macroType == CameraPreferences.MACRO_TYPE_TRIGGER)  View.VISIBLE else View.GONE
        val motionVis   = if (macroType == CameraPreferences.MACRO_TYPE_MOTION)   View.VISIBLE else View.GONE

        binding.tvIntervalHeader.visibility        = intervalVis
        binding.spinnerMacroInterval.visibility    = intervalVis
        binding.tvCountHeader.visibility           = intervalVis
        binding.spinnerMacroCount.visibility       = intervalVis

        binding.tvTriggerHeader.visibility         = triggerVis
        binding.spinnerTriggerPress.visibility     = triggerVis

        binding.tvMotionHeader.visibility          = motionVis
        binding.spinnerMotionSensitivity.visibility = motionVis
    }

    private fun updateStoragePathDisplay() {
        val uri = cameraPrefs.storageUri
        binding.tvStoragePath.text = if (uri.isEmpty()) {
            getString(R.string.storage_default)
        } else {
            // Lesbaren Pfad aus der URI extrahieren
            Uri.parse(uri).lastPathSegment ?: uri
        }
    }
}
