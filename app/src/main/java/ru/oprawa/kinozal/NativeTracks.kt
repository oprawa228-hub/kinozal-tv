@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import java.util.Locale

internal enum class NativeAction(val title: String, val type: Int = C.TRACK_TYPE_UNKNOWN) {
    SAVE("Сохранить"), CHANNEL("Канал"), DETAILS("Описание"), COMMENTS("Комментарии"), DIM("Затемнение"), EDGE("К эфиру"), CHAT("Чат"), PLAY("Воспроизведение"),
    QUALITY("Качество", C.TRACK_TYPE_VIDEO), SPEED("Скорость"),
    CAPTIONS("Субтитры", C.TRACK_TYPE_TEXT), AUDIO("Звук", C.TRACK_TYPE_AUDIO),
    SETTINGS("Настройки"), MORE("Ещё"), LIKE("Нравится")
}

internal data class NativeOption(
    val label: String,
    val active: Boolean,
    val override: TrackSelectionOverride? = null,
    val speed: Float = 1f,
    val detail: String = "",
    val compact: String = label,
    val languageTag: String? = null,
    val off: Boolean = false,
    val inferredVoice: Boolean = false
) {
    val description get() = listOf(label,detail).filter(String::isNotBlank).joinToString(" · ")
}

internal fun speedLabel(speed: Float) = speed.toString().removeSuffix(".0").replace('.', ',') + "×"

// A selected rendition may be several buffered seconds ahead of the visible frame.
internal data class NativeVideoQuality(val current: Int = 0, val manual: Int = 0, val cap: Int = 0) {
    val currentLabel get() = if (current > 0) "${current}p" else "…"
    val modeBadge get() = when {
        manual > 0 && current != manual -> "→ ${manual}p"
        manual > 0 -> "Вручную"
        cap > 0 -> "до ${cap}p"
        else -> "Авто"
    }
    val status get(): String {
        val mode = when {
            manual > 0 -> "Выбрано ${manual}p"
            cap > 0 -> "Авто до ${cap}p"
            else -> "Авто"
        }
        return if (current > 0) "Сейчас $currentLabel · $mode" else mode
    }

    fun withOutput(frameHeight: Int, videoHeight: Int): NativeVideoQuality {
        val height = if (frameHeight > 0) frameHeight else videoHeight.coerceAtLeast(0)
        return if (height == current) this else copy(current = height)
    }
}

internal data class NativeLanguageTrack(
    val tag: String? = null,
    val label: String? = null,
    val channels: Int = 0,
    val roles: Int = 0,
    val flags: Int = 0,
    val selected: Boolean = false,
    val bitrate: Int = 0,
    val override: TrackSelectionOverride? = null
)

private val russian = Locale.forLanguageTag("ru")
private val controlChars = Regex("""[\p{Cc}\p{Cf}]+""")
private val codecLabel = Regex(
    """(?i)\b(?:audio|track|subtitles?|default|mp4a(?:\.\d+)*|aac(?:-lc)?|ac-?3|e-?ac-?3|opus|webvtt|vtt|stereo|mono|\d+(?:\.\d+)?\s*(?:kbit/s|kbps|k|hz)?)\b"""
)
private val delimiters = " \t\n-–—_.,:/()[]·（）".toCharArray()

