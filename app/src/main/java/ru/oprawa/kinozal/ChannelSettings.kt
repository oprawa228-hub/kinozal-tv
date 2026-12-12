package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun HistoryPermission(reply: (Boolean) -> Unit) {
    var enable by remember { mutableStateOf(true) }
    RemoteHandler { key ->
        when(key) {
            Remote.LEFT,Remote.UP -> enable = true
            Remote.RIGHT,Remote.DOWN -> enable = false
            Remote.OK -> reply(enable)
            Remote.BACK -> reply(false)
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Base),contentAlignment = Alignment.Center) {
        Column(Modifier.width(640.dp).background(Panel,RoundedCornerShape(24.dp)).padding(38.dp),
            verticalArrangement = Arrangement.spacedBy(17.dp)) {
            Label("История YouTube",32,bold = true)
            Label("Отправлять в YouTube просмотренные ролики и позицию воспроизведения?",21,lines = 3)
            Label("Они смогут появляться на телефоне и других устройствах с тем же каналом. Решение можно изменить в настройках аккаунта.",17,Muted,lines = 4)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                Chip("Включить",enable)
                Chip("Оставить выключенной",!enable)
            }
        }
    }
}

private enum class AccountOption(val title: String) {
    HISTORY("История просмотров"), SEARCH("Поиск с аккаунтом"), CHECK("Проверить синхронизацию"),
    CLEAR("Очистить запросы сеанса"), SWITCH(""), QR("Сменить аккаунт по QR-коду"), LOGOUT("Отключить YouTube")
}
private data class AccountRow(val option: AccountOption, val target: AccountProfile? = null)

