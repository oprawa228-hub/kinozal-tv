package ru.oprawa.kinozal

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val CatalogRailWidth = 67.dp
internal val CatalogListWidth = 198.dp
internal val CatalogPaneWidth = CatalogRailWidth + CatalogListWidth

internal const val RailDurationMs = 260

// Android remotes deliver repeat events at different rates. Use elapsed
// time, never a queue of synthetic keys that can fire after key-up.
internal class ShelfHold {
    private var direction: Remote? = null
    private var press = 0L
    private var next = 0L
    fun cancel() { direction = null }
    fun begin(key: Remote, down: Long) {
        direction = key.takeIf { it == Remote.LEFT || it == Remote.RIGHT }
        press = down
        next = down + 350
    }
    fun step(key: Remote, down: Long, now: Long): Boolean {
        if (direction != key || press != down || now < next) return false
        next = now + 170
        return true
    }
}
internal val RailEasing = CubicBezierEasing(.30f, .05f, .22f, 1f)

internal fun railExpansion(edge: Dp) =
    ((edge - CatalogRailWidth) / CatalogListWidth).coerceIn(0f, 1f)

internal fun railLabelAlpha(expansion: Float) = ((expansion - .12f) / .70f).coerceIn(0f, 1f)

internal fun sampleRailExpansion(tick: Long): Float {
    val time = tick % 4000L
    fun progress(start: Long) = RailEasing.transform(((time - start) / RailDurationMs.toFloat()).coerceIn(0f, 1f))
    return if (time < 3150) progress(450) else 1f - progress(3150)
}

// Keep text layout, poster sizes and lazy row viewports out of the animation.
// Only the compositor reads the moving edge, including on an early reversal.
internal fun Modifier.slideWithRail(edge: State<Dp>) = graphicsLayer {
    translationX = (edge.value - CatalogRailWidth).toPx()
}

// Apply outside the moving layer so the falloff stays at the screen edge.
internal fun Modifier.shelfEdge(edge: State<Dp>, topDp: () -> Float) = drawWithCache {
    val width = minOf(size.width, 112.dp.toPx())
    val start = size.width - width
    val fade = Brush.horizontalGradient(listOf(Color.Transparent, Base),
        startX = start, endX = size.width)
    onDrawWithContent {
        drawContent()
        val amount = railExpansion(edge.value)
        // The carousel shares the viewport with the header. Limit the fade to
        // the cards so it never dims the end of a two-line title or the clock.
        if (amount > 0f) {
            val top = (topDp() * density).coerceIn(0f, size.height)
            drawRect(fade, topLeft=Offset(start,top), size=Size(width,size.height-top), alpha=amount)
        }
    }
}
