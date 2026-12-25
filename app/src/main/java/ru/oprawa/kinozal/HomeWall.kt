package ru.oprawa.kinozal

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.Text
import kotlin.math.abs

// Navigation is driven by HomeState, not by a second set of Compose focus targets.
// Only move to neighbouring items smoothly. Restoring a deep focus never scrolls
// past intermediate pages or starts their image requests.
@Composable
private fun shelfScroll(first: Int, anchor: String, motion: Boolean, extent: Dp? = null): LazyListState {
    val state = rememberLazyListState(first)
    val sizePx = with(LocalDensity.current) { extent?.roundToPx() }
    if (LocalHomePanelVisible.current) LaunchedEffect(first,anchor,motion,sizePx) {
        if(state.firstVisibleItemIndex == first && state.firstVisibleItemScrollOffset == 0) return@LaunchedEffect
        val visible = state.layoutInfo.visibleItemsInfo
        val target = visible.firstOrNull { it.index == first }
        val distance = target?.offset ?: if(first == state.firstVisibleItemIndex - 1)
            visible.firstOrNull()?.let { it.offset - (sizePx ?: it.size) - state.layoutInfo.mainAxisItemSpacing } else null
        if(motion && distance != null && abs(first-state.firstVisibleItemIndex) <= 1) {
            state.animateScrollBy(distance.toFloat(),tween(155))
            if(state.firstVisibleItemIndex == first && state.firstVisibleItemScrollOffset == 0) return@LaunchedEffect
        }
        state.scrollToItem(first)
    }
    return state
}

@Composable
internal fun Shelf(h: HomeState, row: HomeShelf, focused: Boolean, currentColumn: Int?, height: Dp) {
    val position = currentColumn ?: run {
        val saved by remember(h,row.key) { derivedStateOf(structuralEqualityPolicy()) { h.shelfPositions[row.key] } }
        indexFor(row.cards,saved?.id,saved?.fallback ?: 0)
    }
    Column(Modifier.fillMaxWidth().height(height)) {
        Box(Modifier.height(40.dp).fillMaxWidth().padding(end=CatalogListWidth + 192.dp),contentAlignment=Alignment.CenterStart) {
            Label(row.title,22,if(focused) White else Color(0xffd6d8dd),true)
        }
        if(row.channels) HomeChannels(h,row,if(focused) position else -1,position)
        else HomeVideos(h,row,if(focused) position else -1,position,height-48.dp)
    }
}

@Composable
private fun HomeVideos(h: HomeState, row: HomeShelf, focus: Int, position: Int, height: Dp) {
    val cards = row.cards
    val first = (position - 1).coerceIn(0,(cards.size-3).coerceAtLeast(0))
    val state = shelfScroll(first,cards[first].key,h.lib.flag("motion"))
    val font = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        val gap = 16.dp
        val more = cards.size > 3
        val width = (maxWidth - gap * 2 - if(more) 71.dp else 30.dp) / 3
        val poster = minOf(width * 9 / 16,(height - (58 * font + 10).dp).coerceAtLeast(0.dp))
        val size = SplitGridSize(height.value, poster.value,2)
        LazyRow(Modifier.fillMaxWidth(),state=state,userScrollEnabled=false,
            horizontalArrangement=Arrangement.spacedBy(gap),
            contentPadding=PaddingValues(end=if(more) 71.dp else 30.dp)) {
            itemsIndexed(cards,key={ _,film -> film.key }) { index, film ->
                val lead = !h.connected && row.key == "picks" && index < 3
                RichCard(CardDetails(h,film,lead),index == focus,h.lib,Modifier.width(width).height(height),split=size)
            }
        }
        if(first+3 < cards.size) EdgeShade(Modifier.align(Alignment.CenterEnd),poster)
    }
}

@Composable
private fun EdgeShade(modifier: Modifier, poster: Dp) {
    // Hint at the next poster, but never show half a byline or a sliced avatar.
    Column(modifier.width(63.dp).fillMaxHeight()) {
        Box(Modifier.fillMaxWidth().height(poster)
            .background(Brush.horizontalGradient(listOf(Color.Transparent,Base))))
        Box(Modifier.fillMaxWidth().weight(1f)
            .background(Brush.horizontalGradient(0f to Color.Transparent,.12f to Base,1f to Base)))
    }
}

@Composable
internal fun HomeChannels(h: HomeState,row: HomeShelf,focus: Int,position: Int=0) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(119.dp)) {
        val slots = if(maxWidth >= 770.dp) 7 else 5
        val gap = 10.dp
        val width = (maxWidth-30.dp-gap*(slots-1)) / slots
        val first = (position - slots/2).coerceIn(0,(row.cards.size-slots).coerceAtLeast(0))
        val state = shelfScroll(first,row.cards[first].key,h.lib.flag("motion"))
        LazyRow(Modifier.fillMaxWidth(),state=state,userScrollEnabled=false,
            horizontalArrangement=Arrangement.spacedBy(gap),contentPadding=PaddingValues(end=30.dp)) {
            itemsIndexed(row.cards,key={ _,item -> item.key }) { index, item ->
                val selected = index == focus
                val sample = h.homeFeed.sample(item.id)
                val author = if(item.thumb.isBlank() && sample != null) CardDetails(h,sample).channel() ?: item else item
                Column(Modifier.width(width).highlight(selected),horizontalAlignment=Alignment.CenterHorizontally) {
                    Box(Modifier.size(76.dp).then(if(selected) Modifier.border(3.dp,White,CircleShape) else Modifier)
                        .padding(6.dp).clip(CircleShape).background(Panel)) {
                        Avatar(author,64)
                    }
                    Text(item.title,Modifier.padding(top=4.dp).fillMaxWidth(),
                        color=if(selected) White else Color(0xffd6d8dd),fontSize=14.sp,lineHeight=16.sp,
                        fontWeight=if(selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines=2,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center)
                }
            }
        }
    }
}
