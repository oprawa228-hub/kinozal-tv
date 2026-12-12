package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal fun chatPaneFraction(widthIndex: Int) = when (widthIndex) {
    0 -> .31f
    2 -> .43f
    else -> .37f
}

internal fun chatTextSize(sizeIndex: Int) = when (sizeIndex) {
    0 -> 14
    2 -> 19
    else -> 16
}

internal val chatGap = 8.dp

internal fun Modifier.chatPane(widthIndex: Int) =
    fillMaxWidth(chatPaneFraction(widthIndex)).fillMaxHeight().background(Base).padding(16.dp)

// Keep the same AndroidView (and video surface) mounted when changing sides.
// Only placement changes. Both choices describe physical screen edges.
private object ChatAtLeft : Arrangement.Horizontal {
    override fun Density.arrange(
        totalSize: Int, sizes: IntArray, layoutDirection: LayoutDirection, outPositions: IntArray
    ) {
        var x = totalSize
        sizes.forEachIndexed { index, width ->
            x -= width
            outPositions[index] = x
        }
    }
}

internal fun chatDockOrder(left: Boolean): Arrangement.Horizontal =
    if (left) ChatAtLeft else Arrangement.Absolute.Left

// The arrow towards the video backs out of the side panel on either side.
internal fun chatDirection(key: Remote, left: Boolean): Remote = when {
    !left -> key
    key == Remote.RIGHT -> Remote.LEFT
    key == Remote.LEFT -> Remote.RIGHT
    else -> key
}

private val sampleChat = listOf(
    LiveMessage("0","Лена","","А вы заметили, как лисёнок моргает?"),
    LiveMessage("1","Миша","","У него ещё и хвост двигается!"),
    LiveMessage("2","Ника","","Какой красивый свет на воде"),
    LiveMessage("3","Артём","","А где это озеро?"),
    LiveMessage("4","Мария","","Я бы здесь поставила палатку и осталась до утра."),
    LiveMessage("5","Паша","","И чай у костра"),
    LiveMessage("6","Оля","","Привет всем, кто смотрит из дома!"),
    LiveMessage("7","Илья","","Мы всей семьёй смотрим")
)

internal data class ChatFrame(val newest: Int, val progress: Float)

internal fun chatFrame(phase: Float, motion: Boolean): ChatFrame {
    if (!motion || !phase.isFinite()) return ChatFrame(0,1f)
    val cycle = phase.coerceIn(0f,1f) * sampleChat.size + .5f
    val index = cycle.toInt()
    val t = ((cycle - index) * 4f).coerceIn(0f,1f)
    return ChatFrame(index % sampleChat.size, t * t * (3f - 2f * t))
}

@Composable
internal fun ChatLayoutPreview(
    library: Library, left: Boolean, widthIndex: Int, sizeIndex: Int, phase: Float, modifier: Modifier,
    overlay: Boolean = false
) {
    val frame = chatFrame(phase,library.flag("motion"))
    val progress by rememberUpdatedState(frame.progress)
    val recent = remember(frame.newest) {
        List(sampleChat.size) { offset ->
            sampleChat[(frame.newest - offset + sampleChat.size) % sampleChat.size]
        }
    }
    val font = chatTextSize(sizeIndex)
    val avatars = library.chatAvatars
    BoxWithConstraints(modifier.fillMaxSize(),
        contentAlignment = if (left) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight) {
        // Draw at the same line lengths and relative sizes as a full 960 × 540 dp
        // screen. The parent's text scale is preserved, including the 115% setting.
        val source = LocalDensity.current
        val scale = (maxWidth.value / 960f).coerceAtLeast(.1f)
        val preview = remember(source,scale) { Density(source.density * scale, source.fontScale) }
        CompositionLocalProvider(LocalDensity provides preview) {
            if (overlay) {
                LiveOverlayStack(recent,left,widthIndex,font,avatars) { progress }
                return@CompositionLocalProvider
            }
            Layout(
                modifier = Modifier.chatPane(widthIndex).clipToBounds(),
                content = {
                    for (row in recent) key(row.id) { ChatBubble(row,font,avatars,false) }
                }
            ) { cells, bounds ->
                val gap = chatGap.roundToPx()
                val rows = cells.map { it.measure(bounds.copy(minHeight = 0)) }
                layout(bounds.maxWidth, bounds.maxHeight) {
                    // Incoming messages push the older ones up by their actual height.
                    val slide = ((rows.first().height + gap) * (1f - progress)).roundToInt()
                    var y = bounds.maxHeight + slide
                    for (row in rows) {
                        y -= row.height
                        if (y + row.height <= 0) break
                        if (y < bounds.maxHeight) row.place(0, y)
                        y -= gap
                    }
                }
            }
        }
    }
}
