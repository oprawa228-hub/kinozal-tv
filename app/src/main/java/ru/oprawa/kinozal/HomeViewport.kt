package ru.oprawa.kinozal

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp

internal val LocalHomePanelVisible = compositionLocalOf { true }

/** Never build a panel speculatively. Keep only the neighbour at the top boundary. */
internal class HomePanelVisits {
    private var seenHero = false
    private var seenWall = false

    fun includeHero(wall: Boolean, nearTop: Boolean) = !wall || nearTop && seenHero
    fun includeWall(wall: Boolean, nearTop: Boolean) = wall || nearTop && seenWall

    fun committed(wall: Boolean, nearTop: Boolean) {
        seenHero = includeHero(wall,nearTop)
        seenWall = includeWall(wall,nearTop)
    }
}

@Composable
private fun HomePanel(visible: Boolean, content: @Composable () -> Unit) {
    val modifier = if (visible) Modifier else Modifier.clearAndSetSemantics {}
    Box(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalHomePanelVisible provides visible, content = content)
    }
}

@Composable
internal fun HomeViewport(h: HomeState, edge: State<Dp>, wall: Boolean) {
    if (!LocalUhdCatalog.current) {
        if (wall) HomeWall(h, edge) else Hero(h, edge)
        return
    }
    val feed = h.homeFeed
    val nearTop = feed.rows.isNotEmpty() && feed.position(h.index(feed.items)).row == 0
    val visits = remember(h, feed) { HomePanelVisits() }
    val heroIncluded = visits.includeHero(wall,nearTop)
    val wallIncluded = visits.includeWall(wall,nearTop)
    // Record only successful compositions. No state write or additional frame on D-pad input.
    SideEffect { visits.committed(wall,nearTop) }
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            if (heroIncluded) HomePanel(!wall) { Hero(h,edge) }
            if (wallIncluded) HomePanel(wall) { HomeWall(h,edge) }
        }
    ) { children, constraints ->
        // An unplaced subtree is neither drawn nor hit-tested. No transparent 4K overlay.
        val front = (if (wall) children.last() else children.first()).measure(constraints)
        layout(front.width, front.height) { front.place(0,0) }
    }
}
