package ru.oprawa.kinozal

import android.animation.ValueAnimator
import android.graphics.Paint
import android.graphics.RenderNode
import android.os.Build
import android.view.Choreographer
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import kotlin.math.abs
import kotlin.math.roundToInt

internal val LocalUhdSlides = staticCompositionLocalOf<UhdSlides?> { null }

// Current and incoming rows share one 1:1 strip. Its upper edge is always
// non-positive, including when scrolling back to the hero.
internal data class SlideBounds(val delta: Int) {
    val inset = delta.coerceAtLeast(0)
    val travel = abs(delta)
    fun top(progress: Float) = delta.coerceAtMost(0) - (delta * progress.coerceIn(0f,1f)).roundToInt()
}

internal enum class SlidePart { ROWS, CLOCK, ART }

internal class ShelfViewport(val id: String) {
    var left = 0
    var top = 0
    var width = 0
}

// The new strip uses a different origin when the user reverses direction.
// Carry only the remaining distance, never replay the full move or queue input.
internal fun slideStart(start: Int, end: Int, remaining: Int) =
    (start + remaining).coerceIn(minOf(start,end),maxOf(start,end))

internal class HomePan(val owner: UhdSlides, val from: Float, val bounds: SlideBounds,
                       val opening: Boolean? = null, val shelf: ShelfViewport? = null,
                       val shadeTop: Int = 0) {
    var done by mutableStateOf(false)
    var recorded = false
    val rail get() = opening != null
    val initial = when (opening) { true -> 0; false -> bounds.travel; null -> bounds.top(0f) }
    val destination = when (opening) { true -> bounds.travel; false -> 0; null -> bounds.top(1f) }
    var start = initial
    private val fullDuration = when {
        shelf != null -> 155
        rail -> RailDurationMs
        else -> 185
    }
    val duration get() = (fullDuration*abs(destination-start)/bounds.travel).coerceAtLeast(72)
    fun shift(progress: Float) = start + ((destination-start)*progress).roundToInt()
}

@Composable
internal fun supportsSlideMotion(motion: Boolean) = motion && Build.VERSION.SDK_INT >= 34 &&
    LocalUhdSlides.current != null && ValueAnimator.areAnimatorsEnabled()

@Composable
internal fun rememberHomePan(h: HomeState, motion: Boolean, target: Float, track: HomeTrack, edge: State<Dp>): HomePan? {
    if (!supportsSlideMotion(motion) || Build.VERSION.SDK_INT < 34 || h.page != Page.HOME ||
        h.area != Area.HERO && h.area != Area.WALL && h.area != Area.MENU ||
        h.popup != null || h.message.isNotEmpty()) return null
    val slides = LocalUhdSlides.current ?: return null
    val density = LocalDensity.current.density
    val expanded = edge.value == CatalogPaneWidth
    val last = remember(h, slides) { floatArrayOf(target,edge.value.value) }
    val pan = remember(slides, target, density, expanded) {
        val delta = ((target - last[0]) * density).roundToInt()
        val dx = ((edge.value.value - last[1]) * density).roundToInt()
        when {
            dx != 0 && delta == 0 -> HomePan(slides,target,SlideBounds(dx),expanded,
                shadeTop=(track.shadeTop(target)*density).roundToInt())
            dx != 0 || delta == 0 || !track.adjacent(last[0],target) || abs(delta) > 1100 -> null
            else -> HomePan(slides,last[0],SlideBounds(delta))
        }
    }
    SideEffect { last[0] = target; last[1] = edge.value.value }
    return mountPan(pan)
}

@Composable
internal fun mountPan(pan: HomePan?): HomePan? {
    if (Build.VERSION.SDK_INT < 34 || pan == null || pan.done) return null
    val slides = pan.owner
    DisposableEffect(pan) {
        slides.begin(pan)
        onDispose { slides.end(pan) }
    }
    return pan
}

