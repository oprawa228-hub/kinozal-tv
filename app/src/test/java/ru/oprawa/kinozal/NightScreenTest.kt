package ru.oprawa.kinozal

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test

class NightScreenTest {
    @Test fun firstGestureRestoresVideoWithoutSendingATransportCommand() {
        for (code in listOf(KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER,
                KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN,
                KEYCODE_MEDIA_FAST_FORWARD, KEYCODE_MEDIA_REWIND, KEYCODE_MEDIA_PREVIOUS, KEYCODE_MEDIA_NEXT)) {
            val night = NightScreen()
            assertFalse(night.consume(code,true,0))
            night.cover()
            assertTrue(night.consume(code,true,0))
            assertFalse(night.active)
            for (i in 1..12) assertTrue(night.consume(code,true,i))
            assertTrue(night.consume(code,false,0))
            assertFalse(night.consume(code,true,0))
            assertFalse(night.consume(code,false,0))
        }
    }

    @Test fun onlyTheBackCallbackWakesTheScreenEvenIfAndroidDeliversRawKeysToo() {
        val night = NightScreen()
        night.cover()
        assertFalse(night.consume(KEYCODE_BACK,true,0))
        assertFalse(night.consume(KEYCODE_BACK,false,0))
        assertTrue(night.wake())
        assertFalse(night.wake())
    }

    @Test fun volumeAndPlaybackControlsLeaveScreenBlack() {
        val night = NightScreen()
        night.cover()
        for (code in listOf(KEYCODE_VOLUME_UP,KEYCODE_VOLUME_DOWN,KEYCODE_VOLUME_MUTE,KEYCODE_HOME,
                KEYCODE_POWER,KEYCODE_MEDIA_PLAY_PAUSE,KEYCODE_MEDIA_PLAY,KEYCODE_MEDIA_PAUSE)) {
            assertFalse(night.consume(code,true,0))
            assertFalse(night.consume(code,false,0))
            assertTrue(night.active)
        }
        assertTrue(night.wake())
        assertFalse(night.wake())
    }

    @Test fun switchingVideoOrLeavingClearsTheCoverAndPendingKey() {
        val night = NightScreen()
        night.cover()
        night.reset()
        assertFalse(night.active)
        night.cover()
        assertTrue(night.consume(KEYCODE_DPAD_CENTER,true,0))
        night.reset()
        assertFalse(night.consume(KEYCODE_DPAD_CENTER,false,0))
    }

    @Test fun lostReleaseDoesNotBlockANewPress() {
        val night = NightScreen()
        night.cover()
        assertTrue(night.consume(KEYCODE_DPAD_LEFT,true,0))
        assertFalse(night.consume(KEYCODE_DPAD_LEFT,true,0))
    }
}
