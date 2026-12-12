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
import org.schabi.newpipe.extractor.exceptions.*

@Composable
internal fun TubePlayer(
    film: Film, library: Library, close: () -> Unit, guide: () -> Unit,
    switchShort: (Int) -> Boolean
) = key(film.key) {
    var resolved by remember { mutableStateOf<TubePlayback?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(true) }
    val host = LocalActivity.current as MainActivity
    fun reload() { resolved = null; failure = null; retry++ }
    val source = resolved
    if (source != null) {
        NativePlayer(source.film, library, close, source, ::reload, switchShort, guide)
    } else {
        DisposableEffect(host) {
            host.onForeground = { visible = true }
            onDispose { host.onForeground = {} }
        }
        LaunchedEffect(visible,retry) {
            if (!visible || failure != null) return@LaunchedEffect
            val start = clockMs()
            try {
                val result = withTimeoutOrNull(25000) { resolveTube(film) }
                ensureActive()
                if (result != null) {
                    report("Tube ready id=${film.id} ms=${clockMs()-start} live=${result.film.live} chapters=${result.chapters.size}")
                    resolved = result
                } else failure = "YouTube не ответил вовремя"
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) {
                if (e is VirtualMachineError || e is ThreadDeath) throw e
                report("Tube unavailable id=${film.id} cause=${e.javaClass.simpleName}")
                failure = when(e) {
                    is ContentNotAvailableException -> "Это видео сейчас недоступно"
                    is ReCaptchaException -> "YouTube запросил подтверждение доступа"
                    is java.net.UnknownHostException -> "Нет соединения с YouTube"
                    else -> "Не удалось открыть поток YouTube"
                }
            }
        }
        RemoteHandler(pause = { visible = false }) { key ->
            when(key) {
                Remote.BACK -> close()
                Remote.OK -> if (failure != null) reload()
                Remote.UP, Remote.DOWN -> if (film.short) switchShort(if (key == Remote.UP) -1 else 1)
                else -> Unit
            }
        }
        Box(Modifier.fillMaxSize().background(Base)) {
            Poster(film, Modifier.fillMaxSize(), large = true)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                Color.Black.copy(alpha=.28f),Color.Black.copy(alpha=.97f)))))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.83f).padding(42.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label(film.author,17,Muted)
                Label(film.title,28,bold=true,lines=2)
                if (failure != null) {
                    Label(failure.orEmpty(),18)
                    Chip("Повторить",true)
                } else Label(if(film.live) "Открываем эфир…" else "Открываем видео…",16,Muted)
            }
        }
    }
}
