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
    var upcoming by remember { mutableStateOf(film.scheduledAt.takeIf { it > 0 }?.let { UpcomingLive(it,film) }) }
    // A cached catalogue date can outlive the stream. Only /player confirms the wait.
    var confirmedWait by remember { mutableStateOf(false) }
    var intent by remember { mutableStateOf(BroadcastIntent.initial(film)) }
    var offer by remember { mutableStateOf<BroadcastOffer?>(null) }
    var interruptions by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val loadingSince = remember(preview,retry) {
        if (film.short && !preview) switchTime.takeIf { retry == 0 && it > 0 } ?: clockMs() else null
    }
    var visible by remember { mutableStateOf(true) }
    val host = LocalActivity.current as MainActivity
    var recoveryPosition by remember { mutableStateOf<Long?>(null) }
    fun load(target: TubeRoute, next: BroadcastIntent = intent) {
        warm?.discard(film.id)
        route = target
        intent = next
        resolved = null
        failure = null
        offer = null
        checking = true
        retry++
    }
    val source = resolved
    if (source != null) {
        val alternate = source.transport.recovery
        val renew: (suspend () -> LiveSource)? = if (source.transport.hls != null) {
            { renewLive(source.film.id) { resolveTube(source.film,TubeRoute.AUTO,library.qualityCap,audio) } }
        } else null
        NativePlayer(source.film, library, close, source, { at ->
            recoveryPosition = at
            load(preferred,BroadcastIntent.initial(source.film))
        }, switchShort,
            recover = alternate?.let { target -> { at -> recoveryPosition = at; load(target) } },
            recoveryPosition = recoveryPosition, refreshLive = renew,
            onArchive = {
                recoveryPosition = null
                load(preferred,BroadcastIntent.CHECK_ARCHIVE)
            },
            recommendationsVisible = recommendationsVisible, openChannel = openChannel.takeUnless { library.isolatedLesson },
            onPlaying=onPlaying, guide = guide, preview=preview, shortHome=shortHome,
            warm=warm, nextShort=nextShort, switchTime=switchTime, shortLoadingSince=loadingSince)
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
        val choice = offer
        LaunchedEffect(visible,checking,waiting,failure,interruptions) {
            if (waiting == null || !visible || checking || failure != null || preview || choice != null)
                return@LaunchedEffect
            delay(nextBroadcastCheck(waiting.at,System.currentTimeMillis(),interruptions))
            if (!checking && visible && upcoming === waiting && resolved == null) load(preferred)
        }
        LaunchedEffect(visible,retry) {
            if (!visible || failure != null || choice != null) return@LaunchedEffect
            checking = true
            val start = clockMs()
            val attempt = retry
            fun current() = visible && retry == attempt && host.lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            fun failed(error: Throwable?, reason: String) {
                val next = if (waiting != null && intent == BroadcastIntent.LIVE)
                    waitingRetry(error, interruptions, confirmedWait) else null
                if (next != null) interruptions = next
                else failure = reason
            }
            try {
                val key = ShortSourceKey(film.id,route,library.qualityCap,audio)
                val reusable = film.short && retry == 0 && !film.live && film.scheduledAt == 0L &&
                    warm != null && library.shortAhead
                val result = withTimeoutOrNull(25000) {
                    val prepared = if(reusable) warm.take(key,start) else null
                    if(prepared != null && !library.signedIn && !library.isolatedLesson) report("Shorts hit id=${film.id}")
                    val card = if (intent == BroadcastIntent.REPLAY || intent == BroadcastIntent.CHECK_ARCHIVE)
                        film.copy(live = false, replay = true, scheduledAt = 0, short = false)
                    else film
                    prepared ?: resolveTube(card,route,key.cap,audio)
                }
                ensureActive()
                if (!current()) return@LaunchedEffect
                if (result != null) {
                    offer = broadcastOffer(film.id,intent,result.film)
                    upcoming = null
                    confirmedWait = false
                    interruptions = 0
                    if (offer != null) {
                        recoveryPosition = null
                        return@LaunchedEffect
                    }
                    if(!library.signedIn && !library.isolatedLesson) report("Tube ready id=${film.id} ms=${clockMs()-start} source=${result.transport.kind} live=${result.film.live} chapters=${result.chapters.size}")
                    if (reusable) warm.resolved(key,result,start)
                    resolved = result
                } else failed(null,"YouTube не ответил вовремя")
            } catch (e: CancellationException) { throw e }
            catch (e: UpcomingLive) {
                ensureActive()
                if (!current()) return@LaunchedEffect
                upcoming = e
                confirmedWait = true
                intent = BroadcastIntent.LIVE
                interruptions = 0
                recoveryPosition = null
                if (!library.signedIn && !library.isolatedLesson) report("Tube upcoming id=${film.id} hasDate=${e.at > 0}")
            }
            catch (e: Throwable) {
                if (e is VirtualMachineError || e is ThreadDeath) throw e
                ensureActive()
                if (!current()) return@LaunchedEffect
                if (archiveUnavailable(e,film.id,intent)) {
                    upcoming = null
                    confirmedWait = false
                    intent = BroadcastIntent.CHECK_ARCHIVE
                    failure = "Запись эфира сейчас недоступна"
                    return@LaunchedEffect
                }
                val reason = tubeFailure(e,Build.VERSION.SDK_INT)
                if(!library.signedIn && !library.isolatedLesson) report("Tube unavailable id=${film.id} cause=${e.javaClass.simpleName} reason=$reason")
                failed(e, if (intent == BroadcastIntent.LIVE && (e is NoTubeStream || reason == "Это видео сейчас недоступно"))
                    "Прямой эфир сейчас недоступен" else reason)
            } finally { if (attempt == retry) checking = false }
        }
        if(!preview) RemoteHandler(pause = { visible = false }) { key ->
            when(key) {
                Remote.BACK -> close()
                Remote.OK -> if (visible && !checking && (failure != null || waiting != null || choice != null)) {
                    interruptions = 0
                    load(preferred,choice?.intent ?: intent)
                }
                Remote.UP, Remote.DOWN -> if (film.short) switchShort(if (key == Remote.UP) -1 else 1)
                else -> Unit
            }
        }
        val card = waiting?.card ?: film
        Box(Modifier.fillMaxSize().background(Base)) {
            if(film.short) ShortStill(film) else Poster(card, Modifier.fillMaxSize(), large = true)
            if (loadingSince != null && visible && failure == null && waiting == null && !host.night.active)
                ShortLoading(loadingSince,library.flag("motion"))
            if(preview || film.short && failure == null) return@Box
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                Color.Black.copy(alpha=.28f),Color.Black.copy(alpha=.97f)))))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.83f).padding(42.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label(card.author.ifBlank { film.author },17,Muted)
                Label(card.title.ifBlank { film.title },28,bold=true,lines=2)
                if (choice != null) {
                    Label(choice.message,19,SettingsMint,true)
                    Chip(choice.button,true)
                } else if (failure != null) {
                    Label(failure.orEmpty(),18)
                    Chip(if (intent == BroadcastIntent.CHECK_ARCHIVE) "Проверить ещё раз" else "Повторить",true)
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
                    if (interruptions > 0 && !checking) Label("Проверим ещё раз автоматически",16,Muted)
                    Chip(if (checking) "Проверяем…" else "Проверить сейчас",true)
                } else Label(when {
                    route == TubeRoute.ONLY_DIRECT || route == TubeRoute.ONLY_HLS -> "Пробуем другой формат…"
                    intent == BroadcastIntent.CHECK_ARCHIVE -> "Проверяем запись…"
                    intent == BroadcastIntent.REPLAY -> "Открываем запись…"
                    intent == BroadcastIntent.LIVE -> "Открываем эфир…"
                    else -> "Открываем видео…"
                },16,Muted)
            }
        }
    }
}
