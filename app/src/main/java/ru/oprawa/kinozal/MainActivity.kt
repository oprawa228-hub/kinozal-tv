package ru.oprawa.kinozal

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import java.util.Locale

fun report(message: String) { Log.i("Kinozal", message) }
fun clockMs() = SystemClock.elapsedRealtime()
fun stamp(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s/3600, s/60%60, s%60)
    else "%d:%02d".format(Locale.ROOT, s/60, s%60)
}

internal val LocalLibrary = staticCompositionLocalOf<Library> { error("Missing profile") }

enum class Remote { LEFT, RIGHT, UP, DOWN, OK, HOLD, BACK, PLAY, PAUSE, TOGGLE }
internal fun catalogScene(playing: Boolean, shorts: Boolean, area: Area) =
    !playing && !shorts && area != Area.SEARCH && area != Area.FIND && area != Area.WITHIN

open class MainActivity : ComponentActivity() {
    internal val night = NightScreen()
    internal val inputs = mutableListOf<InputTarget>()
    var webKeys = false
    var upperLayer: ((Remote) -> Unit)? = null
    private fun route(key: Remote) { (upperLayer ?: inputs.lastOrNull()?.handle)?.invoke(key) }
    private val playerInput get() = if (webKeys || upperLayer != null) null else inputs.lastOrNull()?.player
    private val seekHold = PlayerHold()
    private val shelfHold = ShelfHold()
    private val seekPulse = object : Runnable {
        override fun run() {
            if (seekHold.repeat(playerInput, SystemClock.uptimeMillis())) {
                window.decorView.postDelayed(this,PlayerHold.INTERVAL)
            }
        }
    }

