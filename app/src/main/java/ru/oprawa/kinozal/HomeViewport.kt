package ru.oprawa.kinozal

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp

internal val LocalHomePanelVisible = compositionLocalOf { true }

/** Keep a bounded set of visited nodes. None of these are new feed requests. */
internal class HomePanelVisits {
    private var seenHero = false
    private var seenWall = false
    private var rows = IntRange.EMPTY

    fun includeHero(wall: Boolean, nearTop: Boolean) = !wall || nearTop && seenHero
    fun includeWall(wall: Boolean, nearTop: Boolean) = wall || nearTop && seenWall

    // Reversing Down/Up used to subcompose several LazyRows, posters and captions
    // again on the very first frame. Keep at most two previously shown shelves in
    // addition to the moving viewport. Never fill gaps for a jump or a new feed.
    fun includeRows(visible: IntRange): IntRange {
        if (visible.isEmpty() || rows.isEmpty() || rows.last < visible.first - 1 ||
            visible.last < rows.first - 1) return visible
        val previous = (visible.first - rows.first).coerceIn(0, 2)
        val following = (rows.last - visible.last).coerceIn(0, 2 - previous)
        return (visible.first - previous)..(visible.last + following)
    }

    fun committed(wall: Boolean, nearTop: Boolean, retained: IntRange = IntRange.EMPTY) {
        seenHero = includeHero(wall,nearTop)
        seenWall = includeWall(wall,nearTop)
        rows = retained
    }
}

// Coordinates are in dp, relative to the fully expanded hero. The first
// shelf is the very same node above and below the fold. Moving it must
// never change poster aspect ratio, text constraints or carousel state.
internal class HomeTrack(val height: Float, channels: List<Boolean>) {
    val video = (height - 14f) * .5f
    private val tops = channels.runningFold(257f) { y, compact -> y + if (compact) 166f else video }
    val count = channels.size
    fun top(row: Int) = tops[row]
    fun shadeTop(scroll: Float) = (top(0)-scroll).coerceIn(0f,height)
    fun size(row: Int) = tops[row+1] - tops[row]
    fun anchor(first: Int) = if (first < 0) 0f else top(first) - 14f
    fun adjacent(from: Float, to: Float) = kotlin.math.abs(from-to) <= maxOf(243f,video) * 1.65f
    // Include the incoming edge before starting a slide. A deep restore
    // goes directly to its destination without composing intervening rows.
    fun visible(first: Int, scroll: Float): IntRange {
        val target = anchor(first)
        val start = minOf(scroll,target)
        val end = maxOf(scroll,target) + height
        var left = first.coerceAtLeast(0)
        while(left > 0 && tops[left] - 14f > start + .01f) left--
        var last = left
        // A cropped heading at the very bottom is not a useful preview.
        while(last < count && tops[last] < end - 40f) last++
        return left until last
    }
}

@Composable
private fun HomePanel(visible: Boolean, content: @Composable () -> Unit) {
    val modifier = if (visible) Modifier else Modifier.clearAndSetSemantics {}
    Layout(modifier = modifier.fillMaxSize(), content = {
        CompositionLocalProvider(LocalHomePanelVisible provides visible, content = content)
    }) { children, constraints ->
        val front = if (visible) children.single().measure(constraints.copy(minHeight = 0)) else null
        layout(constraints.maxWidth,constraints.maxHeight) { front?.place(0,0) }
    }
}