@Composable
internal fun ChannelSettings(h: HomeState, tv: TvAccount, back:()->Unit) {
    val profiles = h.profiles
    val current = profiles.singleOrNull { it.selected }?.identity ?: h.identity
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(AccountRow(AccountOption.HISTORY)) }
    var mode by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Job?>(null) }
    val busy = pending != null
    if(mode == 3) {
        AccountSync(current, tv, h.lib.searchSession.lastConfirmedQuery()) { mode = 0 }
        return
    }
    var failed by remember { mutableStateOf(false) }
    if(mode != 0) {
        AccountScreen(mode == 2,tv::login,tv::logout,current) { mode = 0 }
        return
    }
    val status by tv.historyStatus.collectAsState()
    val enabled = h.lib.flag("youtubeHistory",false)
    LaunchedEffect(tv,enabled) { if(enabled) tv.verifyHistory() }
    val choices = profiles.filterNot { it.selected }
    val search = h.lib.flag("youtubeSearch",false)
    // Keep OK on the same action if the list of channels arrives while navigating.
    val actions = buildList {
        add(AccountRow(AccountOption.HISTORY))
        add(AccountRow(AccountOption.SEARCH))
        add(AccountRow(AccountOption.CHECK))
        if(h.lib.searchSession.phrases.isNotEmpty()) add(AccountRow(AccountOption.CLEAR))
        choices.forEach { add(AccountRow(AccountOption.SWITCH,it)) }
        add(AccountRow(AccountOption.QR))
        add(AccountRow(AccountOption.LOGOUT))
    }
    val last = actions.lastIndex
    val focus = actions.indexOf(selected).coerceAtLeast(0)
    val option = actions[focus].option
    val target = actions[focus].target
    RemoteHandler { key ->
        if(busy && key == Remote.BACK) {
            pending?.cancel()
            back()
        } else if(!busy) when(key) {
            Remote.BACK,Remote.LEFT -> back()
            Remote.UP,Remote.DOWN -> {
                failed = false
                selected = actions[(focus + if(key == Remote.UP) -1 else 1).coerceIn(0,last)]
            }
            Remote.OK -> when {
                option == AccountOption.HISTORY -> {
                    h.lib.set("youtubeHistory",!enabled)
                    if(enabled) tv.resetHistory()
                }
                option == AccountOption.SEARCH -> h.lib.set("youtubeSearch",!search)
                option == AccountOption.CHECK -> mode = 3
                option == AccountOption.CLEAR -> {
                    h.lib.searchSession.clear()
                    h.search = SearchState()
                    selected = AccountRow(AccountOption.CHECK)
                }
                target != null -> {
                    failed = false
                    pending = scope.launch {
                        try {
                            if(!tv.selectProfile(target)) failed = true
                        } catch(e: CancellationException) { throw e }
                        catch(_: Exception) { failed = true }
                        finally { pending = null }
                    }
                }
                option == AccountOption.QR -> mode = 1
                option == AccountOption.LOGOUT -> mode = 2
            }
            else -> Unit
        }
    }
    Row(Modifier.fillMaxSize().background(Base).padding(horizontal=52.dp,vertical=35.dp),
        horizontalArrangement = Arrangement.spacedBy(38.dp),verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Label("Аккаунт YouTube",28,bold=true)
            Spacer(Modifier.height(7.dp))
            val first = (focus-4).coerceIn(0,(last-5).coerceAtLeast(0))
            for(i in first..minOf(first+5,last)) {
                val channel = actions[i].target?.identity
                val lit = i == focus
                Row(Modifier.fillMaxWidth().height(51.dp).highlight(lit)
                    .background(if(lit) White else Panel,Corner).padding(horizontal=15.dp),
                    verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                    if(channel != null) Avatar(channel.portrait(),29)
                    Label(channel?.name ?: actions[i].option.title,16,if(lit) Base else White,lit,modifier=Modifier.weight(1f))
                    if(i<2) {
                        val on = if(i==0) enabled else search
                        SettingSwitch(on,lit)
                    }
                }
            }
            if(last > 5) Label("${focus+1} из ${last+1}",14,Muted)
        }
        Column(Modifier.weight(1f).background(Brush.verticalGradient(listOf(Color(0xff24272e),Color(0xff141619))),
            RoundedCornerShape(24.dp)).padding(27.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            val person = target?.identity ?: current
            if(person != null) Avatar(person.portrait(),66)
            Label(if(target != null) "Переключиться на канал" else "Активный канал",15,Muted)
            Label(person?.name ?: if(h.identityLoading) "Получаем имя…" else "Аккаунт YouTube",24,bold=true,lines=2)
            if(person != null && person.handle.isNotEmpty() && person.handle != person.name) Label(person.handle,16,Muted)
            val note = when {
                busy -> "Проверяем выбранный канал…"
                failed -> "YouTube не подтвердил смену. Сохранён прежний канал. Можно войти заново по QR-коду."
                option == AccountOption.HISTORY && enabled -> status.label
                option == AccountOption.HISTORY -> "OprawaTube не отправляет просмотры и позиции в YouTube. Нажмите ОК, чтобы включить."
                option == AccountOption.SEARCH && search -> "Подтверждённые запросы идут в YouTube от этого канала. Их сохранение зависит от настроек YouTube."
                option == AccountOption.SEARCH -> "Нажмите ОК, чтобы искать от имени канала. YouTube может сохранить отправленные фразы в истории поиска."
                option == AccountOption.CHECK -> "Проверить доступ к подпискам, библиотеке и истории на YouTube. Данные в аккаунте не изменятся."
                option == AccountOption.CLEAR -> "Очистить поле поиска и фразы этого сеанса на ТВ. История на YouTube сохранится."
                target != null -> "Нажмите ОК, чтобы открыть подписки, историю и рекомендации этого канала."
                option == AccountOption.LOGOUT -> "Для повторного подключения потребуется подтверждение с телефона."
                else -> "Выберите нужный канал на телефоне, если Google предложит выбор. Текущий вход сохранится до подтверждения."
            }
            Label(note,16,Muted,lines=5)
        }
    }
}

internal fun AccountIdentity.portrait() = Film("me",name,name,kind=Kind.CHANNEL,thumb=avatar)
