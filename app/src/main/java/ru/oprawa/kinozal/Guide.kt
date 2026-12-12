package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun Playing(film: Film, home: HomeState, library: Library, guide: Boolean, show: (Boolean) -> Unit,
            play: (Film) -> Unit, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Base)) {
        Box(Modifier.fillMaxSize()) {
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
                TubePlayer(film,library,close,{show(true)},guide) { delta ->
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
            else NativePlayer(film,library,close, recommendationsVisible=guide) { show(true) }
        }
        if(guide) Guide(home,film,{ show(false) },play)
    }
}

private const val ACROSS = 4

internal fun moveInSuggestions(index: Int, key: Remote, size: Int): Int? = when {
    key == Remote.BACK || key == Remote.UP && index < ACROSS -> null
    size == 0 -> 0
    key == Remote.RIGHT -> (index+1).coerceAtMost(size-1)
    key == Remote.LEFT -> (index-1).coerceAtLeast(0)
    else -> nextIndex(index,key,size,ACROSS)
}

internal fun forPlayback(current: Film, suggestions: List<Film>): List<Film> =
    suggestions.filter { it.kind == Kind.VIDEO && !it.short && it.key != current.key }
        .distinctBy { it.key }.take(80)

internal fun relatedCards(response: JSONObject): List<Film> {
    val pivot = response.optJSONObject("pivot") ?: return emptyList()
    return parseAccountCollection(JSONObject().put("contents",pivot)).items
}

@Composable
fun Guide(h: HomeState, playing: Film, back: () -> Unit, play: (Film) -> Unit) {
    val fallback = remember(playing.key) {
        forPlayback(playing, h.picks() + h.grid() + listOfNotNull(h.featuredFilm.takeIf { h.hasHero }))
    }
    var items by remember(playing.key) { mutableStateOf(fallback) }
    var loading by remember { mutableStateOf(playing.youtube) }
    var index by remember { mutableIntStateOf(0) }
    var moved by remember { mutableStateOf(false) }
    val motion = h.lib.flag("motion")
    val reveal = remember { Animatable(if(motion) 0f else 1f) }
    LaunchedEffect(Unit) { if(motion) reveal.animateTo(1f,tween(185)) }
    LaunchedEffect(playing.key) {
        if(!playing.youtube) return@LaunchedEffect
        try {
            val related = withTimeoutOrNull(6200) {
                val result = publicVideoData(playing.id,false)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { relatedCards(result) }
            }.orEmpty().filterNot(h::muted)
            val fresh = forPlayback(playing,related + fallback)
            // Do not move a card under the remote once browsing starts.
            items = if(moved) forPlayback(playing,items + fresh) else fresh
            if(!h.connected) report("More videos related=${related.size} shown=${items.size}")
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* Already loaded recommendations remain available. */ }
        finally { loading = false }
    }
    UpperKeys { key ->
        when(key) {
            Remote.OK -> items.getOrNull(index)?.let(play)
            Remote.RIGHT,Remote.LEFT,Remote.DOWN,Remote.UP,Remote.BACK -> {
                if(items.isNotEmpty()) moved = true
                moveInSuggestions(index,key,items.size)?.let { index=it } ?: back()
            }
            else -> Unit
        }
    }
    val first = index / ACROSS * ACROSS
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }
        .background(Brush.verticalGradient(0f to Color.Transparent,.30f to Color.Transparent,
            .56f to Base.copy(.84f),.86f to Base.copy(.98f),1f to Base)),contentAlignment=Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().height(257.dp).graphicsLayer {
            translationY = (1f - reveal.value) * 55.dp.toPx()
        }.padding(horizontal=34.dp)) {
            Row(Modifier.fillMaxWidth().height(46.dp),verticalAlignment=Alignment.CenterVertically) {
                Label("Ещё видео",22,bold=true,modifier=Modifier.weight(1f))
                if(items.size>ACROSS) Label("${index+1}  /  ${items.size}",14,Muted)
            }
            if(items.isEmpty()) Label(if(loading) "Загружаем рекомендации…" else "Других видео пока нет",16,Muted)
            else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                repeat(ACROSS) { i ->
                    val f = items.getOrNull(first+i)
                    if(f == null) Spacer(Modifier.weight(1f))
                    else key(f.key) {
                        RichCard(CardDetails(h,f),index==first+i,h.lib,Modifier.weight(1f),overlay=true)
                    }
                }
            }
        }
    }
}
