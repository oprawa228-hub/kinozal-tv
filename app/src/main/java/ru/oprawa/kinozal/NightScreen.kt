package ru.oprawa.kinozal

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// Owned by the Activity for the current video, not by a decoder. A source
// retry can replace the whole player without flashing a loading poster at night.
internal class NightScreen {
    var active by mutableStateOf(false)
        private set
    private var wakingKey = -1

    fun cover() { active = true }

    fun wake(): Boolean {
        if (!active) return false
        active = false
        return true
    }

    fun reset() {
        active = false
        wakingKey = -1
    }

    // Eat the whole gesture, including the release of OK and repeats from a
    // held arrow. Back is handled exclusively by the Activity's BackHandler:
    // Android TV may deliver an invoked-back callback as well as a raw key.
    fun consume(code: Int, down: Boolean, repeats: Int): Boolean {
        if (code == wakingKey) {
            if (!down || repeats == 0) wakingKey = -1
            if (!down || repeats > 0) return true
        }
        if (!active || !down || repeats != 0) return false
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> Unit
            else -> if (playerButton(code) == null) return false
        }
        wakingKey = code
        return wake()
    }
}
