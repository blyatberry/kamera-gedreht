package com.example.kameragedreht

import android.content.Context
import android.content.SharedPreferences

class CameraPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var backCameraRotation: Int
        get() = prefs.getInt(KEY_BACK_ROTATION, 0)
        set(value) = prefs.edit().putInt(KEY_BACK_ROTATION, value).apply()

    var frontCameraRotation: Int
        get() = prefs.getInt(KEY_FRONT_ROTATION, 0)
        set(value) = prefs.edit().putInt(KEY_FRONT_ROTATION, value).apply()

    var storageUri: String
        get() = prefs.getString(KEY_STORAGE_URI, "") ?: ""
        set(value) = prefs.edit().putString(KEY_STORAGE_URI, value).apply()

    // 0 = FLASH_MODE_OFF, 1 = FLASH_MODE_ON, 2 = FLASH_MODE_AUTO
    var flashMode: Int
        get() = prefs.getInt(KEY_FLASH_MODE, 0)
        set(value) = prefs.edit().putInt(KEY_FLASH_MODE, value).apply()

    var showGrid: Boolean
        get() = prefs.getBoolean(KEY_SHOW_GRID, false)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_GRID, value).apply()

    /** 0 = Intervall, 1 = Auslöser (Taste), 2 = Bewegung (Kamerabild) */
    var macroType: Int
        get() = prefs.getInt(KEY_MACRO_TYPE, 0)
        set(value) = prefs.edit().putInt(KEY_MACRO_TYPE, value).apply()

    /** Index in MOTION_SENSITIVITY_LABELS */
    var motionSensitivityIndex: Int
        get() = prefs.getInt(KEY_MOTION_SENSITIVITY, 1)   // default: Mittel
        set(value) = prefs.edit().putInt(KEY_MOTION_SENSITIVITY, value).apply()

    val motionThreshold: Int get() = MOTION_SENSITIVITY_THRESHOLDS[motionSensitivityIndex]

    // ── Burst-Modus ────────────────────────────────────────────────────────
    /** Index in BURST_COUNT_VALUES; 0 = aus (Einzelbild) */
    var burstCountIndex: Int
        get() = prefs.getInt(KEY_BURST_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_BURST_COUNT, value).apply()

    val burstCount: Int      get() = BURST_COUNT_VALUES[burstCountIndex]
    val burstDelayMs: Long   get() = 200L  // fest, 5 Fotos/Sek.

    // ── EXIF-Stripping ─────────────────────────────────────────────────────
    var stripExif: Boolean
        get() = prefs.getBoolean(KEY_STRIP_EXIF, false)
        set(value) = prefs.edit().putBoolean(KEY_STRIP_EXIF, value).apply()

    // ── Tarn-Bildschirm ────────────────────────────────────────────────────
    var disguiseEnabled: Boolean
        get() = prefs.getBoolean(KEY_DISGUISE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_DISGUISE_ENABLED, value).apply()

    /** 0 = Schwarz, 1 = Notizen */
    var disguiseType: Int
        get() = prefs.getInt(KEY_DISGUISE_TYPE, 0)
        set(value) = prefs.edit().putInt(KEY_DISGUISE_TYPE, value).apply()

    /** Index in MACRO_INTERVAL_SECONDS */
    var macroIntervalIndex: Int
        get() = prefs.getInt(KEY_MACRO_INTERVAL, 1)
        set(value) = prefs.edit().putInt(KEY_MACRO_INTERVAL, value).apply()

    /** Index in MACRO_COUNT_VALUES */
    var macroCountIndex: Int
        get() = prefs.getInt(KEY_MACRO_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_MACRO_COUNT, value).apply()

    /** Index in TRIGGER_PRESS_VALUES */
    var triggerPressIndex: Int
        get() = prefs.getInt(KEY_TRIGGER_PRESS, 1)   // default: 2× drücken
        set(value) = prefs.edit().putInt(KEY_TRIGGER_PRESS, value).apply()

    val macroIntervalSeconds: Int  get() = MACRO_INTERVAL_SECONDS[macroIntervalIndex]
    val macroPhotoCount: Int       get() = MACRO_COUNT_VALUES[macroCountIndex]
    val triggerRequiredPresses: Int get() = TRIGGER_PRESS_VALUES[triggerPressIndex]

    companion object {
        private const val PREFS_NAME = "camera_prefs"
        private const val KEY_BACK_ROTATION  = "back_camera_rotation"
        private const val KEY_FRONT_ROTATION = "front_camera_rotation"
        private const val KEY_STORAGE_URI    = "storage_uri"
        private const val KEY_FLASH_MODE     = "flash_mode"
        private const val KEY_SHOW_GRID      = "show_grid"
        private const val KEY_MACRO_TYPE     = "macro_type"
        private const val KEY_MACRO_INTERVAL = "macro_interval"
        private const val KEY_MACRO_COUNT    = "macro_count"
        private const val KEY_TRIGGER_PRESS  = "trigger_press"
        private const val KEY_MOTION_SENSITIVITY = "motion_sensitivity"
        private const val KEY_BURST_COUNT     = "burst_count"
        private const val KEY_STRIP_EXIF      = "strip_exif"
        private const val KEY_DISGUISE_ENABLED = "disguise_enabled"
        private const val KEY_DISGUISE_TYPE   = "disguise_type"

        val ROTATION_OPTIONS = listOf(0, 90, 180, 270)
        val ROTATION_LABELS  = listOf("0°", "90°", "180°", "270°")

        val MACRO_TYPE_LABELS      = listOf("Intervall", "Auslöser (Taste)", "Bewegung (Kamerabild)")
        const val MACRO_TYPE_INTERVAL = 0
        const val MACRO_TYPE_TRIGGER  = 1
        const val MACRO_TYPE_MOTION   = 2

        // Anzahl veränderter Sample-Punkte (von 24×24 = 576), ab der Bewegung gilt.
        // Niedrig = grobe Bewegung nötig, Hoch = reagiert schon auf kleine Änderungen.
        val MOTION_SENSITIVITY_THRESHOLDS = listOf(40, 15, 4)
        val MOTION_SENSITIVITY_LABELS     = listOf("Niedrig", "Mittel", "Hoch")

        val BURST_COUNT_VALUES = listOf(1, 3, 5, 10)
        val BURST_COUNT_LABELS = listOf("Aus (Einzelbild)", "3 Fotos", "5 Fotos", "10 Fotos")

        val DISGUISE_TYPE_LABELS = listOf("Schwarzer Bildschirm", "Notiz-Optik")
        const val DISGUISE_BLACK = 0
        const val DISGUISE_NOTE  = 1

        val MACRO_INTERVAL_SECONDS = listOf(5, 10, 30, 60, 300, 900)
        val MACRO_INTERVAL_LABELS  = listOf("5 Sek.", "10 Sek.", "30 Sek.", "1 Min.", "5 Min.", "15 Min.")
        val MACRO_COUNT_VALUES     = listOf(0, 5, 10, 20, 50, 100)
        val MACRO_COUNT_LABELS     = listOf("Unbegrenzt", "5", "10", "20", "50", "100")

        val TRIGGER_PRESS_VALUES = listOf(1, 2, 3)
        val TRIGGER_PRESS_LABELS = listOf(
            "1× Lautstärke runter",
            "2× Lautstärke runter",
            "3× Lautstärke runter"
        )
    }
}
