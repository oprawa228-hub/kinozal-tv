package ru.oprawa.kinozal

import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.os.Build
import android.util.Log
import android.view.SurfaceHolder
import android.view.Choreographer
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.toArgb

internal val LocalUhdCatalog = androidx.compose.runtime.staticCompositionLocalOf { false }

private const val WIDTH = 3840
private const val HEIGHT = 2160

internal fun supportsUhdCatalog(device: String, densityDpi: Int, width: Int, height: Int,
                                outputWidth: Int, outputHeight: Int) =
    device == "kirkwood" && densityDpi == 320 && width == WIDTH / 2 && height == HEIGHT / 2 &&
        outputWidth == WIDTH && outputHeight == HEIGHT

@Suppress("DEPRECATION")
internal fun ComponentActivity.setCatalogContent(content: @Composable (UhdCatalog?) -> Unit) {
    val metrics = resources.displayMetrics
    val mode = windowManager.defaultDisplay.mode
    val supported = supportsUhdCatalog(Build.DEVICE, metrics.densityDpi, metrics.widthPixels, metrics.heightPixels,
        mode.physicalWidth, mode.physicalHeight)
    val simulate = BuildConfig.DEBUG && Build.HARDWARE == "ranchu" &&
        intent.getBooleanExtra("simulateUhdCatalog", false)
    if (Build.VERSION.SDK_INT < 29 || (!supported && !simulate)) {
        setContent { content(null) }
        return
    }
    val host = UhdCatalog(this)
    setContentView(host)
    host.compose.setContent { content(host) }
}

/**
 * The activity and input window remain 1080p. Measure the actual Compose hierarchy at
 * 2160p, then draw its native render nodes directly into a separate 2160p surface.
 * Do not use this path for embedded Android views such as a Media3 SurfaceView.
 */
internal class UhdCatalog(activity: ComponentActivity) : FrameLayout(activity), SurfaceHolder.Callback2 {
    val compose = ComposeView(activity)
    private val output = SurfaceView(activity).apply {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setZOrderOnTop(true)
        // Keep the filled app window alive underneath the presentation surface.
        // On the Streamer, hiding the last client layer could blank the TV even
        // when Android's own screenshot still contained the entire catalogue.
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.setFixedSize(WIDTH, HEIGHT)
        holder.addCallback(this@UhdCatalog)
    }
    private var disabled by mutableStateOf(false)
    internal val slides = if (Build.VERSION.SDK_INT >= 34) UhdSlides(output, { time ->
        if (canRender()) render(time, animation = true)
    }) {
        compose.getChildAt(0)?.invalidate()
        compose.invalidate()
        invalidate()
    } else null
    private var active = false
    private var ready = false
    private val redraw = UhdRedraw(
        later = { action, delay -> postDelayed(action, delay) },
        remove = { removeCallbacks(it) },
        request = {
            if (canRender()) {
                // Refresh both the Compose render node and this parent's drawChild pass.
                compose.getChildAt(0)?.invalidate()
                compose.invalidate()
                invalidate()
            }
        }
    )

    init {
        addView(output)
        addView(compose)
    }

    @Composable
    fun densityScale(catalog: Boolean): Float {
        val enabled = catalog && !disabled
        SideEffect { useSurface(enabled) }
        return if (enabled) 2f else 1f
    }

    private fun useSurface(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (!enabled) stopRedraws()
        output.visibility = if (enabled) VISIBLE else GONE
        // Map the view back to window coordinates for input, accessibility and fallback.
        compose.pivotX = 0f
        compose.pivotY = 0f
        compose.scaleX = if (enabled) .5f else 1f
        compose.scaleY = compose.scaleX
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!active) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (width != WIDTH / 2 || height != HEIGHT / 2) {
            fallback()
            return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        setMeasuredDimension(width, height)
        output.measure(widthMeasureSpec, heightMeasureSpec)
        compose.measure(MeasureSpec.makeMeasureSpec(WIDTH, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(HEIGHT, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!active) return super.onLayout(changed, left, top, right, bottom)
        output.layout(0, 0, width, height)
        compose.layout(0, 0, WIDTH, HEIGHT)
    }

    // Keep layout and the backing window on Android's regular traversal. Within
    // a transition we can present the UHD layer independently.
    private val vsync = Choreographer.getInstance()
    private var pending = false
    private var backingReady = false
    private val retries = FrameRetries()
    private var scene: UhdScene? = null
    private val drawFrame = Choreographer.FrameCallback { time ->
        pending = false
        if (canRender()) {
            // Incoming posters can invalidate many cards in the same vsync.
            // The final Compose redraw uses the newest images after motion.
            if (Build.VERSION.SDK_INT >= 34 && slides?.active?.recorded == true) {
                schedule()
                return@FrameCallback
            }
            if (isLayoutRequested || compose.isLayoutRequested) invalidate()
            else if (render(time) && (Build.VERSION.SDK_INT < 34 || slides?.active == null)) {
                // A manual UHD draw bypassed drawChild. Give the app window
                // the settled frame too, without submitting another UHD buffer.
                backingReady = true
                invalidate()
            }
        }
    }

    private fun schedule() {
        if (!pending) {
            pending = true
            vsync.postFrameCallback(drawFrame)
        }
    }

    private fun cancelFrame() {
        if (pending) vsync.removeFrameCallback(drawFrame)
        pending = false
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        if (child === compose && canRender()) schedule()
        else super.onDescendantInvalidated(child, target)
    }

    private fun canRender() = active && ready && !disabled && isAttachedToWindow &&
        windowVisibility == VISIBLE && isShown && output.visibility == VISIBLE &&
        output.holder.surface.isValid

    private fun stopRedraws() {
        cancelFrame()
        backingReady = false
        retries.reset()
        redraw.stop()
        if (Build.VERSION.SDK_INT >= 34) slides?.close()
        if (Build.VERSION.SDK_INT >= 29) scene?.close()
        scene = null
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && canRender()) redraw.start() else redraw.cancelRetries()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!active) return
        if (!isVisible) stopRedraws() else if (canRender()) redraw.start()
    }

