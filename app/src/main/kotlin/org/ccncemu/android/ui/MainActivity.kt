package org.ccncemu.android.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ccncemu.android.CcncApplication
import org.ccncemu.core.BootMode
import org.ccncemu.core.Key

class MainActivity : ComponentActivity() {
    private val controller by lazy { CcncApplication.of(this).controller }

    /** Set while a text field needs the keyboard. */
    var typing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val session by controller.session.collectAsStateWithLifecycle()
            val current = session
            if (current == null || current.config.mode == BootMode.CHECK_FIRMWARE) {
                CcncTheme { SetupRoute(controller, CcncApplication.of(this).settings) }
            } else {
                // Light colours around the dark picture would dazzle.
                CcncTheme(dark = true) { MachineRoute(current, controller, CcncApplication.of(this).settings) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        controller.setForeground(true)
    }

    override fun onStop() {
        controller.setForeground(false)
        super.onStop()
    }

    /** A real keyboard works in the guest; the codes up to F12 are the same as on a PC. */
    @SuppressLint("RestrictedApi") // Overriding a method of Activity is fine; androidx only hides its own version.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val session = controller.session.value
        val isKey = event.scanCode in 1..88 && event.keyCode != KeyEvent.KEYCODE_BACK && event.repeatCount == 0
        if (session == null || typing || !isKey || !session.status.value.screenUsable) return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> session.key(Key(0, event.scanCode), true)
            KeyEvent.ACTION_UP -> session.key(Key(0, event.scanCode), false)
        }
        return true
    }
}
