package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun Playing(film: Film, home: HomeState, library: Library, guide: Boolean, show: (Boolean) -> Unit,
            play: (Film) -> Unit, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Base)) {
        Box(if(guide) Modifier.padding(top=50.dp,end=30.dp).align(Alignment.TopEnd).width(545.dp).aspectRatio(16f/9)
            else Modifier.fillMaxSize()) {
            if(film.youtube) {
                val shorts = remember(film.key) {
                    val current = when(home.area) {
                        Area.SEARCH -> home.search.results
                        Area.WITHIN -> home.within.results
                        else -> home.grid()
                    }
                    if(film.short) (current + home.online + film).filter { it.short }.distinctBy { it.id } else emptyList()
                }
                val nextPoster = if (film.short && library.flag("shortAhead") && !guide)
                    shorts.getOrNull(shorts.indexOfFirst { it.key == film.key } + 1) else null
                LaunchedEffect(nextPoster?.key) {
                    if(nextPoster != null) {
                        kotlinx.coroutines.delay(430)
                        prefetchPoster(nextPoster)
                    }
                }
                TubePlayer(film,library,close,{show(true)}) { delta ->
                    val index = shorts.indexOfFirst { it.key == film.key }
                    val next = shorts.getOrNull(index + delta)
                    if (next != null) {
                        val search = when(home.area) {
                            Area.SEARCH -> home.search
                            Area.WITHIN -> home.within
                            else -> null
                        }
                        if (search == null) {
                            val grid = home.grid()
                            home.select(grid, grid.indexOfFirst { it.key == next.key })
                        } else {
                            val at = search.results.indexOfFirst { it.key == next.key }
                            if (at >= 0) search.index = at
                        }
                        play(next)
                    }
                    next != null
                }
            }
            else NativePlayer(film,library,close) { show(true) }
        }
        if(guide) Guide(home,film,{ show(false) },play)
    }
}

internal fun moveInGuide(row: Int, key: Remote, size: Int, playing: Boolean): Int? =
    if (playing && key == Remote.UP && row == 0) null else nextIndex(row, key, size, 1)

@Composable
fun Guide(h: HomeState, playing: Film?, back: () -> Unit, play: (Film) -> Unit) {
    val items = remember { (listOfNotNull(playing,h.featuredFilm.takeIf { h.hasHero }) + h.grid() + h.picks()).distinctBy { it.key } }
    var index by remember { mutableIntStateOf(if(playing == null) indexFor(items,h.guideKey ?: h.grid().getOrNull(h.index())?.key,0) else 0) }
    val candidate = items[index]
    val offset = (index-3).coerceIn(0,(items.size-6).coerceAtLeast(0))
    UpperKeys { key ->
        when(key) {
            Remote.BACK,Remote.LEFT -> back()
            Remote.UP,Remote.DOWN -> moveInGuide(index,key,items.size,playing != null)?.let { index = it } ?: back()
            Remote.OK -> if(candidate.key == playing?.key) back() else {
                if (playing == null) h.guideKey = candidate.key
                play(candidate)
            }
            else -> Unit
        }
    }
    Row(if (playing==null) Modifier.fillMaxSize().background(Base) else Modifier.fillMaxSize()) {
        Column(Modifier.width(360.dp).padding(start=24.dp,top=18.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Label("Телегид",23,bold=true,modifier=Modifier.padding(start=8.dp,bottom=11.dp))
            items.drop(offset).take(6).forEachIndexed { i,f ->
                val focus = index == i+offset
                Row(Modifier.fillMaxWidth().height(73.dp).highlight(focus)
                    .background(if(focus) Panel else Color.Transparent, Corner).padding(6.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.width(107.dp)) { VideoCardCover(f,focus) }
                    Column(Modifier.padding(start=12.dp)) {
                        Label(f.title,15,White,true,2)
                        Label(f.author,13,Muted)
                    }
                }
            }
        }
        Column(Modifier.padding(start=25.dp,top=50.dp,end=30.dp)) {
            if(playing == null) Poster(candidate,Modifier.fillMaxWidth().aspectRatio(16f/9).clip(Corner),large=true)
            else Spacer(Modifier.fillMaxWidth().aspectRatio(16f/9))
            Spacer(Modifier.height(12.dp))
            Label(if(playing==null) candidate.author else "Сейчас играет  ·  ${playing.title}",14,Muted)
            Label(candidate.title,23,White,true,2,Modifier.padding(vertical=7.dp))
            Label(candidate.info.ifBlank { candidate.author },15,Muted,lines=3)
        }
    }
}

@Composable
private fun VideoCardCover(f: Film, focus: Boolean) {
    Poster(f,Modifier.fillMaxWidth().aspectRatio(16f/9).then(
        if(focus) Modifier.border(2.dp,White,Corner) else Modifier
    ).clip(Corner))
}