    override fun onDetachedFromWindow() {
        stopRedraws()
        super.onDetachedFromWindow()
    }

    override fun surfaceCreated(holder: SurfaceHolder) { ready = false }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        ready = false
        stopRedraws()
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width != WIDTH || height != HEIGHT) return fallback()
        // Android may reuse the same Surface object with a new backing producer.
        if (scene != null) stopRedraws()
        ready = true
        if (canRender()) redraw.start()
    }
    override fun surfaceRedrawNeeded(holder: SurfaceHolder) {
        if (canRender()) redraw.start() else invalidate()
    }
    override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, drawingFinished: Runnable) {
        if (canRender()) redraw.start(drawingFinished) else drawingFinished.run()
    }

    private fun fallback() {
        ready = false
        stopRedraws()
        if (!disabled) {
            disabled = true
            post { useSurface(false) }
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child === compose && child.width == WIDTH && child.height == HEIGHT && canRender()) {
            val reuse = backingReady && !pending
            backingReady = false
            cancelFrame()
            if ((reuse || render(System.nanoTime())) && Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated) {
                val current = scene
                if (current != null) {
                    current.drawBacking(canvas)
                    return false
                }
            }
        }
        return super.drawChild(canvas, child, drawingTime)
    }

    private fun render(time: Long, animation: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < 29 || compose.width != WIDTH || compose.height != HEIGHT) return false
        try {
            val surface = output.holder.surface
            val renderer = scene ?: UhdScene(surface).also { scene = it }
            val result = renderer.draw(compose, time, slides, animation)
            if (result and (HardwareRenderer.SYNC_CONTEXT_IS_STOPPED or HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND) == 0) {
                if (result and (HardwareRenderer.SYNC_REDRAW_REQUESTED or HardwareRenderer.SYNC_FRAME_DROPPED) != 0) {
                    if (!retries.retry()) {
                        fallback()
                        return false
                    }
                    schedule()
                } else {
                    retries.reset()
                    redraw.posted()
                }
                return true
            }
        } catch (problem: RuntimeException) {
            Log.w("UhdCatalog","Using the standard window",problem)
        } catch (_: OutOfMemoryError) {
            // Release the extra buffers before resuming the ordinary activity.
        }
        fallback()
        return false
    }
}

// Do not keep resubmitting to a stalled producer after a display change.
internal class FrameRetries {
    private var outstanding = 0
    fun retry() = ++outstanding <= 6
    fun reset() { outstanding = 0 }
}

@androidx.annotation.RequiresApi(29)
private class UhdScene(surface: android.view.Surface) {
    private val root = RenderNode("OprawaTube catalogue").apply { setPosition(0,0,WIDTH,HEIGHT) }
    private val scene = RenderNode("OprawaTube content").apply { setPosition(0,0,WIDTH,HEIGHT) }
    private val renderer = HardwareRenderer()

    init {
        var bound = false
        try {
            renderer.setName("OprawaTube UHD")
            renderer.isOpaque = true
            renderer.setContentRoot(root)
            renderer.setSurface(surface)
            bound = true
        } finally {
            if (!bound) close()
        }
    }

    // Same frame and same command list. Only the safety copy is downscaled.
    fun drawBacking(canvas: Canvas) {
        val checkpoint = canvas.save()
        try {
            canvas.scale(.5f,.5f)
            canvas.drawRenderNode(scene)
        } finally { canvas.restoreToCount(checkpoint) }
    }

    fun draw(view: View, frameTime: Long, slides: UhdSlides?, animation: Boolean): Int {
        if (!animation || !scene.hasDisplayList()) {
            val body = scene.beginRecording()
            try {
                body.drawColor(Base.toArgb())
                view.draw(body)
            } finally { scene.endRecording() }
        }
        if (!animation || !root.hasDisplayList() || Build.VERSION.SDK_INT < 34 || slides?.fixedViewport != true) {
            val frame = root.beginRecording()
            try {
                if (Build.VERSION.SDK_INT >= 34 && slides != null) slides.paint(frame,scene)
                else frame.drawRenderNode(scene)
            } finally {
                root.endRecording()
            }
        }
        return renderer.createRenderRequest().setVsyncTime(frameTime).setWaitForPresent(false).syncAndDraw()
    }

    fun close() {
        try { renderer.destroy() } finally { root.discardDisplayList(); scene.discardDisplayList() }
    }
}

/** One immediate draw and three bounded retries per visibility transition, never an animation loop. */
internal class UhdRedraw(
    private val later: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val request: () -> Unit
) {
    private val retry = Runnable { request() }
    private val awaiting = ArrayList<Runnable>()
    // A hidden or stalled window must not hold Android's surface synchronization indefinitely.
    private val timeout = Runnable { finish() }

    fun start(finished: Runnable? = null) {
        cancelRetries()
        if (finished != null) {
            if (awaiting.isEmpty()) later(timeout, 1200L)
            awaiting.add(finished)
        }
        request()
        later(retry, 160L)
        later(retry, 450L)
        later(retry, 900L)
    }

    fun cancelRetries() = remove(retry)
    fun posted() = finish()
    fun stop() {
        cancelRetries()
        finish()
    }

    private fun finish() {
        if (awaiting.isEmpty()) return
        remove(timeout)
        val callbacks = awaiting.toList()
        awaiting.clear()
        callbacks.forEach { it.run() }
    }
}
