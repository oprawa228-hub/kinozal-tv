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
internal fun Modifier.shelfEdge(edge: State<Dp>) = drawWithCache {
    val width = minOf(size.width, 112.dp.toPx())
    val start = size.width - width
    val fade = Brush.horizontalGradient(listOf(Color.Transparent, Base),
        startX = start, endX = size.width)
    val origin = Offset(start, 0f)
    val strip = Size(width, size.height)
    onDrawWithContent {
        drawContent()
        val amount = railExpansion(edge.value)
        // The rest of the shelf is fully transparent in the gradient.
        if (amount > 0f) drawRect(fade, topLeft = origin, size = strip, alpha = amount)
    }
}
