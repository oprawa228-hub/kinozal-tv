package ru.oprawa.kinozal

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.oprawa.kinozal.Setting.*

internal enum class Setting(val title: String) {
    ACCOUNT("Аккаунт YouTube"),
    CLOCK("Часы"), MOTION("Переходы"), SECTIONS("Разделы меню"), PINS("Закреплённые каналы"),
    HIDDEN("Скрытые видео и каналы"), LARGE("Крупный текст"),
    RESUME("Продолжать просмотр"), TIMEOUT("Скрывать панель"), QUALITY("Качество видео"), DIRECT("Прямой поток"),
    CAPTION_SIZE("Размер субтитров"),
    READ_SIZE("Текст для чтения"), READ_AVATARS("Аватары"), RANK("Порядок комментариев"), READ_PAUSE("Пауза при чтении"),
    CHAT("Показывать чат"), CHAT_SIZE("Размер текста"), CHAT_ICONS("Аватары"),
    REPEAT("После окончания"), AHEAD("Загружать обложку"),
    SKIP("Рекламные интеграции"), MARKS("Метки на шкале"),
    PROFILE("Локальные данные"), INDEX("Расширенный поиск"), RECORD("История просмотров"),
    CLEAR_VIEWS("Очистить просмотры"), SAVE_SEARCH("История поиска"), CLEAR_SEARCH("Очистить запросы"),
    ABOUT("О приложении"), UPDATE("Обновление")
}

internal enum class SettingsGroup(val title: String, vararg val rows: Setting) {
    ACCOUNT(Setting.ACCOUNT.title, Setting.ACCOUNT),
    SPONSOR("SponsorBlock", SKIP, MARKS),
    HOME("Главная и меню", CLOCK, MOTION, SECTIONS, PINS, HIDDEN, LARGE),
    PLAYER("Плеер", RESUME, TIMEOUT, QUALITY, CAPTION_SIZE, DIRECT),
    READING("Чтение", READ_SIZE, READ_AVATARS, RANK, READ_PAUSE),
    LIVE("Трансляции", CHAT, CHAT_SIZE, CHAT_ICONS),
    SHORTS("Shorts", REPEAT, AHEAD),
    EXTRA("Дополнительно", PROFILE, INDEX, RECORD, CLEAR_VIEWS, SAVE_SEARCH, CLEAR_SEARCH, ABOUT, UPDATE)
}

private fun Setting.visibleIn(library: Library): Boolean = when (this) {
    PROFILE -> !library.signedIn && library.hasLegacyProfiles
    PINS, HIDDEN, RECORD, SAVE_SEARCH -> !library.signedIn
    CLEAR_VIEWS -> !library.signedIn && library.list("history").isNotEmpty()
    CLEAR_SEARCH -> !library.signedIn && readQueries(library.prefs.getString(HISTORY_KEY, null) ?: "[]").isNotEmpty()
    else -> true
}

internal val qualityHeights = listOf(0, 360, 480, 720, 1080, 1440, 2160)
internal fun qualityName(height: Int) = if (height == 0) "Авто" else "До ${height}p"
internal val readingSizes = listOf(15,17,20)
internal val sizeOptions = listOf("Мелкий","Обычный","Крупный")
internal val timeouts = listOf(1, 3, 5, 10, 0)
internal val profiles = listOf("Основной", "Профиль 2")
internal fun timeLabel(seconds: Int) = if (seconds == 0) "Никогда" else "Через $seconds с"
internal fun modeLabel(mode: SkipMode) = when (mode) {
    SkipMode.AUTO -> "Пропускать"
    SkipMode.ASK -> "Спрашивать"
    SkipMode.OFF -> "Выкл."
}

