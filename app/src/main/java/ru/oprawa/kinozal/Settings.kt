package ru.oprawa.kinozal

import android.content.SharedPreferences
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.oprawa.kinozal.Setting.*
import java.util.Locale

internal enum class Setting(val title: String, val toggle: String? = null, val default: Boolean = true) {
    ACCOUNT("Аккаунт YouTube"),
    CLOCK("Часы","clock"), MOTION("Переходы","motion"), SECTIONS("Разделы меню"), PINS("Закреплённые каналы"),
    HIDDEN("Скрытые видео и каналы"), LARGE("Крупный текст","bigText",false), PREFETCH("Предзагрузка карточек"),
    BUTTONS("Кнопки плеера"), RESUME("Продолжать просмотр","resume"), TIMEOUT("Скрывать панель"),
    QUALITY("Качество видео"), DIRECT("Прямой поток","directVideo",false), BUFFER("Буфер видео"),
    SPEED("Скорость видео"), SOUND("Язык звука"), SUBTITLES("Субтитры"), CAPTION_SIZE("Размер субтитров"),
    READ_SIZE("Текст для чтения"), READ_AVATARS("Аватары","discussionAvatars"), RANK("Порядок"), READ_PAUSE("Пауза при чтении","pauseOnRead",false),
    CHAT("Чат"), CHAT_SIZE("Размер текста"), CHAT_ICONS("Аватары","chatAvatars"),
    CHAT_SIDE("Сторона чата"), CHAT_WIDTH("Ширина чата"),
    REPEAT("После окончания"), SHORT_PANEL("Панель"), SHORT_PREVIEW("В меню"), AHEAD("Предзагрузка","shortAhead"),
    BOOST("Удержание →"), HINT("Подсказка о смене","shortHint",false),
    SKIP("Пропуск интеграций"), MARKS("Метки на шкале","marks",false),
    PROFILE("Локальные данные"), INDEX("Расширенный поиск"), RECORD("История просмотров","record"),
    CLEAR_VIEWS("Очистить просмотры"), SAVE_SEARCH("История поиска",SAVE_KEY), CLEAR_SEARCH("Очистить запросы"),
    ABOUT("О приложении"), UPDATE("Обновление")
}

internal enum class SettingsGroup(val title: String, vararg val rows: Setting) {
    HOME("Главная и меню", CLOCK, MOTION, PREFETCH, SECTIONS, PINS, HIDDEN, LARGE),
    PLAYER("Плеер", BUTTONS, QUALITY, SPEED, RESUME, TIMEOUT, SOUND, SUBTITLES, CAPTION_SIZE),
    READING("Чтение", READ_SIZE, READ_AVATARS, RANK, READ_PAUSE),
    LIVE("Трансляции", CHAT, CHAT_SIDE, CHAT_WIDTH, CHAT_SIZE, CHAT_ICONS),
    SHORTS("Shorts", REPEAT, SHORT_PANEL, SHORT_PREVIEW, HINT, BOOST, AHEAD),
    SPONSOR("SponsorBlock", SKIP, MARKS),
    ACCOUNT(Setting.ACCOUNT.title, Setting.ACCOUNT),
    EXTRA("Дополнительно", BUFFER, DIRECT, INDEX, PROFILE, RECORD, SAVE_SEARCH, CLEAR_VIEWS, CLEAR_SEARCH, ABOUT, UPDATE)
}

internal class SettingsPlace(player: Boolean) {
    var group by mutableStateOf(if(player) SettingsGroup.PLAYER else SettingsGroup.HOME)
    var inside by mutableStateOf(player)
    val cursors = mutableStateMapOf<SettingsGroup, Setting>()
    val item get() = cursors[group] ?: group.rows.first()
}

private fun Setting.visibleIn(library: Library): Boolean = when(this) {
    PROFILE -> !library.signedIn && library.hasLegacyProfiles
    PINS, HIDDEN, RECORD, SAVE_SEARCH -> !library.signedIn
    CLEAR_VIEWS -> !library.signedIn && (library.list("history").isNotEmpty() ||
        library.prefs.all.keys.any { it.startsWith("pos/") || it.startsWith("len/") })
    CLEAR_SEARCH -> !library.signedIn && readQueries(library.prefs.getString(HISTORY_KEY, null) ?: "[]").isNotEmpty()
    else -> true
}

