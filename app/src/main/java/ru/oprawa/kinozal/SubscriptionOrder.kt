package ru.oprawa.kinozal

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

private val intervals = buildMap<String, ChronoUnit> {
    fun names(unit: ChronoUnit, names: String) = names.split(' ').forEach { put(it, unit) }
    names(ChronoUnit.SECONDS, "с сек секунду секунда секунды секунд s sec secs second seconds")
    names(ChronoUnit.MINUTES, "м мин минуту минута минуты минут m min mins minute minutes")
    names(ChronoUnit.HOURS, "ч час часа часов h hr hrs hour hours")
    names(ChronoUnit.DAYS, "д дн день дня дней сутки суток d day days")
    names(ChronoUnit.WEEKS, "нед неделю неделя недели недель w wk wks week weeks")
    names(ChronoUnit.MONTHS, "мес месяц месяца месяцев mo mos month months")
    names(ChronoUnit.YEARS, "г год года лет y yr yrs year years")
}

private val singular = setOf("секунду", "минуту", "час", "день", "неделю", "месяц", "год",
    "second", "minute", "hour", "day", "week", "month", "year")

private val months = buildMap<String, Int> {
    listOf(
        "янв января january jan", "фев февр февраля february feb", "мар марта march mar",
        "апр апреля april apr", "май мая may", "июн июня june jun",
        "июл июля july jul", "авг августа august aug", "сен сент сентября september sep sept",
        "окт октября october oct", "ноя нояб ноября november nov", "дек декабря december dec"
    ).forEachIndexed { index, names -> names.split(' ').forEach { put(it, index + 1) } }
}

private val space = Regex("""[\s\u00a0\u202f]+""")
private val elapsed = Regex("""(?:^|[ (•·:])(?:(\d{1,8}|an?) *)?(\p{L}{1,12})\.? (?:назад|ago)(?=$|[ .,;)•·])""")
private val isoDate = Regex("""\b(\d{4})-(\d\d)-(\d\d)(t\d\d:\d\d(?::\d\d(?:\.\d{1,9})?)?(?:z|[+-]\d\d:\d\d))?\b""")
private val dottedDate = Regex("""\b(\d{1,2})\.(\d{1,2})\.(\d{4})\b""")
private val dayFirst = Regex("""\b(\d{1,2}) (\p{L}{3,9})\.?,? (\d{4})\b""")
private val monthFirst = Regex("""\b(\p{L}{3,9})\.? (\d{1,2}),? (\d{4})\b""")

private fun calendarDate(text: String): LocalDate? {
    dottedDate.find(text)?.destructured?.let { (day, month, year) ->
        return LocalDate.of(year.toInt(), month.toInt(), day.toInt())
    }
    dayFirst.find(text)?.destructured?.let { (day, month, year) ->
        months[month]?.let { return LocalDate.of(year.toInt(), it, day.toInt()) }
    }
    monthFirst.find(text)?.destructured?.let { (month, day, year) ->
        months[month]?.let { return LocalDate.of(year.toInt(), it, day.toInt()) }
    }
    return null
}

private fun relativeDate(text: String, now: ZonedDateTime): ZonedDateTime? {
    when (text) {
        "сейчас", "только что", "just now", "now" -> return now
        "сегодня", "today" -> return now.toLocalDate().atStartOfDay(now.zone)
        "вчера", "yesterday" -> return now.toLocalDate().minusDays(1).atStartOfDay(now.zone)
    }
    val (count, name) = elapsed.find(text)?.destructured ?: return null
    val unit = intervals[name] ?: return null
    val number = count.toLongOrNull() ?: if (name in singular) 1L else return null
    return now.minus(number, unit)
}

private fun labelTime(label: String, now: ZonedDateTime): Long? {
    if (label.length > 256 || label.isBlank()) return null
    val text = label.lowercase(Locale.ROOT).replace(space, " ").trim()
    return try {
        val iso = if ('-' in text) isoDate.find(text) else null
        if (iso != null && iso.groupValues[4].isNotEmpty()) {
            return OffsetDateTime.parse(iso.value.uppercase(Locale.ROOT)).toInstant().toEpochMilli()
        }
        val date = if (iso != null) LocalDate.parse(iso.value) else calendarDate(text)
        val relative = relativeDate(text, now)
        // A combined label can refine the time within a day, but cannot override its date.
        val stamp = if (date != null && date != relative?.toLocalDate()) date.atStartOfDay(now.zone) else relative
        stamp?.toInstant()?.toEpochMilli()
    } catch (_: DateTimeException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}

// The extractor may supply a rounded date for "1 year ago". Don't turn it into a
// fictitious day of the month. Compact English durations also fit TV metadata rows.
internal fun relativeUploadLabel(text: String): String {
    val label = text.lowercase(Locale.ROOT).replace(space," ").trim()
    val parts = elapsed.find(label)?.destructured ?: return text
    val (count,name) = parts
    val amount = count.toLongOrNull() ?: if(name in singular) 1L else return text
    val unit = when(intervals[name]) {
        ChronoUnit.SECONDS -> "сек."
        ChronoUnit.MINUTES -> "мин."
        ChronoUnit.HOURS -> "ч."
        ChronoUnit.DAYS -> "дн."
        ChronoUnit.WEEKS -> "нед."
        ChronoUnit.MONTHS -> "мес."
        ChronoUnit.YEARS -> when {
            amount % 100 in 11..14 -> "лет"
            amount % 10 == 1L -> "год"
            amount % 10 in 2..4 -> "года"
            else -> "лет"
        }
        else -> return text
    }
    return "$amount $unit назад"
}

internal fun subscriptionDateLabel(text: String): Boolean = labelTime(text, ZonedDateTime.now()) != null

internal fun chronologicalSubscriptions(items: List<Film>, now: Long = System.currentTimeMillis()): List<Film> {
    val reference = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
    // Atom and the extractor use epoch milliseconds. Parse at most once per card.
    // Stable descending sort leaves equal ages in feed order and unknown dates last.
    return items.map { film ->
        (film.published.takeIf { it > 0L } ?: labelTime(film.publishedText, reference)) to film
    }.sortedByDescending { it.first }.map { it.second }
}