internal fun Setting.value(library: Library): String {
    fun on(value: Boolean) = if (value) "Вкл." else "Выкл."
    return when (this) {
        ACCOUNT -> if (library.signedIn) "Подключён" else "Войти"
        CLOCK -> on(library.flag("clock"))
        MOTION -> on(library.flag("motion"))
        RESUME -> on(library.resume)
        TIMEOUT -> timeLabel(library.timeout)
        DIRECT -> on(library.flag("directVideo",false))
        QUALITY -> qualityName(library.qualityCap)
        HIDDEN -> (library.list("hidden").size + library.list("excluded").size).toString()
        LARGE -> if(library.flag("bigText",false)) "115%" else "100%"
        CAPTION_SIZE -> sizeOptions[library.captionSize]
        READ_SIZE -> sizeOptions[library.readingSize]
        READ_AVATARS -> on(library.flag("discussionAvatars"))
        READ_PAUSE -> on(library.flag("pauseOnRead",false))
        RANK -> if(library.flag("rankComments",false)) "Порядок YouTube" else "По дате"
        CHAT -> on(library.chatVisible)
        CHAT_SIZE -> sizeOptions[library.chatSize]
        CHAT_ICONS -> on(library.chatAvatars)
        REPEAT -> if(library.flag("shortRepeat",false)) "Повтор" else "Следующий"
        AHEAD -> on(library.flag("shortAhead"))
        SKIP -> modeLabel(library.mode)
        MARKS -> on(library.marks)
        PROFILE -> profiles[library.profile]
        INDEX -> on(library.flag("wikimediaIndex", false))
        RECORD -> on(library.flag("record"))
        SAVE_SEARCH -> on(library.flag(SAVE_KEY))
        PINS -> library.list("pins").size.toString()
        ABOUT -> BuildConfig.VERSION_NAME
        else -> ""
    }
}

internal fun Setting.options(): List<String> = when (this) {
    PROFILE -> profiles
    QUALITY -> qualityHeights.map(::qualityName)
    CAPTION_SIZE, CHAT_SIZE, READ_SIZE -> sizeOptions
    RANK -> listOf("По дате","Порядок YouTube")
    REPEAT -> listOf("Следующий","Повтор")
    TIMEOUT -> timeouts.map(::timeLabel)
    SKIP -> SkipMode.entries.map(::modeLabel)
    CLEAR_VIEWS, CLEAR_SEARCH -> listOf("Отмена", "Удалить")
    INDEX -> listOf("Отмена", "Разрешить")
    ABOUT -> listOf("Назад")
    else -> emptyList()
}

private fun SharedPreferences.Editor.assign(name: String, value: Any?) = when (value) {
    is Boolean -> putBoolean(name, value)
    is Int -> putInt(name, value)
    is String -> putString(name, value)
    null -> remove(name)
    else -> error("Unsupported setting")
}

// A failed commit can already have changed the in-memory preference.
private suspend fun persist(prefs: SharedPreferences, name: String, value: Any?): Boolean =
    withContext(Dispatchers.IO) {
        val old = if (!prefs.contains(name)) null else when (value) {
            is Boolean -> prefs.getBoolean(name, false)
            is Int -> prefs.getInt(name, 0)
            else -> prefs.getString(name, null)
        }
        val success = runCatching { prefs.edit().assign(name, value).commit() }.getOrDefault(false)
        if (!success) prefs.edit().assign(name, old).apply()
        success
    }

