package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HomeShelvesTest {
    @Test fun continuationDoesNotMoveExistingVideosIntoANewTopic() {
        val first = listOf(video(0),video(1,"История Византии"),video(2),nasa.copy(live=false))
        val head = accountHomeShelves(null,first,emptyMap(),first[0].key)
        val added = listOf(video(1),video(3,"История кино"),video(4,"История права"),video(5))
        val after = accountHomeShelves(head,added,emptyMap(),first[0].key)
        assertSame(head.rows.first(),after.rows.first())
        assertEquals(head.rows.map { it.key },after.rows.take(head.rows.size).map { it.key })
        assertEquals(after.items.distinctBy { it.key },after.items)
        assertFalse(after.items.contains(first.first()))
        assertEquals("История",after.rows.last().title)
        assertEquals(2,after.rows.last().cards.size)
        assertEquals(after.rows.size,after.rows.distinctBy { it.key }.size)
    }

    @Test fun latePagesCannotStealFocusAndOneDownGoesExactlyOneShelf() {
        val head = accountHomeShelves(null,listOf(video(1),video(2)),emptyMap(),null)
        val pending = HomeAdvance("a",video(2).key)
        val next = accountHomeShelves(head,listOf(video(3),video(4)),emptyMap(),null)
        fun resolve(token:String?,area:Area,key:String) = pending.resolve(token,area,key,next,emptyMap())
        assertNull(pending.resolve("a",Area.WALL,video(2).key,head,emptyMap()))
        assertEquals(HomePosition(1,0),resolve("a",Area.WALL,video(2).key))
        assertNull(resolve("b",Area.WALL,video(2).key))
        assertNull(resolve("a",Area.MENU,video(2).key))
        assertNull(resolve("a",Area.WALL,video(1).key))
        assertNull(resolve(null,Area.WALL,video(2).key))
    }

    @Test fun discoveryCanImproveChannelArtWithoutReorderingOrRepeatingChannels() {
        val head = accountHomeShelves(null,listOf(nasa,beast),emptyMap(),null)
        val owner = checkNotNull(beast.channel()).copy(thumb="avatar")
        val extra = head.withExtraCards(listOf(owner,owner))
        assertEquals(head.items.map { it.key },extra.items.map { it.key })
        assertEquals(owner,extra.items.single { it.key == owner.key })
        assertSame(extra,extra.withExtraCards(listOf(owner)))
        val appended = accountHomeShelves(extra,listOf(beast.copy(id="12345678901")),emptyMap(),null)
        assertEquals(1,appended.rows.count { it.channels })
        assertEquals(owner,appended.items.single { it.key == owner.key })
    }
    private fun video(number: Int, title: String = "Видео $number") =
        Film(number.toString().padStart(11,'0'), title,"")

    @Test fun flatFeedGroupsRelatedTitlesOnlyWhenThereIsARealChoice() {
        val videos = listOf(video(1,"Сеть и данные"),video(2,"История Византии"),
            video(3,"Новые нейросети"),video(4,"Как работает ИИ"),video(5,"Древний Египет"),
            video(6,"Новый фильм"),video(7,"Railway"))
        val result = homeShelves(videos + videos.first() + video(8).copy(short=true))
        assertEquals(listOf("Для вас","История","Искусственный интеллект"), result.rows.map { it.title })
        assertEquals(listOf(videos[2],videos[3]),result.rows.last().cards)
        assertEquals(videos.size,result.items.size)
        assertEquals(videos.toSet(),result.items.toSet())
    }

    @Test fun explicitShelvesTakePriorityAndAuthorsDoNotReplaceVideos() {
        val a = nasa.copy(live=false)
        val b = beast.copy(title="История космоса")
        val owner = checkNotNull(a.channel()).copy(thumb="https://yt3.ggpht.com/test")
        val list = video(5).copy(kind=Kind.PLAYLIST)
        val result = homeShelves(listOf(a,b,owner,owner,list),mapOf(a.key to "Ваша подборка",b.key to "Ваша подборка"))
        assertEquals(listOf("Ваша подборка","Каналы","Плейлисты"),result.rows.map { it.title })
        assertEquals(listOf(a,b),result.rows.first().cards)
        assertEquals(listOf(owner,b.channel()),result.rows[1].cards)
        assertEquals(listOf(list),result.rows.last().cards)
    }

    @Test fun navigationUsesRowLengthsAndRestoresFilmAfterInsertion() {
        val cards = (1..15).map { video(it) }
        val model = homeShelves(cards)
        for(i in model.items.indices) assertEquals(i,model.index(model.position(i)))
        val first = HomePosition(0,0)
        val right = HomePosition(0,1)
        assertNull(model.move(first,Remote.UP,emptyMap()))
        assertNull(model.move(first,Remote.LEFT,emptyMap()))
        assertEquals(right,model.move(first,Remote.RIGHT,emptyMap()))
        val below = checkNotNull(model.move(right,Remote.DOWN,emptyMap()))
        assertEquals(HomePosition(1,0),below)
        assertEquals(below,model.move(below,Remote.DOWN,emptyMap()))
        val saved = mapOf("picks" to Selection(cards[3].key,2))
        assertEquals(HomePosition(0,3),model.move(below,Remote.UP,saved))
        val last = model.position(cards.lastIndex)
        assertEquals(last,model.move(last,Remote.RIGHT,saved))
        assertTrue(model.nearEnd(cards.lastIndex))
        assertFalse(model.nearEnd(0))
    }

    @Test fun accountPagesCarryOnlyTitlesForNewVideosAndDoNotMixRequests() = runBlocking {
        val first = video(1)
        val second = video(2)
        val page = nextAccountPage(null,home=true) { cursor ->
            if(cursor == null) AccountPage(listOf(first),"next",homeHeadings=mapOf(first.key to "Тема"))
            else AccountPage(listOf(first,second),homeHeadings=mapOf(first.key to "Дубль",second.key to "Автор"))
        }
        assertEquals(mapOf(first.key to "Тема",second.key to "Автор"),page.homeHeadings)
        assertTrue(nextAccountPage(null) { page }.homeHeadings.isEmpty())
        assertFalse(page.toString().contains("Автор"))
    }

    @Test fun onePrefetchBudgetCoversVerticalAndHorizontalNavigation() {
        val model = HomeShelves(listOf(
            HomeShelf("picks","Для вас",(1..12).map { video(it) }),
            HomeShelf("channels","Каналы",listOf(checkNotNull(nasa.channel()))),
            HomeShelf("games","Игры",(13..19).map { video(it) }),
            HomeShelf("space","Космос",(20..29).map { video(it) })
        ))
        val saved = mapOf("space" to Selection(video(25).key,0))
        val first = HomePosition(0,0)
        assertTrue(model.previews(first,0,saved).isEmpty())
        assertEquals(listOf(nasa.channel(),video(13),video(14)),model.previews(null,3,saved))
        assertEquals(listOf(24,25,26,5,6,7).map { video(it) },model.previews(first,6,saved))
        assertEquals(listOf(24,25,5).map { video(it) },model.previews(first,3,saved))
        assertEquals(listOf(17,18,19).map { video(it) },model.previews(HomePosition(2,0),6,saved))
    }

    @Test fun noEmptyRowsOrSyntheticChannelDestinations() {
        assertTrue(homeShelves(emptyList()).rows.isEmpty())
        val movie = video(1).copy(author="Имя",channelId="no")
        assertEquals(listOf(movie),homeShelves(listOf(movie)).items)
        assertEquals(listOf("Каналы"),homeShelves(listOf(checkNotNull(nasa.channel()))).rows.map { it.title })
    }
}