private fun NativeLanguageTrack.option(audio: Boolean): NativeOption {
    val raw = label.orEmpty().take(150).replace(controlChars," ").trim().takeUnless {
        "://" in it || it.startsWith("www.",true) || it.startsWith("data:",true)
    }.orEmpty()
    val declared = trackLanguageTag(tag)
    val code = declared ?: languageFromLabel(raw)
    val source = tag.orEmpty().trim().lowercase().replace('_','-')
    val locale = code?.let(Locale::forLanguageTag)
    val language = locale?.getDisplayLanguage(russian).orEmpty().takeUnless {
        it.isBlank() || it == locale?.language || it == "und"
    }?.replaceFirstChar { it.uppercaseChar() }
    val detail = linkedSetOf<String>()
    var title = language
    if (language != null && locale != null) {
        detail.addAll(trackLanguageDetail(locale))
    }

    // HLS usually repeats the BCP 47 name in English or in the language itself.
    // Keep distinct named voiceovers, but discard codec/bitrate renditions.
    var extra = if (raw.equals(tag,true) || code != null && trackLanguageTag(raw) == code) "" else raw
    if (locale != null && language != null) {
        val aliases = listOf(russian,Locale.ENGLISH,locale).flatMap {
            listOf(locale.getDisplayName(it),locale.getDisplayLanguage(it))
        } + listOf(locale.toLanguageTag(),locale.language)
        val prefix = aliases.filter { it.isNotBlank() && extra.startsWith(it,true) &&
            (it.length == extra.length || extra[it.length] in delimiters) }.maxByOrNull { it.length }
        if (prefix != null) extra = extra.drop(prefix.length).trim(*delimiters)
        if (extra.equals(locale.country,true) || extra.equals(locale.getDisplayCountry(Locale.ENGLISH),true) ||
            locale.script == "Hans" && (extra.contains("简体") || extra.equals("Simplified",true)) ||
            locale.script == "Hant" && (extra.contains("繁體") || extra.equals("Traditional",true))) extra = ""
    }

    fun role(flag: Int) = roles and flag != 0
    val hint = extra.lowercase()
    val descriptive = audio && (role(C.ROLE_FLAG_DESCRIBES_VIDEO) || "audio description" in hint ||
        "descriptive" in hint || "тифлокоммент" in hint || hint == "ad")
    val commentary = audio && (role(C.ROLE_FLAG_COMMENTARY) || "commentary" in hint || "комментар" in hint)
    val variant = when {
        descriptive -> "Тифлокомментарий"
        commentary -> "Комментарий"
        audio && ("auto-dub" in hint || "auto dub" in hint || "автодуб" in hint || "автоматическ" in hint ||
            "-autodub" in source) -> "Автодубляж"
        audio && (role(C.ROLE_FLAG_DUB) || "dubbed" in hint || "дубляж" in hint || "-dub" in source) -> "Дубляж"
        !audio && (flags and C.SELECTION_FLAG_FORCED != 0 || "forced" in hint || "принудительн" in hint) -> "Принудительные"
        !audio && ("auto-translat" in hint || "auto translat" in hint || "автоперевод" in hint) -> "Автоперевод"
        !audio && ("auto-generated" in hint || "auto generated" in hint || "автоматическ" in hint ||
            hint == "asr" || "-asr" in source || source.startsWith("a.")) -> "Автоматические"
        !audio && (role(C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND) || "слабослышащ" in hint ||
            hint in setOf("cc","sdh")) -> "Для слабослышащих"
        !audio && role(C.ROLE_FLAG_EASY_TO_READ) -> "Упрощённые"
        "original" in hint || "оригинал" in hint || "-orig" in source || hint == "orig" -> "Оригинал"
        else -> null
    }
    if (variant != null) detail += variant
    if (audio && ("drc" in hint || "-drc" in source)) detail += "Ровная громкость"
    else if (audio && role(C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY)) detail += "Чёткая речь"
    val custom = extra.replace('_',' ').replace(codecLabel,"").trim(*delimiters)
    if ((variant == null || variant == "Дубляж" && "dub" !in hint && "дубляж" !in hint) &&
        "drc" !in hint && custom.isNotBlank() && !custom.equals("und",true) && !custom.equals(title,true)) {
        if (title == null) title = custom else detail += custom
    }
    if (audio) when (channels) {
        1 -> detail += "Моно"
        2 -> detail += "Стерео"
        6 -> detail += "5.1"
        8 -> detail += "7.1"
    }
    val main = title ?: detail.firstOrNull()?.also { detail.remove(it) }
        ?: if (audio) "Аудиодорожка" else "Субтитры"
    return NativeOption(main,selected,override,detail = detail.filter(String::isNotBlank).joinToString(" · "),
        compact = if (title == null && variant == null && channels <= 0) "Вкл." else main,
        languageTag = code, inferredVoice = audio && declared == null && code != null &&
            !commentary && !descriptive)
}

// Media3 matches declared tags. Some playlists supply just NAME and LANGUAGE=und.
internal fun inferredVoice(options: List<NativeOption>, target: String): NativeOption? {
    val language = target.substringBefore('-')
    fun NativeOption.matches() = languageTag?.substringBefore('-') == language
    if (options.any { it.active && it.matches() }) return null
    val candidates = options.filter { it.inferredVoice && it.matches() }
    return candidates.firstOrNull { it.languageTag == target } ?: candidates.firstOrNull()
}

internal fun languageOptions(action: NativeAction, tracks: List<NativeLanguageTrack>): List<NativeOption> {
    val audio = action == NativeAction.AUDIO
    val rows = tracks.map { it.option(audio) to it }
        .groupBy { it.first.description.lowercase() }
        .values.map { group ->
            group.maxWith(compareBy<Pair<NativeOption, NativeLanguageTrack>> { it.second.selected }
                .thenBy { it.second.flags and C.SELECTION_FLAG_DEFAULT != 0 }
                .thenBy { it.second.bitrate }).first
        }
    // Keep major choices within one press of each other even for multilingual releases.
    val ordered = if (rows.size <= 5) rows else rows.sortedWith(compareBy<NativeOption> {
        when (it.languageTag?.substringBefore('-')) { "ru" -> 0; "en" -> 1; else -> 2 }
    }.thenBy { it.label.lowercase(russian) })
    if (audio) return if (rows.size > 1) ordered else emptyList()
    if (rows.isEmpty()) return emptyList()
    return listOf(NativeOption("Выкл.",rows.none { it.active },off = true)) + ordered
}

internal fun nativeOptions(
    action: NativeAction, tracks: Tracks, preferred: TrackSelectionOverride?, speed: Float
): List<NativeOption> {
    if (action == NativeAction.SPEED) return listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        .map { NativeOption(speedLabel(it), it == speed, speed = it) }
    val choices = ArrayList<NativeOption>()
    val languages = ArrayList<NativeLanguageTrack>()
    for (group in tracks.groups) {
        if (group.type != action.type) continue
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val format = group.getTrackFormat(i)
            val override = TrackSelectionOverride(group.mediaTrackGroup, i)
            if (action == NativeAction.QUALITY) {
                if (format.height > 0) choices += NativeOption("${format.height}p",override == preferred,override)
            } else {
                val label = format.labels.firstOrNull { it.language?.substringBefore('-').equals("ru",true) }
                    ?.value?.takeIf { it.isNotBlank() } ?: format.label ?: format.labels.firstOrNull()?.value
                languages += NativeLanguageTrack(format.language, label, format.channelCount,
                    format.roleFlags, format.selectionFlags, group.isTrackSelected(i), format.averageBitrate, override)
            }
        }
    }
    return when (action) {
        NativeAction.QUALITY -> {
            val heights = choices.sortedByDescending { it.active }.distinctBy { it.label }
                .sortedByDescending { it.label.removeSuffix("p").toInt() }
            if (heights.size < 2) emptyList() else
                listOf(NativeOption("Авто", heights.none { it.active })) + heights
        }
        NativeAction.CAPTIONS, NativeAction.AUDIO -> languageOptions(action,languages)
        else -> emptyList()
    }
}
