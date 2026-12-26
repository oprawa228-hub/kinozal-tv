package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun ContextMenu(h: HomeState, play: (Film) -> Unit) {
    val popup = h.popup ?: return
    val f = popup.film
    val lib = h.lib
    val signedIn = lib.signedIn
    val showReason = !signedIn && popup.why
    val channel = f.channel()
    val home = h.page == Page.HOME
    val history = h.page == Page.LIBRARY && h.shelf == 0
    var undo by remember(f.key,signedIn) { mutableStateOf<Pair<String,Film>?>(null) }
    fun finish() { h.popup = null }
    val buttons = if(signedIn && f.kind == Kind.VIDEO) menuAccountActions(f) else emptyList()
    var pending by remember(h,f.key) { mutableStateOf<AccountAction?>(null) }
    pending?.let { target ->
        ConfirmYouTubeAction(h,f,target) { sent ->
            pending = null
            if(sent) finish()
        }
        return
    }
    fun toggle(list:String) { lib.toggle(list,f); finish() }
    fun hide(list:String, entry:Film) {
        lib.toggle(list,entry)
        h.popup = popup.copy(index = 0)
        undo = list to entry
    }
    val commands = linkedMapOf<String,()->Unit>()
    if (signedIn || f.kind != Kind.VIDEO) {
        when (f.kind) {
            Kind.VIDEO -> {
                val resume = lib.start(f) > 0
                commands[if(resume) "Продолжить" else "Смотреть"] = { finish(); play(f) }
                if(resume) commands["Начать сначала"] = { finish(); play(f.copy(remotePosition = 0)) }
            }
            Kind.CHANNEL -> commands["Открыть канал"] = { finish(); h.openCollection(f) }
            Kind.PLAYLIST -> commands["Открыть плейлист"] = { finish(); h.openCollection(f) }
        }
        if (f.kind != Kind.CHANNEL && channel != null && h.page != Page.COLLECTION) {
            commands["Открыть канал"] = { finish(); h.openCollection(channel) }
        }
        for (button in buttons) commands[button.label] = { pending = button }
    } else if(undo != null) {
        commands["Вернуть"] = {
            val (key,item) = undo!!
            lib.toggle(key,item)
            finish()
        }
        commands["Готово"] = { if(h.featuredFilm.key==f.key) h.home(); finish() }
    } else if(showReason) commands["Понятно"] = { h.popup = popup.copy(why=false) }
    else if(!popup.extra) {
        if(history) {
            commands["Убрать из истории"] = { toggle("history") }
            if(lib.start(f)>0) commands["Начать заново"] = { lib.restart(f); finish(); play(f) }
        }
        commands[if(lib.has("later",f)) "Убрать из отложенных" else "Смотреть позже"] = { toggle("later") }
        if(home) commands["Не интересно"] = { hide("hidden",f) }
        if(channel!=null && h.page!=Page.COLLECTION) commands["Открыть канал"] = { finish(); h.openCollection(channel) }
        commands["Ещё"] = { h.popup = Popup(f,true) }
    } else {
        commands[if(lib.has("saved",f)) "Убрать из сохранённых" else "В сохранённые"] = { toggle("saved") }
        if(channel!=null) {
            commands[if(lib.isPinned(channel.id)) "Открепить канал" else "Закрепить канал"] = { lib.toggle("pins",channel);finish() }
            commands[if(lib.has("subscriptions",channel)) "Отписаться" else "Подписаться"] = { lib.toggle("subscriptions",channel);finish() }
        }
        if(home) {
            commands["Почему этот ролик?"] = { h.popup = popup.copy(why = true) }
            if(channel!=null) commands["Не советовать канал"] = { hide("excluded",channel) }
        }
    }
    val index = if(showReason) 0 else popup.index.coerceIn(0,commands.size-1)
    UpperKeys { key ->
        if (lib.signedIn != signedIn) {
            finish()
            return@UpperKeys
        }
        when(key) {
            Remote.BACK,Remote.LEFT -> when {
                signedIn -> finish()
                undo!=null -> commands["Готово"]?.invoke()
                showReason -> h.popup = popup.copy(why=false)
                popup.extra -> h.popup = Popup(f,index=if(history) 2 else 3)
                else -> finish()
            }
            Remote.OK -> commands.values.elementAt(index).invoke()
            Remote.UP,Remote.DOWN -> if(!showReason) h.popup = popup.copy(index = nextIndex(index,key,commands.size,1))
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(.64f)).padding(end=34.dp),contentAlignment=Alignment.CenterEnd) {
        Column(Modifier.width(384.dp).background(Color(0xff191b1d),Corner).padding(18.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Poster(f,Modifier.width(100.dp).aspectRatio(16f/9))
                Column(Modifier.padding(start=12.dp)) { Label(f.title,15,White,true,5);Label(f.author,13,Muted) }
            }
            Spacer(Modifier.height(9.dp))
            if(showReason) Label(h.reason(f),16,lines=4)
            if(undo!=null) Label("Скрыто из рекомендаций",15,Muted)
            commands.keys.forEachIndexed { i,title -> Option(title,i==index) }
        }
    }
}
