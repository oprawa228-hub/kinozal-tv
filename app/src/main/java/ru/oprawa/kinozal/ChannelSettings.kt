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

@Composable
internal fun ChannelSettings(h: HomeState, tv: TvAccount, back:()->Unit) {
    val profiles = h.profiles
    val current = profiles.singleOrNull { it.selected }?.identity ?: h.identity
    val scope = rememberCoroutineScope()
    var cursor by remember(profiles) { mutableIntStateOf(0) }
    var mode by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Job?>(null) }
    val busy = pending?.isActive == true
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
    val last = choices.size + 3
    val focus = cursor.coerceIn(0,last)
    val target = choices.getOrNull(focus-2)
    RemoteHandler { key ->
        if(busy && key == Remote.BACK) {
            pending?.cancel()
            back()
        } else if(!busy) when(key) {
            Remote.BACK,Remote.LEFT -> back()
            Remote.UP,Remote.DOWN -> {
                failed = false
                cursor = (focus + if(key == Remote.UP) -1 else 1).coerceIn(0,last)
            }
            Remote.OK -> when {
                focus == 0 -> {
                    h.lib.set("youtubeHistory",!enabled)
                    if(enabled) tv.resetHistory()
                }
                focus == 1 -> h.lib.set("youtubeSearch",!search)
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
                focus == last-1 -> mode = 1
                focus == last -> mode = 2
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
                val channel = choices.getOrNull(i-2)?.identity
                val lit = i == focus
                Row(Modifier.fillMaxWidth().height(51.dp).highlight(lit)
                    .background(if(lit) White else Panel,Corner).padding(horizontal=15.dp),
                    verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                    if(channel != null) Avatar(channel.portrait(),29)
                    val title = when(i) {
                        0 -> "История просмотров"
                        1 -> "Поиск с аккаунтом"
                        last-1 -> "Сменить аккаунт по QR-коду"
                        last -> "Отключить YouTube"
                        else -> checkNotNull(channel).name
                    }
                    Label(title,16,if(lit) Base else White,lit,modifier=Modifier.weight(1f))
                    if(i<2) {
                        val on = if(i==0) enabled else search
                        Label(if(on) "Вкл" else "Выкл",15,if(lit) Panel else Muted)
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
                focus == 0 && enabled -> status.label
                focus == 0 -> "Кинозал не отправляет просмотры и позиции в YouTube. Нажмите ОК, чтобы включить."
                focus == 1 && search -> "Подтверждённые запросы идут в YouTube от этого канала. Их сохранение зависит от настроек YouTube."
                focus == 1 -> "Нажмите ОК, чтобы искать от имени канала. YouTube может сохранить отправленные фразы в истории поиска."
                target != null -> "Нажмите ОК, чтобы открыть подписки, историю и рекомендации этого канала."
                focus == last -> "Для повторного подключения потребуется подтверждение с телефона."
                else -> "Выберите нужный канал на телефоне, если Google предложит выбор. Текущий вход сохранится до подтверждения."
            }
            Label(note,16,Muted,lines=5)
        }
    }
}

private fun AccountIdentity.portrait() = Film("me",name,name,kind=Kind.CHANNEL,thumb=avatar)
