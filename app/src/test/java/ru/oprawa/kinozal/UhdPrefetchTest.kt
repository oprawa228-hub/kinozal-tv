package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class UhdPrefetchTest {
    @Test fun onlyTwoNearestUhdPostersUseTheLargeDecode() {
        assertTrue(prefetchFullPoster(true, Kind.VIDEO, 0, 24 shl 20))
        assertTrue(prefetchFullPoster(true, Kind.PLAYLIST, 1, 28 shl 20))
        assertFalse(prefetchFullPoster(true, Kind.VIDEO, 2, 28 shl 20))
        assertFalse(prefetchFullPoster(true, Kind.VIDEO, -1, 28 shl 20))
    }

    @Test fun portraitsStandardWindowsAndSmallCachesKeepSmallDecodes() {
        assertFalse(prefetchFullPoster(true, Kind.CHANNEL, 0, 28 shl 20))
        assertFalse(prefetchFullPoster(false, Kind.VIDEO, 0, 28 shl 20))
        assertFalse(prefetchFullPoster(true, Kind.VIDEO, 0, 23 shl 20))
    }
}