internal val qualityHeights = listOf(0, 360, 480, 720, 1080, 1440, 2160)
internal fun qualityName(height: Int) = if (height == 0) "Авто" else "До ${height}p"
internal val readingSizes = listOf(15,17,20)
internal val sizeOptions = listOf("Мелкий","Обычный","Крупный")
internal val timeouts = listOf(1,3,5,10,0)
internal val speedOptions = listOf(.5f,.75f,1f,1.25f,1.5f,1.75f,2f)
internal val boostOptions = listOf(1f,1.5f,2f,2.5f,3f)
internal val profiles = listOf("Основной","Профиль 2")
internal fun timeLabel(seconds: Int) = if(seconds == 0) "Никогда" else "Через $seconds с"
internal fun modeLabel(mode: SkipMode) = when(mode) {
    SkipMode.AUTO -> "Пропускать"
    SkipMode.ASK -> "Спрашивать"
    SkipMode.OFF -> "Выкл."
}

internal data class LanguageChoice(val tag: String?, val name: String)
internal fun languageChoices(captions: Boolean, current: String?): List<LanguageChoice> {
    val tag = trackLanguageTag(current)
    val common = listOf("ru","en","uk","de","fr","es")
    val extra = tag?.takeUnless { it in common }
    val ru = Locale.forLanguageTag("ru")
    return buildList {
        if(captions) add(LanguageChoice(TEXT_OFF,"Выкл."))
        add(LanguageChoice(null,"Авто"))
        (listOfNotNull(extra) + common).forEach {
            add(LanguageChoice(it,Locale.forLanguageTag(it).getDisplayName(ru).replaceFirstChar { c -> c.uppercaseChar() }))
        }
    }
}

internal fun Setting.options(current: String? = null): List<String> = when(this) {
    PROFILE -> profiles
    QUALITY -> qualityHeights.map(::qualityName)
    CAPTION_SIZE, CHAT_SIZE, READ_SIZE -> sizeOptions
    SOUND, SUBTITLES -> languageChoices(this == SUBTITLES,current).map { it.name }
    RANK -> listOf("По дате","Порядок YouTube")
    REPEAT -> listOf("Следующий","Повтор")
    SHORT_PANEL -> ShortPanelMode.entries.map { it.label }
    SHORT_PREVIEW -> ShortPreviewMode.entries.map { it.label }
    BOOST -> boostOptions.map(::speedLabel)
    SPEED -> speedOptions.map(::speedLabel)
    PREFETCH -> listOf("Выкл.","Один ряд","Два ряда")
    CHAT -> ChatDisplayMode.entries.map { it.label }
    CHAT_SIDE -> listOf("Слева","Справа")
    CHAT_WIDTH -> listOf("Узкий","Обычный","Широкий")
    BUFFER -> listOf("Экономный","Обычный","Увеличенный")
    TIMEOUT -> timeouts.map(::timeLabel)
    SKIP -> SkipMode.entries.map(::modeLabel)
    CLEAR_VIEWS, CLEAR_SEARCH -> listOf("Отмена","Удалить")
    INDEX -> listOf("Отмена","Разрешить")
    else -> emptyList()
}

internal fun Setting.language(library: Library): String? {
    if(this !in listOf(SOUND,SUBTITLES)) return null
    val defaults = TrackPreferences(library.prefs).defaults()
    return if(this == SOUND) defaults.audio else if(defaults.captionsOff) TEXT_OFF else defaults.captions
}

