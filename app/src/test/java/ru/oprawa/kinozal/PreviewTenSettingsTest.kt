package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.Setting.*
import java.io.IOException

class PreviewTenSettingsTest {
    @Test fun everySettingHasOneHomeAndEachGroupKeepsItsOwnCursor() {
        val entries = SettingsGroup.entries.flatMap { it.rows.asList() }
        assertEquals(Setting.entries.toSet(),entries.toSet())
        assertEquals(entries.distinct(),entries)
        val menu = SettingsPlace(player = false)
        assertEquals(SettingsGroup.HOME,menu.group)
        assertFalse(menu.inside)
        val player = SettingsPlace(player = true)
        assertTrue(player.inside)
        assertEquals(SettingsGroup.PLAYER,player.group)
        assertEquals(BUTTONS,player.item)
        player.cursors[SettingsGroup.PLAYER] = SUBTITLES
        player.group = SettingsGroup.LIVE
        assertEquals(CHAT,player.item)
        player.cursors[SettingsGroup.LIVE] = CHAT_WIDTH
        player.group = SettingsGroup.PLAYER
        assertEquals(SUBTITLES,player.item)
        assertTrue(menu.cursors.isEmpty())
    }

    @Test fun eightRowWindowKeepsFocusVisibleEvenForAnExtraLanguageOrRemovedRows() {
        for (count in 1..36) {
            for (at in 0 until count) {
                val first = settingWindow(at,count)
                assertTrue(first in 0..(count-8).coerceAtLeast(0))
                assertTrue(at in first until first+8)
            }
        }
        assertEquals(0,settingWindow(5,12))
        assertEquals(1,settingWindow(6,12))
        assertEquals(2,settingWindow(10,10))
        assertEquals(0,settingWindow(-1,0))
    }

    @Test fun switchesHaveIndependentKeysAndNoSecondPicker() {
        val toggles = Setting.entries.filter { it.toggle != null }
        assertEquals(toggles.size,toggles.map { it.toggle }.distinct().size)
        assertTrue(toggles.all { it.options().isEmpty() })
        assertEquals("motion",MOTION.toggle)
        assertTrue(MOTION.default)
        assertFalse(CHAT.default)
        assertFalse(READ_PAUSE.default)
        assertFalse(MARKS.default)
        assertFalse(HINT.default)
        assertEquals(SAVE_KEY,SAVE_SEARCH.toggle)
    }

    @Test fun resolutionAndTimerWritePhysicalValuesWhileSizeAndRowPickersWriteIndices() {
        fun expect(setting: Setting, key: String, values: List<Any>) {
            assertEquals(values.map { key to it },setting.options().indices.map { setting.choice(it,null) })
        }
        expect(QUALITY,"qualityCap",listOf(0,360,480,720,1080,1440,2160))
        expect(TIMEOUT,"timeout",listOf(1,3,5,10,0))
        expect(CHAT_SIZE,"chatSize",listOf(0,1,2))
        expect(CAPTION_SIZE,"captionSize",listOf(0,1,2))
        expect(READ_SIZE,"readingSize",listOf(0,1,2))
        expect(PREFETCH,"prefetchRows",listOf(0,1,2))
        expect(CHAT_WIDTH,"chatWidth",listOf(0,1,2))
        expect(CHAT_SIDE,"chatLeft",listOf(true,false))
        expect(RANK,"rankComments",listOf(false,true))
        expect(REPEAT,"shortRepeat",listOf(false,true))
        expect(SKIP,"skip",SkipMode.entries.map { it.ordinal })
        assertEquals("Никогда",TIMEOUT.options().last())
        assertEquals("Авто",QUALITY.options().first())
    }

    @Test fun ordinarySpeedAndShortsHoldWriteDifferentIndicesAndDriveDifferentPlayheads() {
        for ((item,options,key) in listOf(Triple(SPEED,speedOptions,"defaultSpeed"),
            Triple(BOOST,boostOptions,"shortBoost"))) {
            assertEquals(options.map(::speedLabel),item.options())
            for (i in options.indices) {
                assertEquals(key to i,item.choice(i,null))
                assertEquals(options[i] / 10f,previewPlayhead(1000,options[i]),.00001f)
            }
        }
        assertEquals("1×",SPEED.options()[2])
        assertEquals("2×",BOOST.options()[2])
        assertEquals("1,25×",SPEED.options()[3])
        assertEquals(.5f,previewPlayhead(2500,2f),0f)
        assertEquals(0f,previewPlayhead(5000,2f),0f)
    }

