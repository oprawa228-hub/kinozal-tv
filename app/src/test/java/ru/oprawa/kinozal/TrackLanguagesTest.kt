package ru.oprawa.kinozal

import androidx.media3.common.C
import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.NativeAction.AUDIO
import ru.oprawa.kinozal.NativeAction.CAPTIONS
import ru.oprawa.kinozal.NativeAction.QUALITY

class TrackLanguagesTest {
    private fun storage(map: MutableMap<String,String>): TrackPreferences = TrackPreferences(map::get) { key,tag ->
        if (tag == null) map.remove(key) else map[key] = tag
    }

    @Test fun canonicalTagsStripProviderFlagsButPreserveRegionAndScript() {
        assertEquals("en-US",trackLanguageTag("eng_US-orig-drc"))
        assertEquals("ru",trackLanguageTag("rus.4"))
        assertEquals("pt-BR",trackLanguageTag("pt_BR"))
        assertEquals("zh-Hans",trackLanguageTag("zh-Hans"))
        assertEquals("en",trackLanguageTag("a.en"))
        assertEquals("es-419",trackLanguageTag("es-419"))
        for (invalid in listOf(null,"","und","zxx","mul","en<script>","https://example.test/ru","a.en?token")) {
            assertNull(trackLanguageTag(invalid))
        }
    }

    @Test fun captionScriptsDoNotRepeatNativeProviderNames() {
        val rows = languageOptions(CAPTIONS,listOf(
            NativeLanguageTrack("zh-Hans","中文（简体）"),
            NativeLanguageTrack("zh-Hant","中文（繁體）")))
        assertEquals(listOf("Упрощённое письмо","Традиционное письмо"),rows.drop(1).map { it.detail })
        assertEquals(listOf("zh-Hans","zh-Hant"),rows.drop(1).map { it.languageTag })
    }

    @Test fun automaticTranslationAndTranscriptionRemainDistinct() {
        val options = languageOptions(CAPTIONS,listOf(
            NativeLanguageTrack("a.en","English"),
            NativeLanguageTrack("en","English (auto-translated)"),
            NativeLanguageTrack("eng","English",selected=true),
            NativeLanguageTrack("en","English WebVTT")))
        assertEquals(listOf("Автоматические","Автоперевод",""),options.drop(1).map { it.detail })
        assertTrue(options.single { it.active }.detail.isEmpty())
        assertTrue(options.first().off)
        assertFalse(options.first().active)
        assertTrue(options.drop(1).none { it.off })
    }

    @Test fun audioVariantsAndLabelOnlySourcesAreIdentified() {
        val rows = languageOptions(AUDIO,listOf(
            NativeLanguageTrack("en-US-orig-drc","English",channels=2),
            NativeLanguageTrack("und","Russian (auto-dubbed)",channels=2),
            NativeLanguageTrack("ru","Русский",roles=C.ROLE_FLAG_DESCRIBES_VIDEO),
            NativeLanguageTrack("ru","Русский",roles=C.ROLE_FLAG_COMMENTARY)))
        assertEquals("США · Оригинал · Ровная громкость · Стерео",rows.first().detail)
        assertEquals("Русский",rows[1].label)
        assertEquals("ru",rows[1].languageTag)
        assertEquals("Автодубляж · Стерео",rows[1].detail)
        assertEquals("Тифлокомментарий",rows[2].detail)
        assertEquals("Комментарий",rows[3].detail)
    }

    @Test fun firstUseHasNoOverrideAndExplicitChoicesArePerProfileAndPerType() {
        val values = mutableMapOf<String,String>()
        val memory = storage(values)
        assertEquals(TrackDefaults(null,null,false),memory.defaults())
        val english = NativeOption("Voice · metadata",false,languageTag="en-US-orig")
        val choices = languageOptions(CAPTIONS,listOf(NativeLanguageTrack("ru")))
        memory.rememberChoice(AUDIO,english)
        memory.rememberChoice(CAPTIONS,choices.last())
        assertEquals(TrackDefaults("en-US","ru",false),storage(values).defaults())
        assertEquals(setOf("ru","en-US"),values.values.toSet())
        assertEquals(TrackDefaults(null,null,false),storage(mutableMapOf()).defaults())
        memory.rememberChoice(CAPTIONS,choices.first())
        assertEquals(TrackDefaults("en-US",null,true),storage(values).defaults())
        memory.rememberChoice(CAPTIONS,choices.last())
        assertEquals(TrackDefaults("en-US","ru",false),storage(values).defaults())
    }

    @Test fun unavailableOrUnknownLanguagesDoNotOverwritePreference() {
        val values = mutableMapOf<String,String>()
        val memory = storage(values)
        memory.rememberChoice(CAPTIONS,NativeOption("Русский",false,languageTag="ru"))
        val unavailable = languageOptions(CAPTIONS,emptyList())
        val unknown = languageOptions(CAPTIONS,listOf(NativeLanguageTrack("und","https://invalid.test/private")))
        assertTrue(unavailable.isEmpty())
        assertFalse(unknown.last().off)
        assertNull(unknown.last().languageTag)
        assertFalse(unknown.last().description.contains("private"))
        memory.rememberChoice(CAPTIONS,unknown.last())
        assertEquals(TrackDefaults(null,"ru",false),storage(values).defaults())
    }

    @Test fun failureRestoresOnlyLastChoiceAndPreservesConcurrentChange() {
        val values = mutableMapOf<String,String>()
        val memory = storage(values)
        val other = storage(values)
        val ru = NativeOption("Русский",false,languageTag="ru")
        val en = NativeOption("Английский",false,languageTag="en")
        memory.rememberChoice(AUDIO,ru)
        memory.rollback()
        assertTrue(values.isEmpty())
        memory.rememberChoice(AUDIO,ru)
        memory.rememberChoice(AUDIO,en)
        memory.rollback()
        assertEquals("ru",memory.defaults().audio)
        memory.rememberChoice(CAPTIONS,ru)
        other.rememberChoice(CAPTIONS,en)
        memory.rollback()
        assertEquals("en",memory.defaults().captions)
        memory.rememberChoice(AUDIO,en)
        memory.rememberChoice(QUALITY,NativeOption("720p",false))
        memory.rollback()
        assertEquals(TrackDefaults("en","en",false),memory.defaults())
    }

    @Test fun scrollingKeepsEveryFocusedRowInBoundsIncludingAtLargeTextSizes() {
        for(count in listOf(6,7,8)) {
            for(size in listOf(1,5,7,8,35,142)) {
                for(focus in 0 until size) {
                    val range = visibleTrackRange(size,focus,count)
                    assertTrue(focus in range)
                    assertTrue(range.first >= 0 && range.last < size)
                    assertEquals(minOf(count,size),range.count())
                }
            }
        }
        assertEquals(0..6,visibleTrackRange(50,-1,7))
        assertEquals(43..49,visibleTrackRange(50,99,7))
        assertTrue(visibleTrackRange(0,0,7).isEmpty())
    }
}