internal fun Setting.selection(library: Library): Int = when(this) {
    PROFILE -> library.profile
    TIMEOUT -> timeouts.indexOf(library.timeout)
    PREFETCH -> library.prefetchRows
    QUALITY -> qualityHeights.indexOf(library.qualityCap)
    SPEED -> speedOptions.indexOf(library.defaultSpeed)
    BOOST -> boostOptions.indexOf(library.shortBoost)
    CHAT -> library.chatMode.ordinal
    CHAT_SIDE -> if(library.chatLeft) 0 else 1
    CHAT_WIDTH -> library.chatWidth
    CHAT_SIZE -> library.chatSize
    READ_SIZE -> library.readingSize
    CAPTION_SIZE -> library.captionSize
    RANK -> if(library.flag("rankComments",false)) 1 else 0
    REPEAT -> if(library.flag("shortRepeat",false)) 1 else 0
    SHORT_PANEL -> library.shortPanel.ordinal
    SHORT_PREVIEW -> library.shortPreview.ordinal
    BUFFER -> library.bufferMode
    SKIP -> library.mode.ordinal
    SOUND, SUBTITLES -> language(library).let { tag -> languageChoices(this==SUBTITLES,tag).indexOfFirst { it.tag == tag } }
    else -> -1
}

internal fun Setting.value(library: Library): String {
    if(toggle != null) return when {
        this == LARGE -> if(library.flag(toggle,default)) "115%" else "100%"
        library.flag(toggle,default) -> "Вкл."
        else -> "Выкл."
    }
    return when(this) {
        ACCOUNT -> if(library.signedIn) "Подключён" else "Войти"
        INDEX -> if(library.flag("wikimediaIndex",false)) "Вкл." else "Выкл."
        HIDDEN -> (library.list("hidden").size + library.list("excluded").size).toString()
        PINS -> library.list("pins").size.toString()
        ABOUT -> BuildConfig.VERSION_NAME
        else -> options(language(library)).getOrNull(selection(library)).orEmpty()
    }
}

internal fun Setting.choice(cursor: Int, current: String?): Pair<String,Any?>? = when(this) {
    TIMEOUT -> "timeout" to timeouts[cursor]
    SKIP -> "skip" to SkipMode.entries[cursor].ordinal
    QUALITY -> "qualityCap" to qualityHeights[cursor]
    CHAT_SIZE -> "chatSize" to cursor
    CHAT_SIDE -> "chatLeft" to (cursor == 0)
    CHAT_WIDTH -> "chatWidth" to cursor
    PREFETCH -> "prefetchRows" to cursor
    CAPTION_SIZE -> "captionSize" to cursor
    READ_SIZE -> "readingSize" to cursor
    RANK -> "rankComments" to (cursor == 1)
    REPEAT -> "shortRepeat" to (cursor == 1)
    SHORT_PANEL -> "shortPanel" to cursor
    SHORT_PREVIEW -> "shortPreview" to cursor
    SPEED -> "defaultSpeed" to cursor
    BOOST -> "shortBoost" to cursor
    BUFFER -> "bufferMode" to cursor
    SOUND, SUBTITLES -> (if(this==SOUND) AUDIO_TAG else TEXT_TAG) to languageChoices(this==SUBTITLES,current)[cursor].tag
    INDEX -> if(cursor==1) "wikimediaIndex" to true else null
    CLEAR_SEARCH -> if(cursor==1) HISTORY_KEY to null else null
    else -> null
}

// commit() may return false after updating its in-memory map. Restore all
// affected keys as one edit without rewriting unrelated playback preferences.
internal fun commitChecked(changes: Map<String,Any?>, before: Map<String,Any?>,
                           commit: (Map<String,Any?>) -> Boolean, restore: (Map<String,Any?>) -> Unit): Boolean {
    if(runCatching { commit(changes) }.getOrDefault(false)) return true
    restore(changes.keys.associateWith { before[it] })
    return false
}

internal suspend fun savePreferences(prefs: SharedPreferences, changes: Map<String,Any?>): Boolean =
    withContext(Dispatchers.IO + NonCancellable) {
        fun edit(values: Map<String,Any?>): SharedPreferences.Editor = prefs.edit().also { editor ->
            values.forEach { (key,value) -> when(value) {
                is Boolean -> editor.putBoolean(key,value)
                is Int -> editor.putInt(key,value)
                is Long -> editor.putLong(key,value)
                is String -> editor.putString(key,value)
                null -> editor.remove(key)
                else -> error("Unsupported setting")
            } }
        }
        runCatching { commitChecked(changes,prefs.all,{ edit(it).commit() },{ edit(it).apply() }) }.getOrDefault(false)
    }