@Composable
internal fun Settings(library: Library, find: () -> Unit, change: (Int) -> Unit, back: () -> Unit,
             sections: () -> Unit, account: () -> Unit, identity: AccountIdentity?, identityLoading: Boolean) {
    val scope = rememberCoroutineScope()
    var group by remember(library) { mutableStateOf(SettingsGroup.ACCOUNT) }
    var inside by remember(library) { mutableStateOf(false) }
    val cursors = remember(library) { mutableStateMapOf<SettingsGroup, Setting>() }
    var picker by remember(library) { mutableStateOf(false) }
    var cursor by remember(library) { mutableIntStateOf(0) }
    var detail by remember(library) { mutableStateOf<Setting?>(null) }
    var saving by remember(library) { mutableStateOf(false) }
    var message by remember(library) { mutableStateOf<String?>(null) }
    val rows = remember(library, library.revision, group, inside) {
        group.rows.filter { it.visibleIn(library) }
    }
    val item = cursors[group]?.takeIf { it in rows } ?: rows.first()
    val choices = item.options()
    val selected = choices.indexOf(item.value(library))

    fun save(name: String, value: Any?) {
        saving = true
        scope.launch {
            if (persist(library.prefs, name, value)) {
                if (name == HISTORY_KEY) {
                    cursors[group] = SAVE_SEARCH
                    message = "История поиска очищена"
                }
                library.refreshSettings()
                picker = false
            } else message = "Не удалось сохранить изменение"
            saving = false
        }
    }

    fun upLevel() {
        when {
            picker -> picker = false
            inside -> inside = false
            else -> back()
        }
    }

    fun applyChoice() {
        when (item) {
            TIMEOUT -> save("timeout", timeouts[cursor])
            SKIP -> save("skip", SkipMode.entries[cursor].ordinal)
            QUALITY -> save("qualityCap",qualityHeights[cursor])
            CHAT_SIZE -> save("chatSize",cursor)
            CAPTION_SIZE -> save("captionSize",cursor)
            READ_SIZE -> save("readingSize",cursor)
            RANK -> save("rankComments",cursor == 1)
            REPEAT -> save("shortRepeat",cursor == 1)
            PROFILE -> {
                picker = false
                if (cursor != library.profile) change(cursor)
            }
            else -> if (cursor == 0) picker = false else when (item) {
                CLEAR_VIEWS -> {
                    library.clearHistory()
                    cursors[group] = RECORD
                    picker = false
                    message = "История просмотров очищена"
                }
                CLEAR_SEARCH -> save(HISTORY_KEY, null)
                INDEX -> save("wikimediaIndex", true)
                else -> Unit
            }
        }
    }

    fun activate() {
        when (item) {
            CLOCK -> save("clock", !library.flag("clock"))
            MOTION -> save("motion", !library.flag("motion"))
            SECTIONS -> sections()
            PINS -> find()
            LARGE -> save("bigText", !library.flag("bigText",false))
            CHAT -> save("chatVisible", !library.chatVisible)
            CHAT_ICONS -> save("chatAvatars", !library.chatAvatars)
            AHEAD -> save("shortAhead", !library.flag("shortAhead"))
            READ_AVATARS -> save("discussionAvatars", !library.flag("discussionAvatars"))
            READ_PAUSE -> save("pauseOnRead", !library.flag("pauseOnRead",false))
            HIDDEN, UPDATE -> detail = item
            DIRECT -> save("directVideo", !library.flag("directVideo",false))
            RESUME -> save("resume", !library.resume)
            MARKS -> save("marks", !library.marks)
            RECORD -> save("record", !library.flag("record"))
            SAVE_SEARCH -> save(SAVE_KEY, !library.flag(SAVE_KEY))
            else -> if (item == INDEX && library.flag("wikimediaIndex", false)) save("wikimediaIndex", false)
                else {
                    cursor = maxOf(0, selected)
                    picker = true
                }
        }
    }

    when (detail) {
        HIDDEN -> { RestoreRecommendations(library) { detail = null }; return }
        UPDATE -> { UpdateScreen { detail = null }; return }
        else -> Unit
    }
    RemoteHandler { key ->
        if (!saving) {
            message = null
            when (key) {
                Remote.BACK, Remote.LEFT -> upLevel()
                Remote.DOWN, Remote.UP -> {
                    val step = if (key == Remote.DOWN) 1 else -1
                    when {
                        picker -> cursor = (cursor + step).coerceIn(0, choices.lastIndex)
                        inside -> cursors[group] = rows[(rows.indexOf(item) + step).coerceIn(0, rows.lastIndex)]
                        else -> group = SettingsGroup.entries[(group.ordinal + step).coerceIn(0, SettingsGroup.entries.lastIndex)]
                    }
                }
                Remote.RIGHT, Remote.OK -> when {
                    group == SettingsGroup.ACCOUNT -> account()
                    !inside -> inside = true
                    !picker && (key == Remote.OK || item in listOf(SECTIONS,PINS,HIDDEN,UPDATE) ||
                        choices.isNotEmpty() && !(item == INDEX && library.flag("wikimediaIndex", false))) -> activate()
                    picker && key == Remote.OK -> applyChoice()
                }
                else -> Unit
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Base).padding(38.dp, 30.dp)) {
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(29.dp).background(Panel, CircleShape), contentAlignment = Alignment.Center) {
                Label("←", 20)
            }
            Spacer(Modifier.width(12.dp))
            Label(when {
                picker -> item.title
                inside -> group.title
                else -> "Настройки"
            }, 24, bold = true, modifier = Modifier.weight(1f))
            Label("Предпросмотр", 13, Muted)
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(37.dp)) {
            Column(Modifier.width(355.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                when {
                    picker -> choices.forEachIndexed { index, text ->
                        Option(text, cursor == index, selected == index)
                    }
                    inside -> rows.drop((rows.indexOf(item)-5).coerceIn(0,(rows.size-8).coerceAtLeast(0))).take(8).forEach { entry ->
                        SettingsRow(entry.title, entry, item == entry, entry.value(library))
                    }
                    else -> SettingsGroup.entries.forEach { entry ->
                        val icon = if (entry == SettingsGroup.EXTRA) UPDATE else entry.rows.first()
                        SettingsRow(entry.title, icon, group == entry, when {
                            entry == SettingsGroup.ACCOUNT -> if(library.signedIn) "✓" else "Войти"
                            entry != SettingsGroup.SPONSOR -> ""
                            library.mode == SkipMode.OFF && library.marks -> "Только метки"
                            else -> modeLabel(library.mode)
                        })
                    }
                }
                if (message != null) Label(message.orEmpty(), 15, Muted, lines = 2,
                    modifier = Modifier.padding(start = 12.dp, top = 7.dp))
            }
            SettingsPreview(library, item, if (picker) cursor else null, identity, identityLoading)
        }
    }
}

