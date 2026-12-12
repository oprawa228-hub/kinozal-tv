package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test

class RecommendationsTest {
    private fun video(author: String, n: Int, title: String = "Видео $n") =
        Film("$author-$n",title,author,channelId=author,published=n.toLong())
    private val last = video("history",8,"Ночная прогулка по Токио")
    private val same = video("travel",7,"Токио весной")
    private val other = video("cars",9,"Машины будущего")
    private val pin = video("pinned",5,"Выпуск студии")
    private fun rank(
        items: List<Film>, history: List<Film> = emptyList(), saved: List<Film> = emptyList(),
        pins: List<Film> = emptyList(), subscriptions: List<Film> = emptyList(),
        hidden: Set<String> = emptySet(), excluded: Set<String> = emptySet(), lead: String? = null
    ) = recommendations(items, history, saved, pins, subscriptions, excluded, hidden, lead)

    @Test fun historyThenDiscoveryThenLatestPin() {
        val older = video("pinned",3)
        val rows = rank(listOf(other,pin,older,same,last), listOf(last), pins=listOf(pin.channel()!!))
        assertEquals(listOf(same,other,pin),rows.take(3).map { it.video })
        assertTrue(rows[0].reason.contains("Токио"))
        assertEquals(last, rows.last().video)
    }

    @Test fun oldWatchesStayBehindUnwatchedEvenWhenFewAuthorsAreAvailable() {
        val once = video("x",14)
        val fresh = (1..5).map { video("x",it) }
        val items = rank(listOf(once)+fresh,history=listOf(once))
        assertEquals(once,items.last().video)
        assertEquals(6,items.distinctBy { it.video.key }.size)
    }

    @Test fun feedFilteringIsLocalAndDeduplicated() {
        val input = listOf(other,same,pin,pin,last,last.copy(short=true),iceland,other.copy(id="s",short=true))
        val rows = rank(input, hidden=setOf(other.key),excluded=setOf(same.channelId),lead=last.key)
        assertEquals(listOf(pin),rows.map { it.video })
        assertEquals(8,input.size)
    }

    @Test fun emptyGuestAndSingleItemHaveNoManufacturedData() {
        assertTrue(rank(emptyList()).isEmpty())
        assertEquals(other,rank(listOf(other)).single().video)
        assertTrue(rank(listOf(pin),excluded=setOf("pinned")).isEmpty())
    }

    @Test fun savedTopicOrClearedHistoryChangesReason() {
        val items = listOf(other,same)
        assertEquals(same,rank(items,saved=listOf(last)).first().video)
        assertEquals(other,rank(items).first().video)
    }

    @Test fun subscriptionsAndVariety() {
        val sub = video("f",2)
        val all = listOf(video("a",9),video("a",8),sub,video("b",7),video("b",6))
        val ranked = rank(all,subscriptions=listOf(sub.channel()!!))
        assertEquals(sub,ranked.first().video)
        assertTrue(ranked.zipWithNext().none { it.first.video.author == it.second.video.author })
    }

    @Test fun refreshOnlyAppendsWhileBrowsing() {
        val start = rank(listOf(pin,other))
        val update = rank(listOf(same,other),listOf(last))
        assertEquals(start.map { it.video } + same,mergeRecommendations(start,update,true).map { it.video })
        assertEquals(update,mergeRecommendations(start,update,false))
    }


}
