package ru.oprawa.kinozal

import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class SplitGridGeometryTest {
    @Test fun sidebarAndTwoThumbnailsStayInsideTheSafeMargins() {
        assertEquals(265f,CatalogPaneWidth.value,0f)
        val start = CatalogPaneWidth.value + 25f
        val width = 960f - start - 30f
        val card = (width - 18f) / 2
        for(scale in listOf(1f,1.15f)) {
            val size = splitGridSize(width,479f,scale)
            assertEquals(1,size.titleLines)
            assertEquals(card * 9f / 16,size.poster,0.01f)
            assertEquals(930f,start + size.poster * 16f / 9 * 2 + 18f,0.01f)
        }
    }

    @Test fun bothRowsFitEvenWhenSystemAndAppEnlargeText() {
        for(scale in listOf(1f,1.15f,1.15f * 1.15f)) {
            val size = splitGridSize(640f,479f,scale)
            for(density in listOf(1f,1.5f,2f,3f)) {
                fun px(dp: Float) = (dp * density).roundToInt()
                val avatarTop = px(size.poster) + px(SplitCaptionGap.toFloat())
                val caption = ceil(18f * scale * density).toInt() * size.titleLines +
                    px(3f) + ceil(15.6f * scale * density).toInt()
                assertTrue(avatarTop >= px(size.poster) + px(8f))
                assertTrue(avatarTop + maxOf(caption,px(30f)) <= px(size.row))
                assertTrue(px(61f) + px(size.row) * 2 + px(14f) <= px(540f))
            }
        }
    }

    @Test fun tallerGridRestoresSecondTitleLineWithoutStretchingThePoster() {
        val size = splitGridSize(640f,560f,1.15f)
        assertEquals(2,size.titleLines)
        assertEquals(311f * 9f / 16,size.poster,0.01f)
    }
}
