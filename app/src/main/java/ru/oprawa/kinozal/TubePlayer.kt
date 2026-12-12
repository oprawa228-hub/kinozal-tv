package ru.oprawa.kinozal

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import android.os.Build

@Composable
internal fun TubePlayer(
    film: Film, library: Library, close: () -> Unit, guide: () -> Unit,
    recommendationsVisible: Boolean, openChannel: (Film) -> Unit, onPlaying: () -> Unit,
    preview: Boolean = false, shortHome: HomeState? = null, warm: ShortWarmup? = null,
    nextShort: Film? = null, switchTime: Long = 0L, switchShort: (Int) -> Boolean
) = key(film.key) {
    val audio = remember(library) { TrackPreferences(library.prefs).defaults().preferredAudio }
    val preferred = if (library.flag("directVideo",false)) TubeRoute.PREFER_DIRECT else TubeRoute.AUTO
    var route by remember { mutableStateOf(preferred) }
    var resolved by remember { mutableStateOf<TubePlayback?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(true) }
    val host = LocalActivity.current as MainActivity
    fun load(target: TubeRoute) { route = target; resolved = null; failure = null; retry++ }
    val source = resolved
    if (source != null) {
        val alternate = source.transport.recovery
        val renew: (suspend () -> LiveSource)? = if (source.transport.hls != null) {
            { renewLive(source.film.id) { resolveTube(film,TubeRoute.AUTO,library.qualityCap,audio) } }
        } else null
        NativePlayer(source.film, library, close, source, { load(preferred) }, switchShort,
            recover = alternate?.let { { load(it) } }, refreshLive = renew,
            recommendationsVisible = recommendationsVisible, openChannel = openChannel,
            onPlaying=onPlaying, guide = guide, preview=preview, shortHome=shortHome,
            warm=warm, nextShort=nextShort, switchTime=switchTime)
    } else {
        DisposableEffect(host) {
            host.onForeground = { visible = true }
            onDispose { host.onForeground = {} }
        }
        LaunchedEffect(visible,retry) {
            if (!visible || failure != null) return@LaunchedEffect
            val start = clockMs()
            try {
                val result = withTimeoutOrNull(25000) {
                    val key = ShortSourceKey(film.id,route,library.qualityCap,audio)
                    val prepared = if(film.short && retry == 0) warm?.take(key,start) else null
                    if(prepared != null && !library.signedIn) report("Shorts hit id=${film.id}")
                    prepared ?: resolveTube(film,route,key.cap,audio)
                }
                ensureActive()
                if (!visible) return@LaunchedEffect
                if (result != null) {
                    if(!library.signedIn) report("Tube ready id=${film.id} ms=${clockMs()-start} source=${result.transport.kind} live=${result.film.live} chapters=${result.chapters.size}")
                    resolved = result
                } else failure = "YouTube не ответил вовремя"
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) {
                if (e is VirtualMachineError || e is ThreadDeath) throw e
                ensureActive()
                val reason = tubeFailure(e,Build.VERSION.SDK_INT)
                if(!library.signedIn) report("Tube unavailable id=${film.id} cause=${e.javaClass.simpleName} reason=$reason")
                failure = if (film.live && (e is NoTubeStream || reason == "Это видео сейчас недоступно"))
                    "Прямой эфир сейчас недоступен" else reason
            }
        }
        if(!preview) RemoteHandler(pause = { visible = false }) { key ->
            when(key) {
                Remote.BACK -> close()
                Remote.OK -> if (failure != null) load(preferred)
                Remote.UP, Remote.DOWN -> if (film.short) switchShort(if (key == Remote.UP) -1 else 1)
                else -> Unit
            }
        }
        Box(Modifier.fillMaxSize().background(Base)) {
            if(film.short) ShortStill(film) else Poster(film, Modifier.fillMaxSize(), large = true)
            if(preview || film.short && failure == null) return@Box
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                Color.Black.copy(alpha=.28f),Color.Black.copy(alpha=.97f)))))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.83f).padding(42.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label(film.author,17,Muted)
                Label(film.title,28,bold=true,lines=2)
                if (failure != null) {
                    Label(failure.orEmpty(),18)
                    Chip("Повторить",true)
                } else Label(when {
                    route == TubeRoute.ONLY_DIRECT || route == TubeRoute.ONLY_HLS -> "Пробуем другой формат…"
                    film.live -> "Открываем эфир…"
                    else -> "Открываем видео…"
                },16,Muted)
            }
        }
    }
}
