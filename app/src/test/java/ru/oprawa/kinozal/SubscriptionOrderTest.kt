package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class SubscriptionOrderTest {
    private val now = LocalDateTime.of(2026, 12, 12, 16, 0).atZone(ZoneId.systemDefault())
        .toInstant().toEpochMilli()
    private fun film(id: String, text: String = "", published: Long = 0L) =
        Film(id, id, "", publishedText = text, published = published)
    private fun sorted(vararg films: Film) = chronologicalSubscriptions(films.toList(), now).map { it.id }

    @Test fun epochMillisecondsAndRelativeCardsShareOneTimeline() {
        assertEquals(listOf("just", "atom", "minutes", "hour", "hours", "old"), sorted(
            film("hours", "Трансляция закончилась 2\u00a0ч. назад"),
            film("hour", "час назад"), film("minutes", "Премьера состоялась 15\u202fминут назад"),
            film("old", "Только что", now - 86_400_000),
            film("atom", published = now - 5 * 60_000), film("just", "только что")
        ))
    }

    @Test fun mixedLanguagesAndEqualAgesKeepTheFeedOrder() {
        assertEquals(listOf("seconds", "minutes", "en", "ru", "de", "week", "month", "years"), sorted(
            film("month", "2 months ago"), film("en", "Streamed live an hour ago"),
            film("ru", "1 ч назад"), film("week", "неделю назад"), film("years", "2 года назад"),
            film("minutes", "7 MIN. AGO"), film("de", "2 дн. назад"), film("seconds", "секунду назад")
        ))
    }

    @Test fun localizedDatesAndMixedLabelsRespectCalendarDate() {
        assertEquals(listOf("instant", "today", "yesterday", "en", "numeric", "iso", "ru", "old"), sorted(
            film("ru", "Премьера состоялась 3 сент. 2026 г."),
            film("today", "12 декабря 2026 г."), film("yesterday", "Вчера"),
            film("en", "Premiered on Dec 10, 2026"), film("iso", "2026-10-28"),
            film("numeric", "02.12.2026"), film("old", "31 December 2025 (1 minute ago)"),
            film("instant", "12 дек. 2026 г. (2 часа назад)")
        ))
    }

    @Test fun timestampOffsetIsNotDiscarded() {
        val utc = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli()
        assertEquals(listOf("after", "tie", "utc", "before"), sorted(
            film("tie", "2026-12-01T13:00:00+03:00"), film("utc", published = utc),
            film("before", published = utc - 1), film("after", published = utc + 1)
        ))
    }

    @Test fun relativeMonthsUseCalendarAndRespectEndOfMonth() {
        val time = LocalDateTime.of(2024, 3, 31, 16, 0).atZone(ZoneId.systemDefault())
        val month = time.minusMonths(1).toInstant().toEpochMilli()
        val ordered = chronologicalSubscriptions(listOf(
            film("earlier", published = month - 1), film("month", "месяц назад"),
            film("later", published = month + 1), film("same", "a month ago")
        ), time.toInstant().toEpochMilli())
        assertEquals(listOf("later", "month", "same", "earlier"), ordered.map { it.id })
    }

    @Test fun missingOrMalformedDatesStayLastInOriginalOrder() {
        val input = listOf(film("unknown"), film("bad", "31 февраля 2026 г."), film("good", "3 weeks ago"),
            film("views", "2,3 тыс. просмотров"), film("large", "9".repeat(300) + " hours ago"))
        val ordered = chronologicalSubscriptions(input, now)
        assertEquals(listOf("good", "unknown", "bad", "views", "large"), ordered.map { it.id })
        assertSame(input.first(), ordered[1])
        assertTrue(chronologicalSubscriptions(emptyList(), now).isEmpty())
    }

    @Test fun metadataRecognitionDoesNotTreatStatisticsOrDurationsAsDates() {
        listOf("час назад", "2 ч. назад", "5 мин. назад", "2 мес. назад", "7 лет назад",
            "3 дек. 2026 г.", "2 hrs ago", "2 hours ago", "Just now", "Yesterday", "May 10, 2025")
            .forEach { assertTrue(it, subscriptionDateLabel(it)) }
        listOf("2 минуты", "12:24", "10k views", "20 тыс. подписчиков", "Live now", "1.5 hours ago")
            .forEach { assertFalse(it, subscriptionDateLabel(it)) }
    }
}
