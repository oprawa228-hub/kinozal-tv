package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class PreviewEightTest {
    @Test fun onlySimultaneousDuplicateCaptionsAtTheSamePositionAreCollapsed() {
        val lines = listOf("Один\nДва", "Один\nДва", "Два", "Один\nДва")
        fun key(index: Int) = captionKey(lines[index],true,-1f-index,if(index == 3) .1f else .5f,1)
        assertEquals(listOf(0,2,3), distinctCaptions(lines.indices.toList(),::key))
        assertEquals(listOf(1), distinctCaptions(listOf(1),::key))
        assertEquals(listOf(0,1), distinctCaptions(listOf(0,1)) { captionKey(null,true,-1f,0f,0) })
    }

    @Test fun preserveNonStackingPlacementsEvenWhenTextMatches() {
        val items = listOf("Слева","Слева")
        assertSame(items, distinctCaptions(items) { captionKey(it,false,.7f,0f,0) })
        assertSame(items, distinctCaptions(items) { captionKey(it,true,1f,0f,0) })
    }

    @Test fun liveIndicatorUsesSeekableEdgeAndIgnoresNormalHlsLag() {
        assertEquals(0L,behindBroadcast(-1,5000))
        assertEquals(0L,behindBroadcast(15000,15800))
        assertEquals(0L,behindBroadcast(15000,12500))
        assertEquals(29500L,behindBroadcast(60000,30500))
    }

    @Test fun noSubscriberCountIsBetterThanInventingOne() {
        assertEquals("",channelAudience(-1))
        assertEquals("",channelAudience(0))
    }

    @Test fun subscriberCountUsesRussianNounsAndKeepsTheReportedScale() {
        assertEquals("1 подписчик", channelAudience(1))
        assertEquals("23 подписчика", channelAudience(23))
        assertEquals("112 подписчиков", channelAudience(112))
        assertEquals("999,9 тыс. подписчиков", channelAudience(999_999))
        assertEquals("57,3 млн подписчиков", channelAudience(57_300_000))
        assertEquals("1 млрд подписчиков", channelAudience(1_000_000_000L))
    }

    @Test fun twoChannelRowsAtBothSupportedTextSizes() {
        for (scale in listOf(1f, 1.15f)) {
            val size = splitGridSize(640f,540f-ChannelTop,scale)
            assertTrue(size.poster >= 150f)
            assertTrue(size.poster + SplitCaptionGap + 33.6f*scale <= size.row)
            assertTrue(size.row * 2 + 14 + ChannelTop <= 540)
        }
    }

    @Test fun captionPreviewAndPlayerShareTheSameThreeSizes() {
        assertEquals(3,Setting.CAPTION_SIZE.options().size)
        assertTrue(captionFraction(0) < captionFraction(1))
        assertTrue(captionFraction(1) < captionFraction(2))
        assertEquals(.05f,captionFraction(1),0f)
        assertEquals(captionFraction(1),captionFraction(3),0f)
        assertEquals(beast,previewCover(Setting.CAPTION_SIZE,listOf(nasa,beast),null,null))
    }
}
