package ru.oprawa.kinozal

import java.util.Locale

private val russianLocale = Locale.forLanguageTag("ru")
private val tagPattern = Regex("""[a-zA-Z]{2,3}(?:-[a-zA-Z]{4})?(?:-(?:[a-zA-Z]{2}|\d{3}))?""")
private val providerSuffixes = Regex("""(?i)(?:-(?:orig|original|drc|asr|dub|autodub))+$""")
private val streamIndex = Regex("""\.\d+$""")
private val isoCodes by lazy {
    val codes = mutableMapOf<String,String>()
    for (code in Locale.getISOLanguages()) {
        val iso = runCatching { Locale.forLanguageTag(code).getISO3Language() }.getOrNull()
        if (!iso.isNullOrBlank()) codes[iso] = code
    }
    // Older containers use bibliographic forms instead of the modern terminology codes.
    codes + mapOf("ger" to "de","fre" to "fr","chi" to "zh","dut" to "nl","cze" to "cs",
        "gre" to "el","rum" to "ro","wel" to "cy","per" to "fa")
}

/** Strip transport-specific markers only. Unknown tags must not become stored preferences. */
internal fun trackLanguageTag(value: String?): String? {
    val raw = value?.trim()?.takeIf { it.length in 2..56 }?.lowercase(Locale.ROOT) ?: return null
    val tag = raw.removePrefix("a.").replace('_','-')
        .replace(streamIndex,"").replace(providerSuffixes,"")
    if (!tagPattern.matches(tag)) return null
    val base = tag.substringBefore('-')
    if (base in setOf("und","mul","zxx","mis","asr","drc","dub","srt","vtt")) return null
    val language = if (base.length == 3) isoCodes[base] ?: base else base
    val locale = Locale.forLanguageTag(language + tag.drop(base.length))
    val display = locale.getDisplayLanguage(russianLocale)
    if (display.isBlank() || display.equals(locale.language,true)) return null
    return locale.toLanguageTag()
}

private val languagesByName by lazy {
    // Some playlists provide only a human-readable label. Limit inference to an exact language name.
    val names = mutableMapOf<String,String>()
    for (code in Locale.getISOLanguages()) {
        val locale = Locale.forLanguageTag(code)
        for (inLocale in listOf(Locale.ENGLISH,russianLocale,locale)) {
            val name = locale.getDisplayLanguage(inLocale)
            if (name.isNotBlank()) names[name.lowercase(Locale.ROOT)] = code
        }
    }
    names
}

internal fun languageFromLabel(value: String): String? {
    if (value.isBlank()) return null
    val plain = value.substringBefore('(').substringBefore('（').substringBefore(" - ").trim()
    return trackLanguageTag(plain) ?: languagesByName[plain.lowercase(Locale.ROOT)]
}

internal fun trackLanguageDetail(locale: Locale): List<String> {
    val script = when (locale.script) {
        "Hans" -> "Упрощённое письмо"
        "Hant" -> "Традиционное письмо"
        "" -> ""
        else -> locale.getDisplayScript(russianLocale).replaceFirstChar { it.uppercaseChar() }
    }
    val country = when (locale.country) {
        "US" -> "США"
        "GB" -> "Великобритания"
        else -> locale.getDisplayCountry(russianLocale)
    }
    return listOf(script,country).filter { it.isNotBlank() }
}

internal fun visibleTrackRange(total: Int, selected: Int, count: Int): IntRange {
    if (total <= 0 || count <= 0) return IntRange.EMPTY
    val shown = minOf(total,count)
    val first = (selected.coerceIn(0,total - 1) - (shown - 1) / 2).coerceIn(0,total - shown)
    return first until first + shown
}