@Composable
private fun SettingsRow(title: String, item: Setting, active: Boolean, value: String) {
    val icon = when (item) {
        CLOCK, SECTIONS -> Icons.Default.Home
        MOTION, RESUME -> Icons.Default.PlayArrow
        PROFILE, ACCOUNT -> Icons.Default.AccountCircle
        PINS -> Icons.Default.Star
        RECORD -> Icons.AutoMirrored.Filled.List
        INDEX, SAVE_SEARCH -> Icons.Default.Search
        CLEAR_SEARCH, CLEAR_VIEWS -> Icons.Default.Delete
        ABOUT -> Icons.Default.Info
        SKIP, MARKS -> Icons.Default.CheckCircle
        HIDDEN -> Icons.Default.Lock
        CHAT, CHAT_SIZE, CHAT_ICONS, READ_SIZE, READ_AVATARS, RANK, READ_PAUSE -> Icons.AutoMirrored.Filled.List
        REPEAT, AHEAD -> Icons.Default.PlayArrow
        UPDATE, QUALITY, CAPTION_SIZE, DIRECT, LARGE, TIMEOUT -> Icons.Default.Settings
    }
    val tint = if (active) Base else White
    Row(Modifier.fillMaxWidth().height(46.dp).highlight(active)
        .background(if (active) White else Color.Transparent, Corner).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(19.dp), tint = tint)
        Label(title, 16, tint, active, modifier = Modifier.weight(1f))
        Label(value.ifEmpty { "›" }, if (value.isEmpty()) 22 else 14, if (active) Base else Muted)
    }
}
