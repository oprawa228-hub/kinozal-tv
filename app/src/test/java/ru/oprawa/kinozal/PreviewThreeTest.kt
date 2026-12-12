package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class PreviewThreeTest {
    @Test fun sponsorStatusDistinguishesOptOutUnavailableAndNoMarks() {
        assertEquals("SponsorBlock · Выкл.", sponsorLabel(SkipMode.OFF, false, null))
        assertEquals("SponsorBlock · Поиск меток…", sponsorLabel(SkipMode.AUTO, false, null))
        assertEquals("SponsorBlock · Нет связи", sponsorLabel(SkipMode.AUTO,false, Lookup("id",failed=true)))
        assertEquals("SponsorBlock · Нет меток", sponsorLabel(SkipMode.AUTO,false, Lookup("id")))
        val result = Lookup("id",listOf(Segment(1,2),Segment(5,6)))
        assertEquals("SponsorBlock · 2 метки · Только метки", sponsorLabel(SkipMode.OFF,true,result))
        assertEquals("SponsorBlock · 2 метки · Спрашивать", sponsorLabel(SkipMode.ASK,false,result))
        assertEquals("SponsorBlock · 2 метки · Авто", sponsorLabel(SkipMode.AUTO,false,result))
    }

    @Test fun importIsReachableWithAndWithoutChannels() {
        assertEquals(listOf(IMPORT_ROW,"+"),subscriptionRows(emptyList(),0))
        val one = nasa.channel()!!
        assertEquals(listOf(IMPORT_ROW,"",one.id,"+"),subscriptionRows(listOf(one),FEED_BATCH))
        val many = (0..FEED_BATCH).map { one.copy(id="owner-$it") }
        val rows = subscriptionRows(many,FEED_BATCH)
        assertEquals(MORE_ROW,rows[2])
        assertEquals("+",rows.last())
        assertFalse(subscriptionRows(many,many.size).contains(MORE_ROW))
    }
}
