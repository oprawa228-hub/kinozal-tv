package ru.oprawa.kinozal

import android.graphics.Canvas
import android.os.Build
import android.util.Log
import android.view.SurfaceHolder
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
    if (!supported && !simulate) {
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
        holder.setFixedSize(WIDTH, HEIGHT)
        holder.addCallback(this@UhdCatalog)
    }
    private var disabled by mutableStateOf(false)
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

    // A scroll dirties many Compose nodes before one traversal. A single explicit
    // invalidation is enough to re-record this parent for that frame.
    private var parentDirty = false
    override fun dispatchDraw(canvas: Canvas) {
        parentDirty = false
        super.dispatchDraw(canvas)
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        // The parent display list does not contain Compose while drawing to the second
        // surface. Request one new frame only when that tree actually changes.
        if (active && child === compose && !parentDirty) {
            parentDirty = true
            invalidate()
        }
    }

    private fun canRender() = active && ready && !disabled && isAttachedToWindow &&
        windowVisibility == VISIBLE && isShown && output.visibility == VISIBLE &&
        output.holder.surface.isValid

    private fun stopRedraws() {
        redraw.stop()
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
            try {
                val holder = output.holder
                val frame = holder.lockHardwareCanvas()
                val more = try {
                    if (frame.width == WIDTH && frame.height == HEIGHT) {
                        // Opaque surface clear is also the Home canvas. Do not cover it
                        // again with an identical 8.3 million pixel background.
                        frame.drawColor(Base.toArgb())
                        // Cancel the input transform before recording the child. No FHD bitmap.
                        frame.scale(2f, 2f)
                        super.drawChild(frame, child, drawingTime)
                    } else null
                } finally {
                    holder.unlockCanvasAndPost(frame)
                }
                if (more != null) {
                    redraw.posted()
                    return more
                }
                fallback()
            } catch (problem: RuntimeException) {
                Log.w("UhdCatalog", "Using the standard window", problem)
                fallback()
            } catch (problem: OutOfMemoryError) {
                fallback()
            }
        }
        return super.drawChild(canvas, child, drawingTime)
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
