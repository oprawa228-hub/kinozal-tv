package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun RestoreRecommendations(library: Library, back: () -> Unit) {
    var position by remember { mutableIntStateOf(0) }
    val authors = library.list("excluded")
    val rows = authors + library.list("hidden")
    val current = rows.getOrNull(position)
    RemoteHandler { key ->
        when (key) {
            Remote.BACK,Remote.LEFT -> back()
            Remote.UP,Remote.DOWN -> position = nextIndex(position,key,rows.size,1)
            Remote.OK -> if(current == null) back() else {
                library.toggle(if(current.kind == Kind.CHANNEL) "excluded" else "hidden", current)
                position = position.coerceAtMost((rows.size-2).coerceAtLeast(0))
            }
            else -> Unit
        }
    }
    Column(Modifier.fillMaxSize().background(Base).padding(38.dp,30.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Label("Скрытые видео и каналы",24,bold=true)
        if(current == null) {
            Label("Скрытых рекомендаций нет",17,Muted)
            Chip("Назад",true)
        } else Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
            Column(Modifier.width(454.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                val first = (position-4).coerceIn(0,(rows.size-8).coerceAtLeast(0))
                rows.drop(first).take(8).forEachIndexed { i,item ->
                    Option(item.title, position == first + i)
                }
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                if(current.kind == Kind.CHANNEL) {
                    Box(Modifier.fillMaxWidth().height(192.dp).background(Panel,Corner),contentAlignment = Alignment.Center) {
                        Avatar(current,85)
                    }
                } else Poster(current,Modifier.fillMaxWidth().aspectRatio(16f/9))
                Label(current.title,20,bold=true,lines=2)
                Label(if(current.kind == Kind.CHANNEL) "OK вернёт канал в рекомендации. Подписки и закрепления сохранятся."
                    else "OK вернёт видео в рекомендации.",16,Muted,lines=3)
            }
        }
    }
}