    @Test fun soundAndCaptionsRoundTripThroughTheActualPlayerPreferences() {
        val saved = mutableMapOf<String,String>()
        val tracks = TrackPreferences({ saved[it] },{ _,_ -> fail("Reading defaults must not write them") })
        fun select(setting: Setting, name: String) {
            val current = saved[if (setting == SOUND) AUDIO_TAG else TEXT_TAG]
            val index = setting.options(current).indexOf(name)
            assertTrue(index >= 0)
            val (key,value) = requireNotNull(setting.choice(index,current))
            if (value == null) saved.remove(key) else saved[key] = value as String
        }
        assertFalse("Выкл." in SOUND.options())
        select(SOUND,"Английский")
        select(SUBTITLES,"Русский")
        assertEquals(TrackDefaults("en","ru",false),tracks.defaults())
        select(SUBTITLES,"Выкл.")
        assertEquals(TrackDefaults("en",null,true),tracks.defaults())
        select(SOUND,"Авто")
        assertEquals("ru",tracks.defaults().preferredAudio)
        assertTrue(tracks.defaults().captionsOff)
        select(SUBTITLES,"Авто")
        assertEquals(TrackDefaults(null,null,false),tracks.defaults())
        assertTrue(saved.isEmpty())
    }

    @Test fun languageChosenInThePlayerSurvivesReopeningAndDoesNotDuplicateCommonTags() {
        for (captions in listOf(false,true)) {
            val item = if (captions) SUBTITLES else SOUND
            val key = if (captions) TEXT_TAG else AUDIO_TAG
            val choices = languageChoices(captions,"pt_BR")
            val extra = choices.single { it.tag == "pt-BR" }
            val index = item.options("pt_BR").indexOf(extra.name)
            assertEquals(key to "pt-BR",item.choice(index,"pt_BR"))
            assertEquals(1,languageChoices(captions,"rus").count { it.tag == "ru" })
            assertEquals(item.options(),item.options("und"))
            assertEquals(item.options(),item.options(TEXT_OFF))
        }
    }

    @Test fun cancelNeverDeletesHistoryOrEnablesAnotherSearchProvider() {
        for (item in listOf(CLEAR_VIEWS,CLEAR_SEARCH,INDEX)) {
            assertEquals("Отмена",item.options().first())
            assertNull(item.choice(0,null))
        }
        assertEquals(HISTORY_KEY to null,CLEAR_SEARCH.choice(1,null))
        assertEquals("wikimediaIndex" to true,INDEX.choice(1,null))
    }

    @Test fun failedCommitRestoresOldAndAbsentKeysWithoutLosingAConcurrentPlaybackUpdate() {
        for (throws in listOf(false,true)) {
            val before = mapOf<String,Any>("timeout" to 3,"pos/video" to 1000L,HISTORY_KEY to "saved")
            val state = before.toMutableMap()
            val changes = mapOf("timeout" to 10,"chatLeft" to true,HISTORY_KEY to null)
            fun apply(values: Map<String,Any?>) {
                values.forEach { (key,value) ->
                    if (value == null) state.remove(key) else state[key] = value
                }
            }
            var restores = 0
            val success = commitChecked(changes,before,{
                apply(it)
                state["pos/video"] = 9000L
                if (throws) throw IOException()
                false
            },{
                restores++
                assertEquals(changes.keys,it.keys)
                apply(it)
            })
            assertFalse(success)
            assertEquals(1,restores)
            assertEquals(before + ("pos/video" to 9000L),state)
        }
    }

    @Test fun successfulSaveNeverRestoresThePreviousValue() {
        val requested = mapOf("timeout" to 0)
        var commits = 0
        assertTrue(commitChecked(requested,mapOf("timeout" to 3),{
            commits++
            assertEquals(requested,it)
            true
        },{ fail("Rollback after a successful write") }))
        assertEquals(1,commits)
    }

    @Test fun normalBufferLeavesMedia3InChargeAndOtherProfilesHaveSafeThresholds() {
        assertEquals(listOf("Экономный","Обычный","Увеличенный"),BUFFER.options())
        for (i in BUFFER.options().indices) assertEquals("bufferMode" to i,BUFFER.choice(i,null))
        for (mode in listOf(-1,1,3)) assertNull(streamingBuffer(mode))
        val fast = requireNotNull(streamingBuffer(0))
        val long = requireNotNull(streamingBuffer(2))
        assertEquals(20_000,fast.window)
        assertEquals(75_000,long.window)
        assertTrue(fast.start < long.start && fast.restart < long.restart)
        for (plan in listOf(fast,long)) {
            assertTrue(plan.start > 0 && plan.start <= plan.restart && plan.restart < plan.window)
        }
    }

