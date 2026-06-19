package com.example.kameragedreht

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * AccessibilityService, der Lautstärketasten direkt im Input-Dispatcher abfängt —
 * funktioniert auch bei gesperrtem Bildschirm, unabhängig vom Audio-Stream-Routing.
 *
 * Muss vom Nutzer einmalig aktiviert werden:
 *   Einstellungen → Bedienungshilfen → Installierte Apps → KameraGedreht → Einschalten
 */
class VolumeKeyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.d(TAG, "onServiceConnected")
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = info
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val callback = volumeDownCallback ?: return false

        if (event.action == KeyEvent.ACTION_DOWN) {
            Log.d(TAG, "Volume DOWN intercepted (callback active)")
            callback.invoke()
        }
        // Beide Aktionen verbrauchen, damit die Lautstärke nicht wirklich geändert wird
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        private const val TAG = "VolumeKeyA11y"
        @Volatile var volumeDownCallback: (() -> Unit)? = null
    }
}
