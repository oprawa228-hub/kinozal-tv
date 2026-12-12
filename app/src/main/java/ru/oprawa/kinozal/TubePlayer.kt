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
    var upcoming by remember { mutableStateOf<UpcomingLive?>(null) }
    var checking by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(true) }
    val host = LocalActivity.current as MainActivity
    fun load(target: TubeRoute) { route = target; resolved = null; failure = null; checking = true; retry++ }
    var recoveryPosition by remember { mutableStateOf<Long?>(null) }
    val source = resolved
    if (source != null) {
        val alternate = source.transport.recovery
        val renew: (suspend () -> LiveSource)? = if (source.transport.hls != null) {
            { renewLive(source.film.id) { resolveTube(film,TubeRoute.AUTO,library.qualityCap,audio) } }
        } else null
        NativePlayer(source.film, library, close, source, { at -> recoveryPosition = at; load(preferred) }, switchShort,
            recover = alternate?.let { target -> { at -> recoveryPosition = at; load(target) } },
            recoveryPosition = recoveryPosition, refreshLive = renew,
            recommendationsVisible = recommendationsVisible, openChannel = openChannel,
            onPlaying=onPlaying, guide = guide, preview=preview, shortHome=shortHome,
            warm=warm, nextShort=nextShort, switchTime=switchTime)
    } else {
        DisposableEffect(host) {
            val lifecycle = host.lifecycle
            val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
                visible = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        val waiting = upcoming
        LaunchedEffect(visible,checking,waiting,failure) {
            if (waiting == null || !visible || checking || failure != null || preview) return@LaunchedEffect
            delay(recheckBroadcast(waiting.at,System.currentTimeMillis()))
            if (!checking) load(preferred)
        }
        LaunchedEffect(visible,retry) {
            if (!visible || failure != null) return@LaunchedEffect
            checking = true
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
            catch (e: UpcomingLive) {
                ensureActive()
                upcoming = e
                if (!library.signedIn) report("Tube upcoming id=${film.id} hasDate=${e.at > 0}")
            }
            catch (e: Throwable) {
                if (e is VirtualMachineError || e is ThreadDeath) throw e
                ensureActive()
                val reason = tubeFailure(e,Build.VERSION.SDK_INT)
                if(!library.signedIn) report("Tube unavailable id=${film.id} cause=${e.javaClass.simpleName} reason=$reason")
                failure = if (film.live && (e is NoTubeStream || reason == "Это видео сейчас недоступно"))
                    "Прямой эфир сейчас недоступен" else reason
            } finally { checking = false }
        }
        if(!preview) RemoteHandler(pause = { visible = false }) { key ->
            when(key) {
                Remote.BACK -> close()
                Remote.OK -> if (!checking && (failure != null || waiting != null)) load(preferred)
                Remote.UP, Remote.DOWN -> if (film.short) switchShort(if (key == Remote.UP) -1 else 1)
                else -> Unit
            }
        }
        val card = waiting?.card ?: film
        Box(Modifier.fillMaxSize().background(Base)) {
            if(film.short) ShortStill(film) else Poster(card, Modifier.fillMaxSize(), large = true)
            if(preview || film.short && failure == null) return@Box
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                Color.Black.copy(alpha=.28f),Color.Black.copy(alpha=.97f)))))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.83f).padding(42.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label(card.author.ifBlank { film.author },17,Muted)
                Label(card.title.ifBlank { film.title },28,bold=true,lines=2)
                if (failure != null) {
                    Label(failure.orEmpty(),18)
                    Chip("Повторить",true)
                } else if (waiting != null) {
                    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                    LaunchedEffect(visible,waiting.at) {
                        while (visible && isActive) {
                            now = System.currentTimeMillis()
                            if (waiting.at <= now) break
                            delay(if (waiting.at-now > 3_600_000) 30_000 else 1000)
                        }
                    }
                    Label(broadcastStart(waiting.at,now),19,SettingsMint,true)
                    Chip(if (checking) "Проверяем…" else "Проверить сейчас",true)
                } else Label(when {
                    route == TubeRoute.ONLY_DIRECT || route == TubeRoute.ONLY_HLS -> "Пробуем другой формат…"
                    film.live || film.scheduledAt > 0 -> "Открываем эфир…"
                    else -> "Открываем видео…"
                },16,Muted)
            }
        }
    }
}