    @Test fun panelCountsWholeSecondsHidesAtTheChosenTimeAndRepeatsOnlyAfterThePause() {
        for (seconds in timeouts.filter { it > 0 }) {
            val deadline = seconds * 1000L
            val start = PreviewTime(0,true,seconds)
            assertEquals(start,panelFrame(0,seconds,true))
            assertEquals(seconds,panelFrame(999,seconds,true).remaining)
            assertEquals(seconds-1,panelFrame(1000,seconds,true).remaining)
            assertEquals(PreviewTime(deadline-1,true,1),panelFrame(deadline-1,seconds,true))
            assertEquals(PreviewTime(deadline,false,0),panelFrame(deadline,seconds,true))
            assertFalse(panelFrame(deadline+2099,seconds,true).showPanel)
            assertEquals(start,panelFrame(deadline+2100,seconds,true))
            assertEquals(PreviewTime(deadline,false,0),panelFrame(10,seconds,false))
        }
        assertEquals(PreviewTime(60_000,true,0),panelFrame(60_000,0,true))
        assertEquals(PreviewTime(0,true,0),panelFrame(60_000,0,false))
    }

    @Test fun shortsFillTheTrackBeforeSlidingAndCycleThroughThreeScenes() {
        val start = ShortsFrame(0,1,0f,0f)
        assertEquals(start,shortsFrame(0,false,true))
        assertTrue(shortsFrame(3499,false,true).progress < 1f)
        assertEquals(ShortsFrame(0,1,1f,0f),shortsFrame(3500,false,true))
        assertEquals(0f,shortsFrame(3540,false,true).slide,0f)
        assertEquals(.5f,shortsFrame(3770,false,true).slide,0f)
        assertTrue(shortsFrame(3999,false,true).slide > .99f)
        assertEquals(ShortsFrame(1,2,0f,0f),shortsFrame(4000,false,true))
        assertEquals(ShortsFrame(2,0,0f,0f),shortsFrame(8000,false,true))
        assertEquals(start,shortsFrame(12_000,false,true))
    }

    @Test fun repeatingShortsRestartTheSameFrameAndStaticPreviewsNeverSlide() {
        assertEquals(ShortsFrame(0,0,1f,0f),shortsFrame(3999,true,true))
        assertEquals(ShortsFrame(0,0,0f,0f),shortsFrame(4000,true,true))
        for (elapsed in listOf(0L,3770L,4000L,12_000L)) {
            assertEquals(ShortsFrame(0,0,1f,0f),shortsFrame(elapsed,true,false))
            assertEquals(ShortsFrame(1,2,1f,0f),shortsFrame(elapsed,false,false))
        }
    }

    @Test fun automaticSponsorPreviewSkipsExactlyOnceAndShowsUndoTemporarily() {
        fun frame(time: Long) = integrationFrame(time,SkipMode.AUTO,true)
        assertEquals(IntegrationFrame(2299,false),frame(2299))
        assertEquals(IntegrationFrame(5400,true),frame(2300))
        assertEquals(IntegrationFrame(8199,true),frame(5099))
        assertEquals(IntegrationFrame(8200,false),frame(5100))
        assertEquals(IntegrationFrame(10499,false),frame(7399))
        assertEquals(IntegrationFrame(0,false),frame(7400))
        assertEquals(IntegrationFrame(6100,true),integrationFrame(0,SkipMode.AUTO,false))
    }

    @Test fun sponsorPromptAndDisabledModesNeverSkipAhead() {
        for (time in listOf(0L,2299L,2300L,5399L,5400L,10499L)) {
            assertEquals(IntegrationFrame(time,time in 2300L..5399L),integrationFrame(time,SkipMode.ASK,true))
            assertEquals(IntegrationFrame(time,false),integrationFrame(time,SkipMode.OFF,true))
        }
        for (mode in listOf(SkipMode.ASK,SkipMode.OFF)) {
            assertEquals(IntegrationFrame(0,false),integrationFrame(10500,mode,true))
            assertEquals(IntegrationFrame(3000,mode == SkipMode.ASK),integrationFrame(8000,mode,false))
        }
    }
}