// Record the existing Android render nodes, including the overscan rows.
// This does not read pixels back from the GPU or perform an extra layout.
internal fun Modifier.captureSlide(pan: HomePan?, part: SlidePart = SlidePart.ROWS): Modifier {
    if (Build.VERSION.SDK_INT < 34 || pan == null) return this
    val local = pan.shelf
    val measured = if (local != null && part == SlidePart.ROWS) onGloballyPositioned { bounds ->
        val offset = bounds.positionInRoot()
        local.left = offset.x.roundToInt()
        local.top = offset.y.roundToInt()
        local.width = bounds.size.width
    } else this
    return measured.drawWithContent {
        if (pan.recorded || pan !== pan.owner.active) return@drawWithContent drawContent()
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        val rows = part == SlidePart.ROWS
        val node = RenderNode(part.name)
        val width = w + if(rows && local != null) pan.bounds.travel else 0
        val height = h + if(rows && local == null && !pan.rail) pan.bounds.travel else 0
        node.setPosition(0,0,width,height)
        val frame = node.beginRecording()
        val saved = drawContext.canvas
        try {
            if (rows && local != null) frame.translate(pan.bounds.inset.toFloat(),0f)
            else if (rows && !pan.rail) frame.translate(0f, pan.bounds.inset.toFloat())
            if (rows && pan.opening == true) frame.translate(-pan.bounds.travel.toFloat(),0f)
            drawContext.canvas = Canvas(frame)
            drawContent()
        } finally {
            drawContext.canvas = saved
            node.endRecording()
        }
        drawContent()
        when (part) {
            SlidePart.ART -> pan.owner.art = node
            SlidePart.ROWS -> pan.owner.rows = node
            SlidePart.CLOCK -> pan.owner.clock = node
        }
    }
}

