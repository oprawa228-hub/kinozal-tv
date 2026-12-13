package ru.oprawa.kinozal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NativeVideoQualityTest {
    @Test fun noFrameYetDoesNotTurnAChoiceIntoPlayback() {
        val requested = NativeVideoQuality(manual = 1440).withOutput(-1, 0)
        assertEquals("…", requested.currentLabel)
        assertEquals("→ 1440p", requested.modeBadge)
        assertEquals("Выбрано 1440p", requested.status)
    }

    @Test fun bufferedFramesKeepTheirOwnResolutionUntilManualSwitch() {
        val pending = NativeVideoQuality(current = 480).copy(manual = 1440)
        assertSame(pending, pending.withOutput(480, 1440))
        assertEquals("Сейчас 480p · Выбрано 1440p", pending.status)
        assertEquals("→ 1440p", pending.modeBadge)
        val switched = pending.withOutput(1440, 480)
        assertEquals("1440p", switched.currentLabel)
        assertEquals("Вручную", switched.modeBadge)
    }

    @Test fun automaticAdaptationDoesNotChangeMode() {
        val auto = NativeVideoQuality().withOutput(480, 480).withOutput(1440, 480)
        assertEquals("Сейчас 1440p · Авто", auto.status)
        assertEquals("Авто", auto.withOutput(720, 1440).modeBadge)
    }

    @Test fun automaticLimitIsNotTheCurrentResolutionAfterRollback() {
        val manual = NativeVideoQuality(current = 480, manual = 1440)
        val restored = manual.copy(manual = 0, cap = 1080)
        assertEquals("Сейчас 480p · Авто до 1080p", restored.status)
        assertEquals("до 1080p", restored.modeBadge)
    }

    @Test fun noFrameMetadataFallsBackToVideoSize() {
        assertEquals("720p", NativeVideoQuality().withOutput(-1, 720).currentLabel)
        assertEquals("1080p", NativeVideoQuality().withOutput(0, 1080).currentLabel)
    }
}
