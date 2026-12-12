package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal enum class SyncArea(val title: String, val feed: AccountFeed? = null) {
    CHANNELS("Каналы", AccountFeed.CHANNELS),
    VIDEOS("Новое в подписках", AccountFeed.SUBSCRIPTIONS),
    VIEWS("История просмотров", AccountFeed.HISTORY),
    SEARCH("История поиска"),
    LATER("Смотреть позже", AccountFeed.LATER),
    LIKED("Понравившиеся", AccountFeed.LIKED),
    LISTS("Плейлисты", AccountFeed.PLAYLISTS)
}

internal enum class SyncResult(val label: String) {
    FOUND("Данные получены"), MATCHED("Последний запрос найден"),
    NOT_LISTED("Последний запрос не найден"), EMPTY("Список пуст"),
    UNKNOWN("Нет доступных запросов"), LOGIN("Нужен повторный вход"),
    TIMEOUT("Ответ задерживается"), FAILED("Не удалось проверить")
}

internal fun searchSync(last: String?, remote: List<String>): SyncResult = when {
    remote.isEmpty() -> SyncResult.UNKNOWN
    last.isNullOrBlank() -> SyncResult.FOUND
    remote.any { it.trim().equals(last.trim(), ignoreCase = true) } -> SyncResult.MATCHED
    else -> SyncResult.NOT_LISTED
}

// Do not retain response bodies, channel identifiers, search text or per-video records.
internal suspend fun checkSync(
    check: suspend (SyncArea) -> SyncResult,
    limitMs: Long = 15_000,
    report: (SyncArea, SyncResult) -> Unit
) = coroutineScope {
    val slots = Semaphore(2)
    SyncArea.entries.forEach { area ->
        launch {
            slots.withPermit {
                val result = try {
                    withTimeoutOrNull(limitMs) { check(area) } ?: SyncResult.TIMEOUT
                } catch(e: CancellationException) { throw e }
                catch(e: LoginFailure) {
                    if(e.issue == LoginIssue.REVOKED) SyncResult.LOGIN else SyncResult.FAILED
                } catch(_: Exception) { SyncResult.FAILED }
                ensureActive()
                report(area, result)
            }
        }
    }
}

@Composable
internal fun AccountSync(person: AccountIdentity?, tv: TvAccount, last: String?, back: () -> Unit) {
    SyncReport(person, back) { report ->
        // Probing the directory must not invalidate cursors used in the open catalogue.
        val tabs = SubscriptionTabs()
        val revision = tv.version.value
        checkSync({ area ->
            if(revision != tv.version.value) throw CancellationException()
            val result = when {
                area == SyncArea.SEARCH -> searchSync(last, tv.recentSearches())
                area == SyncArea.VIEWS -> tv.historyPage().syncResult()
                else -> tv.fetchPage(checkNotNull(area.feed),null,tabs).syncResult()
            }
            if(revision != tv.version.value) throw CancellationException()
            result
        }, report = report)
    }
}

internal fun AccountPage.syncResult(): SyncResult = when {
    items.isNotEmpty() -> SyncResult.FOUND
    next != null -> SyncResult.FAILED
    else -> SyncResult.EMPTY
}

@Composable
internal fun SyncReport(person: AccountIdentity?, back: () -> Unit,
                        run: suspend ((SyncArea, SyncResult) -> Unit) -> Unit) {
    var pass by remember { mutableIntStateOf(0) }
    val results = remember(pass) { mutableStateMapOf<SyncArea, SyncResult>() }
    val done = results.size == SyncArea.entries.size
    LaunchedEffect(pass) { run { area, value -> results[area] = value } }
    RemoteHandler { key ->
        when(key) {
            Remote.BACK, Remote.LEFT -> back()
            Remote.OK -> if(done) pass++
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize().background(Base).padding(horizontal = 55.dp, vertical = 23.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Label("Синхронизация", 27, bold = true)
            Label(person?.handle?.ifBlank { null } ?: person?.name ?: "YouTube", 17, Muted, modifier = Modifier.weight(1f))
            Label(if(done) "ОК   Повторить" else "Проверяем…", 16, SettingsMint, true)
        }
        Label("Проверяем первые страницы списков выбранного канала. Изменений в аккаунте не будет.", 15, Muted, lines = 2)
        Column(Modifier.fillMaxWidth().weight(1f).background(Panel, Corner).padding(horizontal = 21.dp, vertical = 6.dp)) {
            SyncArea.entries.forEach { area ->
                val result = results[area]
                val color = when(result) {
                    SyncResult.FOUND, SyncResult.MATCHED -> SettingsMint
                    SyncResult.FAILED, SyncResult.TIMEOUT, SyncResult.LOGIN -> Color(0xffffb697)
                    else -> Muted
                }
                Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    Box(Modifier.size(8.dp).background(color,CircleShape))
                    Label(area.title,17,modifier = Modifier.weight(1f))
                    Label(result?.label ?: "…",16,color)
                }
            }
        }
        val note = when {
            SyncResult.LOGIN in results.values -> "Вернитесь в настройки аккаунта и войдите заново по QR-коду."
            SyncResult.UNKNOWN in results.values -> "YouTube не всегда возвращает историю поиска для ТВ. Запросы этого сеанса здесь не учитываются."
            else -> "Проверка показывает доступ к спискам. Новый просмотр или запрос может появиться с задержкой."
        }
        Label(note, 14, Muted, lines = 2)
    }
}