@RequiresApi(34)
internal class UhdSlides(
    private val view: SurfaceView,
    private val present: (Long) -> Unit,
    private val repaint: () -> Unit
) : Choreographer.FrameCallback {
    private val frames = Choreographer.getInstance()
    private var startNs = 0L
    private var position = Int.MIN_VALUE
    var closing by mutableStateOf(false)
        private set
    var active: HomePan? = null
        private set
    var rows: RenderNode? = null
    var clock: RenderNode? = null
    var art: RenderNode? = null
    private val timeout = Runnable { finish(); repaint() }
    private var edge: Paint? = null
    private var clockShade: Paint? = null
    private var surround: RenderNode? = null

    fun begin(next: HomePan) {
        val previous = active
        if (previous != null) {
            val sameTrack = previous.rail == next.rail && previous.shelf?.id == next.shelf?.id
            if (sameTrack && previous.bounds.delta == -next.bounds.delta) {
                val held = position.takeIf { it != Int.MIN_VALUE } ?: previous.start
                next.start = slideStart(next.initial,next.destination,held-previous.destination)
            }
            stop()
        }
        active = next
        closing = next.opening == false
        position = next.start
        startNs = 0L
        view.postDelayed(timeout,650L)
    }

    private fun prepare(pan: HomePan, strip: RenderNode, target: RenderNode) {
        // Retain a single raster of the overscanned strip in the same HWUI
        // context as the catalogue. It never becomes a display overlay.
        strip.setUseCompositingLayer(true,null)
        if (pan.shelf != null) {
            // A horizontal gesture leaves most of the TV still. Cache a single
            // copy instead of rerasterising every neighbouring row per tick.
            surround = RenderNode("Shelf surroundings").apply {
                setPosition(0,0,target.width,target.height)
                val commands = beginRecording()
                try { commands.drawRenderNode(target) } finally { endRecording() }
                setUseCompositingLayer(true,null)
            }
        } else if (pan.rail) {
            edge = Paint().apply {
                shader = android.graphics.LinearGradient(3392f,0f,3840f,0f,
                    Base.copy(0f).toArgb(),Base.toArgb(),android.graphics.Shader.TileMode.CLAMP)
            }
        } else clock?.let { time ->
            clockShade = Paint().apply {
                shader = android.graphics.LinearGradient(0f,0f,0f,time.height.toFloat(),
                    intArrayOf(Base.toArgb(), Base.copy(.78f).toArgb(),0), null,android.graphics.Shader.TileMode.CLAMP)
            }
        }
        pan.recorded = true
        frames.postFrameCallback(this)
    }

    // Vertical and horizontal scrolling use a fixed viewport. Once recorded,
    // a tick needs only an integer translation on the cached strip. The menu
    // also has a moving clip, so it uses the narrow visible part of each layer.
    val fixedViewport get() = active?.rail == false

    private fun place(pan: HomePan, strip: RenderNode) {
        if (pan.shelf != null) strip.translationX = position.toFloat()
        else if (!pan.rail) {
            strip.translationY = position.toFloat()
            art?.translationY = position.toFloat()
        }
    }

    fun paint(canvas: android.graphics.Canvas, target: RenderNode) {
        val pan = active
        val strip = rows
        if (pan == null || strip == null || pan.shelf?.width == 0) {
            canvas.drawRenderNode(target)
            return
        }
        if (!pan.recorded) prepare(pan,strip,target)
        place(pan,strip)
        val local = pan.shelf
        val offset = position
        val x = target.width - strip.width
        val left = local?.left ?: x + if (pan.rail) offset else 0
        val top = local?.top ?: 0
        val bottom = if (local != null) top + strip.height else target.height
        val right = if (local != null) left + local.width else target.width
        if (local != null) {
            val fixed = surround ?: target
            canvas.withClip(0,0,target.width,top) { drawRenderNode(fixed) }
            canvas.withClip(0,bottom,target.width,target.height) { drawRenderNode(fixed) }
            canvas.withClip(0,top,left,bottom) { drawRenderNode(fixed) }
            if (right < target.width) canvas.withClip(right,top,target.width,bottom) { drawRenderNode(fixed) }
        } else {
            canvas.withClip(0,0,left,target.height) {
                drawRenderNode(target)
            }
        }
        canvas.withClip(left,top,right,bottom) {
            drawColor(Base.toArgb())
            art?.let { backdrop ->
                withTranslation(x.toFloat(),0f) { drawRenderNode(backdrop) }
            }
            withTranslation(left.toFloat(), top.toFloat()) { drawRenderNode(strip) }
            edge?.let { fade ->
                fade.alpha = (255f * offset / pan.bounds.travel).roundToInt().coerceIn(0,255)
                drawRect(3392f,pan.shadeTop.toFloat(),3840f,bottom.toFloat(),fade)
            }
            clock?.let { time ->
                withTranslation((target.width-time.width).toFloat(),top.toFloat()) {
                    clockShade?.let { drawRect(0f,0f,time.width.toFloat(),time.height.toFloat(),it) }
                    drawRenderNode(time)
                }
            }
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        val pan = active ?: return
        if (!view.holder.surface.isValid) return finish()
        if (startNs == 0L) {
            val hz = view.display?.refreshRate?.takeIf { it in 23f..240f } ?: 60f
            startNs = frameTimeNanos - (1_000_000_000.0 / hz).toLong()
        }
        val elapsed = (frameTimeNanos - startNs) / 1_000_000f
        val easing = if (pan.rail) RailEasing else FastOutSlowInEasing
        val offset = pan.shift(easing.transform((elapsed/pan.duration).coerceIn(0f,1f)))
        if (position != offset) {
            position = offset
            place(pan,rows ?: return finish())
            present(frameTimeNanos)
        }
        if (active !== pan) return
        if (elapsed >= pan.duration || position == pan.destination) finish() else frames.postFrameCallback(this)
    }

    private fun finish() {
        active?.done = true
        stop()
    }

    fun end(pan: HomePan) {
        if (active === pan) view.post { if (active === pan) finish() }
    }

    private fun stop() {
        active = null
        closing = false
        frames.removeFrameCallback(this)
        view.removeCallbacks(timeout)
        rows = null
        clock = null
        art = null
        surround = null
        edge = null
        clockShade = null
    }

    fun close() {
        active?.done = true
        stop()
    }
}
