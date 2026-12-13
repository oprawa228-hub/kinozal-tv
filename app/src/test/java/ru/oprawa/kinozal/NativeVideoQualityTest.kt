package ru.oprawa.kinozal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NativeVideoQualityTest {
    @Test fun noFrameYetDoesNotTurnAChoiceIntoPlayback() {
        val requested = NativeVideoQuality(manual = 1440).withOutput(-1, 0)
        assertEquals("…", requested.currentLabel)
        assertEquals("…", requested.buttonLabel)
        assertEquals("Выбрано 1440p", requested.status)
    }

    @Test fun bufferedFramesKeepTheirOwnResolutionUntilManualSwitch() {
        val pending = NativeVideoQuality(current = 480).copy(manual = 1440)
        assertSame(pending, pending.withOutput(480, 1440))
        assertEquals("Сейчас 480p · Выбрано 1440p", pending.status)
        assertEquals("480p", pending.buttonLabel)
        val switched = pending.withOutput(1440, 480)
        assertEquals("1440p", switched.currentLabel)
        assertEquals("1440p", switched.buttonLabel)
    }

    @Test fun automaticAdaptationDoesNotChangeMode() {
        val auto = NativeVideoQuality().withOutput(480, 480).withOutput(1440, 480)
        assertEquals("Сейчас 1440p · Авто", auto.status)
        assertEquals("Авто", auto.buttonLabel)
        assertEquals("Авто", auto.withOutput(720, 1440).buttonLabel)
    }

    @Test fun automaticLimitIsNotTheCurrentResolutionAfterRollback() {
        val manual = NativeVideoQuality(current = 480, manual = 1440)
        val restored = manual.copy(manual = 0, cap = 1080)
        assertEquals("Сейчас 480p · Авто до 1080p", restored.status)
        assertEquals("Авто", restored.buttonLabel)
    }

    @Test fun noFrameMetadataFallsBackToVideoSize() {
        val selected = NativeVideoQuality(manual = 1080)
        assertEquals("720p", selected.withOutput(-1, 720).buttonLabel)
        assertEquals("1080p", selected.withOutput(0, 1080).buttonLabel)
    }
}