@Composable
internal fun HomeScene(h: HomeState, edge: State<Dp>, wall: Boolean) {
    val feed = h.homeFeed
    val current = if (wall && feed.items.isNotEmpty()) feed.position(h.index(feed.items)) else null
    val motion = h.lib.flag("motion")
    val active = h.area == Area.WALL
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val track = remember(maxHeight,feed) { HomeTrack(maxHeight.value,feed.rows.map { it.channels }) }
        // A newly appended page must not move a selected lower row to the top.
        val rowIndex = current?.row ?: -1
        val first = feed.firstVisibleRow(rowIndex,h.wallAnchor)
        val target = track.anchor(first)
        val pan = rememberHomePan(h, motion, target, track, edge)
        val offset = remember(h,motion) { Animatable(target) }
        val y = remember(track,offset,target,pan) {
            { if (motion && pan == null && track.adjacent(offset.value,target)) offset.value else target }
        }
        LaunchedEffect(offset,target) {
            if (offset.value == target) return@LaunchedEffect
            if (motion && pan == null && track.adjacent(offset.value,target)) offset.animateTo(target,tween(185))
            else offset.snapTo(target)
        }
        // Only the visible range is read in composition. Frame-by-frame
        // motion is a translation in the render layer, not a new layout pass.
        val range by remember(y) { derivedStateOf(structuralEqualityPolicy()) { track.visible(first,pan?.from ?: y()) } }
        val showHero by remember(y) { derivedStateOf(structuralEqualityPolicy()) { first < 0 || (pan?.from ?: y()) < 243f } }
        val visits = remember(h,track) { HomePanelVisits() }
        val near = first <= 0
        val retainHero = visits.includeHero(first >= 0,near)
        val retainWall = visits.includeWall(first >= 0,near)
        val retained = if (retainWall) visits.includeRows(range) else range
        SideEffect { visits.committed(first >= 0,near,retained) }
        // The large poster keeps a single slot when leaving or returning to the
        // top. Moving it between two compositions forced a fresh GPU upload.
        val separate = supportsSlideMotion(motion)
        val film = if (showHero || retainHero) CardDetails(h,h.featuredFilm,lead = !h.connected) else null
        // The hero may leave both the layout and the poster LRU while the user
        // scrolls. Keep just its current bitmap, with no background requests.
        val hero = rememberPoster(h.featuredFilm,large=true,visible=showHero)
        if (separate && film != null) HomePanel(showHero) {
            HeroArtwork(film,hero,edge,Modifier.captureSlide(pan,SlidePart.ART))
        }
        Box(Modifier.matchParentSize().shelfEdge(edge) { track.shadeTop(y()) }.captureSlide(pan)) {
            if (showHero || retainHero) HomePanel(showHero) {
                Box(Modifier.fillMaxWidth().graphicsLayer { translationY = -y() * density }) {
                    HeroHeader(h,edge,requireNotNull(film),hero,!separate)
                }
            }
            // All shelves slide under the same menu. One transform and one edge
            // falloff cover the viewport, including the partially visible bottom row.
            Box(Modifier.matchParentSize().padding(start=25.dp).slideWithRail(edge)) {
                for (i in retained) {
                    val row = feed.rows[i]
                    key(row.key) {
                        val column = current?.takeIf { it.row == i }?.column
                        SceneShelf(h,row,i in range,active && column != null,column,track.top(i),track.size(i),y)
                    }
                }
            }
        }
        if (h.lib.flag("clock")) {
            Box(Modifier.align(Alignment.TopEnd).captureSlide(pan,SlidePart.CLOCK).drawWithCache {
                val shade = Brush.verticalGradient(listOf(Base,Base.copy(alpha=.78f),Color.Transparent))
                onDrawBehind {
                    if (y() != target) drawRect(shade)
                }
            }.padding(start=14.dp,end=30.dp,top=14.dp,bottom=12.dp).height(40.dp),
                contentAlignment=Alignment.CenterEnd) { WatchClock() }
        }
        if (first >= 0 && first + 2 < track.count &&
            (feed.rows[first].channels || feed.rows[first+1].channels))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Base))))
    }
}

@Composable
private fun SceneShelf(
    h: HomeState, row: HomeShelf, visible: Boolean, active: Boolean, column: Int?,
    top: Float, height: Float, scroll: () -> Float
) {
    HomePanel(visible) {
        Box(Modifier.fillMaxWidth().graphicsLayer { translationY = (top-scroll()) * density }) {
            Shelf(h,row,active,column,height.dp)
        }
    }
}
