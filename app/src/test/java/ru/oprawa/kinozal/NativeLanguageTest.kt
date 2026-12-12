package ru.oprawa.kinozal

import androidx.media3.common.C
import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.NativeAction.AUDIO
import ru.oprawa.kinozal.NativeAction.CAPTIONS

class NativeLanguageTest {
    @Test fun russianAndEnglishRemainNearOffInLargeLists() {
        val tracks = listOf("fr","de","pl","en","pt","it","ru").map { NativeLanguageTrack(it) }
        assertEquals(listOf("Выкл.","Русский","Английский"),languageOptions(CAPTIONS,tracks).take(3).map { it.label })
        assertEquals(listOf("Русский","Английский"),languageOptions(AUDIO,tracks).take(2).map { it.label })
    }
    @Test fun activeRenditionWinsAndFormatOnlyDuplicatesAreHidden() {
        val audio = listOf(
            NativeLanguageTrack("en","English AAC 128 kbps",channels = 2,bitrate = 128000),
            NativeLanguageTrack("en","English OPUS",channels = 2,selected = true,bitrate = 96000),
            NativeLanguageTrack("ru","Русский",channels = 2)
        )
        val options = languageOptions(AUDIO,audio)
        assertEquals(listOf("Английский","Русский"), options.map { it.label })
        assertEquals("Английский · Стерео",options.single { it.active }.description)
        assertEquals("Английский",options.single { it.active }.compact)
        assertTrue(languageOptions(AUDIO,audio.take(2)).isEmpty())
    }

    @Test fun providerLabelsAndDifferentAudioRolesRemainDistinguishable() {
        val audio = listOf(
            NativeLanguageTrack("en","English (Original)",channels = 2),
            NativeLanguageTrack("en","English (Original)",channels = 6),
            NativeLanguageTrack("en","English",roles = C.ROLE_FLAG_DESCRIBES_VIDEO),
            NativeLanguageTrack("ru","Студия Север",roles = C.ROLE_FLAG_DUB),
            NativeLanguageTrack("ru","Студия Восток",roles = C.ROLE_FLAG_DUB)
        )
        val choices = languageOptions(AUDIO,audio)
        assertEquals(5,choices.size)
        assertEquals("Английский · Оригинал · Стерео",choices[0].description)
        assertEquals("Английский · Оригинал · 5.1",choices[1].description)
        assertEquals("Тифлокомментарий",choices[2].detail)
        assertEquals("Дубляж · Студия Север",choices[3].detail)
    }

    @Test fun regionalLanguagesRemainDistinctAndTagCanSupplyTheLabel() {
        val options = languageOptions(CAPTIONS,listOf(
            NativeLanguageTrack("pt-BR","Português"),
            NativeLanguageTrack("pt-PT","Portuguese"),
            NativeLanguageTrack("und","ru-RU")
        ))
        assertEquals(4,options.size)
        assertEquals("Португальский",options[1].label)
        assertEquals("Бразилия",options[1].detail)
        assertNotEquals(options[1].detail,options[2].detail)
        assertEquals("Русский",options[3].label)
    }

    @Test fun captionOffIsExplicitAndFollowsActualSelection() {
        val en = NativeLanguageTrack("en","English")
        val off = languageOptions(CAPTIONS,listOf(en))
        assertEquals("Выкл.",off.single { it.active }.label)
        val on = languageOptions(CAPTIONS,listOf(en,en.copy(label = "English WebVTT", selected = true)))
        assertEquals(2,on.size)
        assertEquals("Английский",on.single { it.active }.label)
        assertFalse(on.first().active)
    }

    @Test fun forcedAndAutomaticAndAccessibleCaptionsAreNotCombined() {
        val choices = languageOptions(CAPTIONS,listOf(
            NativeLanguageTrack("en","English (auto-generated)"),
            NativeLanguageTrack("en","English",flags = C.SELECTION_FLAG_FORCED),
            NativeLanguageTrack("en","English (SDH)"),
            NativeLanguageTrack("en","English")
        ))
        assertEquals(listOf("Автоматические","Принудительные","Для слабослышащих",""),
            choices.drop(1).map { it.detail })
    }

    @Test fun directSourceWithoutChoicesGetsNoDeadAction() {
        assertTrue(languageOptions(CAPTIONS,emptyList()).isEmpty())
        assertTrue(languageOptions(AUDIO,listOf(NativeLanguageTrack(selected = true))).isEmpty())
        val choices = languageOptions(CAPTIONS,listOf(NativeLanguageTrack("und","https://example.org/track")))
        assertEquals("Субтитры",choices.last().label)
        assertTrue(choices.none { "https" in it.description })
    }

    @Test fun languageMetadataDoesNotTurnProviderVariantsIntoLanguageNames() {
        val audio = languageOptions(AUDIO,listOf(
            NativeLanguageTrack("en-orig","English"),
            NativeLanguageTrack("en-drc","English"),
            NativeLanguageTrack("ru.4","Русский")
        ))
        assertEquals(listOf("Английский","Английский","Русский"),audio.map { it.label })
        assertEquals(listOf("Оригинал","Ровная громкость",""),audio.map { it.detail })
    }

    @Test fun normalAndFractionalSpeedsKeepTheirOriginalNotation() {
        assertEquals("1×",speedLabel(1f))
        assertEquals("1,25×",speedLabel(1.25f))
    }
}