internal suspend fun persist(prefs: SharedPreferences,name: String,value: Any?): Boolean =
    savePreferences(prefs,mapOf(name to value))

@Composable
internal fun Settings(library: Library, place: SettingsPlace, find: () -> Unit, change: (Int) -> Unit,
                      back: () -> Unit, sections: () -> Unit, account: () -> Unit,
                      identity: AccountIdentity?, identityLoading: Boolean) {
    val scope = rememberCoroutineScope()
    val group = place.group
    var picker by remember { mutableStateOf(false) }
    var cursor by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<Setting?>(null) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val rows = remember(library,library.revision,group,place.inside) { group.rows.filter { it.visibleIn(library) } }
    val item = place.item.takeIf { place.inside && it in rows } ?: rows.first()
    val language = item.language(library)
    val choices = remember(item,language) { item.options(language) }
    val selected = item.selection(library)

    fun save(changes: Map<String,Any?>) {
        saving = true
        scope.launch {
            if(savePreferences(library.prefs,changes)) {
                if(HISTORY_KEY in changes) {
                    library.clearedSearch()
                    place.cursors[group] = SAVE_SEARCH
                    message = "История поиска очищена"
                }
                library.refreshSettings()
                picker = false
            } else message = "Не удалось записать настройку. Проверьте свободное место."
            saving = false
        }
    }

    fun applyChoice() {
        when {
            item == CHAT -> save(ChatDisplayMode.entries[cursor].changes)
            item == PROFILE -> {
                picker = false
                if(cursor != library.profile) change(cursor)
            }
            item == CLEAR_VIEWS && cursor == 1 -> {
                saving = true
                scope.launch {
                    if(library.clearGuestHistory()) {
                        place.cursors[group] = RECORD
                        message = "История просмотров очищена"
                        picker = false
                    } else message = "Не удалось очистить историю"
                    saving = false
                }
            }
            else -> {
                val write = item.choice(cursor,language)
                if(write == null) picker = false else save(mapOf(write))
            }
        }
    }

    fun activate() {
        when {
            item.toggle != null -> save(mapOf(item.toggle to !library.flag(item.toggle,item.default)))
            item == SECTIONS -> sections()
            item == PINS -> find()
            item == HIDDEN || item == UPDATE || item == ABOUT || item == BUTTONS -> detail = item
            item == INDEX && library.flag("wikimediaIndex",false) -> save(mapOf("wikimediaIndex" to false))
            choices.isNotEmpty() -> {
                cursor = selected.coerceAtLeast(0)
                picker = true
            }
        }
    }

    when(detail) {
        HIDDEN -> { RestoreRecommendations(library) { detail = null }; return }
        UPDATE -> { UpdateScreen { detail = null }; return }
        ABOUT -> { AboutOprawaTube({ detail = UPDATE }) { detail = null }; return }
        BUTTONS -> { PlayerButtonEditor(library) { detail = null }; return }
        else -> Unit
    }

    RemoteHandler { key ->
        if(!saving) {
            message = null
            when(key) {
                Remote.BACK, Remote.LEFT -> when {
                    picker -> picker = false
                    place.inside -> place.inside = false
                    else -> back()
                }
                Remote.DOWN, Remote.UP -> {
                    val step = if(key == Remote.DOWN) 1 else -1
                    when {
                        picker -> cursor = (cursor+step).coerceIn(0,choices.lastIndex)
                        place.inside -> place.cursors[group] = rows[(rows.indexOf(item)+step).coerceIn(0,rows.lastIndex)]
                        else -> place.group = SettingsGroup.entries[(group.ordinal+step).coerceIn(0,SettingsGroup.entries.lastIndex)]
                    }
                }
                Remote.RIGHT, Remote.OK -> when {
                    group == SettingsGroup.ACCOUNT -> account()
                    !place.inside -> place.inside = true
                    picker -> if(key == Remote.OK) applyChoice()
                    key == Remote.OK || item.toggle == null && !(item == INDEX && library.flag("wikimediaIndex",false)) -> activate()
                }
                else -> Unit
            }
        }
    }
    SettingsLayout(library,place,item,rows,choices,if(picker) cursor else null,selected,identity,identityLoading,message)
}