    private fun stopSeeking() {
        if (seekHold.repeating) window.decorView.removeCallbacks(seekPulse)
        seekHold.cancel()
    }
    var shortSpeed: ((Boolean) -> Unit)? = null
    private var rightTarget: ((Boolean) -> Unit)? = null
    private var accelerating = false
    private val accelerate = Runnable {
        if (rightTarget != null && rightTarget === shortSpeed) {
            accelerating = true
            rightTarget?.invoke(true)
        }
    }
    private fun releaseRight(allowStep: Boolean) {
        window.decorView.removeCallbacks(accelerate)
        val current = rightTarget
        rightTarget = null
        if(current != null && current === shortSpeed) {
            if(accelerating) current(false) else if(allowStep) route(Remote.RIGHT)
        }
        accelerating = false
    }
    private var held = false
    private var centerDown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the window's normal dispatch chain for IME, accessibility and system keys.
        val next = checkNotNull(window.callback)
        window.callback = object : android.view.Window.Callback by next {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                handleRemote(event) || next.dispatchKeyEvent(event)
        }
        // Never bootstrap a profile, sign-in or a catalogue for a Tabs request.
        if (this is TabLessonActivity) {
            showLesson { stopSeeking(); if (!night.wake()) route(Remote.BACK) }
            return
        }
        if (lessonAction(intent.action)) { finish(); return }
        val account = getSharedPreferences("selected", MODE_PRIVATE)
        val tv = TvAccount(this)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
            if(event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) tv.close()
        })
        setCatalogContent { uhd ->
            MaterialTheme {
                var profile by remember { mutableIntStateOf(account.getInt("profile",0)) }
                val channelGeneration by tv.version.collectAsState()
                key(profile, channelGeneration) {
                    val connected = remember { tv.connected }
                    val library = remember { Library(this,profile,connected) }
                    val density = LocalDensity.current
                    val textScale = if (library.flag("bigText",false)) 1.15f else 1f
                    fun switchProfile(index: Int) {
                        account.edit().putInt("profile",index).apply()
                        profile = index
                    }
                    var current by remember { mutableStateOf<Film?>(null) }
                    var guide by remember { mutableStateOf(false) }
                    val home = rememberSearchHome(library)
                    val film = current
                    // A channel opened over a paused player owns its own focus and feed. Keep
                    // the original HomeState alive so Back never loses a search or a playlist.
                    var channelPanel by remember { mutableStateOf<HomeState?>(null) }
                    var origin by remember { mutableStateOf<HomeState?>(null) }
                    val active = origin ?: home
                    val shorts = film == null && shortScreen(active,tv)
                    val scale = uhd?.densityScale(catalogScene(film != null, shorts, active.area)) ?: 1f
                    CompositionLocalProvider(LocalLibrary provides library,
                        LocalTvAccount provides tv,
                        LocalUhdCatalog provides (scale == 2f),
                        LocalUhdSlides provides (if (scale == 2f) uhd?.slides else null),
                        LocalDensity provides Density(density.density * scale, density.fontScale * textScale)) {
                        fun close() {
                            channelPanel = null
                            guide = false
                            current = null
                        }
                        fun showChannel(owner: Film) {
                            if (owner.kind != Kind.CHANNEL || !Resource(owner.kind,owner.id).valid) return
                            guide = false
                            channelPanel = HomeState(library).apply {
                                openCollection(owner)
                                leavePlayerChannel = { channelPanel = null }
                            }
                        }
                        BackHandler { stopSeeking(); if (!night.wake()) route(Remote.BACK) }
                        DisposableEffect(film) {
                            if (film != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            onDispose {
                                night.reset()
                                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            }
                        }
                        var askHistory by remember { mutableStateOf(connected && !library.prefs.contains("youtubeHistory")) }
                        if(askHistory) HistoryPermission { enable ->
                            library.set("youtubeHistory",enable)
                            askHistory = false
                        } else {
                            val warm = rememberShortWarmup(library)
                            LaunchedEffect(film?.short) { if(film?.short != true) warm.clear() }
                            if (film == null) {
                                if (shorts)
                                    ShortsDeck(active,tv,::showChannel)
                                else Home(active, library, ::switchProfile, tv) { current = it }
                            } else key(film.key) {
                                Playing(film, active, library, guide, { guide = it },
                                    { guide = false; current = it }, close = ::close, openChannel = ::showChannel,
                                    warm = warm)
                            }
                            channelPanel?.let { panel ->
                                Home(panel, library, ::switchProfile, tv) { next ->
                                    if (next.key != film?.key) {
                                        panel.leavePlayerChannel = { origin = null }
                                        origin = panel
                                        current = next
                                    }
                                    channelPanel = null
                                }
                            }
                            // Cover subtitles, chat, clock, notices and even source retries.
                            // The Media3 surface and audio session stay attached underneath.
                            if (film != null && night.active) Box(Modifier.fillMaxSize().background(Color.Black))
                        }
                    }
                }
            }
        }
    }

    override fun onPause() {
        shelfHold.cancel()
        night.reset()
        stopSeeking()
        releaseRight(false)
        inputs.lastOrNull()?.pause?.invoke()
        held = false
        centerDown = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            shelfHold.cancel()
            stopSeeking()
            releaseRight(false)
            centerDown = false
            held = false
        }
    }

    private fun handleRemote(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        if (first) stopSeeking()
        if (night.consume(event.keyCode,down,event.repeatCount)) return true
        if (seekHold.owns(event.keyCode)) {
            if (!down) stopSeeking()
            return true
        }
        if (webKeys && event.keyCode != KeyEvent.KEYCODE_BACK) return false
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if(down && event.repeatCount == 0 && upperLayer == null && shortSpeed != null) {
                rightTarget = shortSpeed
                window.decorView.postDelayed(accelerate,500L)
                return true
            }
            if (rightTarget != null) {
                if (!down) releaseRight(!event.isCanceled)
                return true
            }
        }
        if (first && seekHold.start(event.keyCode,playerInput,SystemClock.uptimeMillis())) {
            if (seekHold.repeating) window.decorView.postDelayed(seekPulse,PlayerHold.DELAY)
            return true
        }
        val cmd = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && event.repeatCount == 0) { held = false; centerDown = true }
                if (down && centerDown && !held && (event.isLongPress || event.eventTime - event.downTime >= 500)) {
                    held = true
                    route(Remote.HOLD)
                }
                if (!down) {
                    if (centerDown && !held && !event.isCanceled) route(if(event.eventTime - event.downTime >= 500) Remote.HOLD else Remote.OK)
                    centerDown = false
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> Remote.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Remote.RIGHT
            KeyEvent.KEYCODE_DPAD_DOWN -> Remote.DOWN
            KeyEvent.KEYCODE_DPAD_UP -> Remote.UP
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> Remote.TOGGLE
            KeyEvent.KEYCODE_MEDIA_PAUSE -> Remote.PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY -> Remote.PLAY
            else -> return false
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            val shelf = inputs.lastOrNull()?.shelf?.takeIf { upperLayer == null && it.area == Area.WALL && it.popup == null }
            if (first && shelf != null) shelfHold.begin(cmd,event.downTime)
            else if (!down || shelf == null) shelfHold.cancel()
            else if (shelfHold.step(cmd,event.downTime,event.eventTime)) shelf.repeatWithinShelf(cmd)
        } else if (first) shelfHold.cancel()
        if (down && (event.repeatCount == 0 || (cmd == Remote.UP || cmd == Remote.DOWN) && event.repeatCount % 3 == 0)) route(cmd)
        return true
    }
}

internal class InputTarget(var pause: () -> Unit, var handle: (Remote) -> Unit, val player: PlayerInput? = null,
                           val shelf: HomeState? = null)

@Composable
fun RemoteHandler(pause: () -> Unit = {}, handler: (Remote) -> Unit) {
    PlayerRemoteHandler(null,pause,handler = handler)
}

@Composable
internal fun PlayerRemoteHandler(player: PlayerInput?, pause: () -> Unit, shelf: HomeState? = null, handler: (Remote) -> Unit) {
    val host = androidx.activity.compose.LocalActivity.current as MainActivity
    val target = remember(host,player,shelf) { InputTarget(pause,handler,player,shelf) }
    DisposableEffect(target) {
        host.inputs.add(target)
        onDispose { host.inputs.remove(target); host.webKeys = false }
    }
    SideEffect { target.handle = handler; target.pause = pause }
}
