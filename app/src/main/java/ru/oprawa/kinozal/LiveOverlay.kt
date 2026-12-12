package ru.oprawa.kinozal

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal val liveOverlayColor = Color(0xD60B1017)

// Add break opportunities only to long ASCII runs in links. Neither stored text
// nor graphemes such as emoji, combining marks and non-Latin names are split.
private val longLink = Regex("""(?:https?://|www\.)\S{16,}""", RegexOption.IGNORE_CASE)

internal fun liveChatText(text: String): String {
    if (text.length < 20) return text
    return longLink.replace(text) { match ->
        val link = match.value
        buildString(link.length) {
            var run = 0
            link.forEachIndexed { index, c ->
                append(c)
                run = if (c in '!'..'~') run + 1 else 0
                val next = link.getOrNull(index + 1)
                if (next != null && next in '!'..'~' &&
                    (run >= 12 || (run >= 6 && c in "/?&=#_-."))) {
                    append('\u200B')
                    run = 0
                }
            }
        }
    }
}

@Composable
internal fun ChatOverlay(chat: ChatPanelState, library: Library, controls: Boolean) {
    if (!chat.overlay) return
    val newest = chat.rows.lastOrNull()?.id
    val motion = library.flag("motion")
    val arrival = remember(newest, motion) { Animatable(if (motion && newest != null) 0f else 1f) }
    LaunchedEffect(arrival) {
        if (arrival.value < 1f) arrival.animateTo(1f, tween(190))
    }
    // Keep an idle stream clear of permanent status banners. Show the explanation
    // on demand with the transport and always in the reader or chat menu.
    val status = if (controls) chat.status else null
    LiveOverlayStack(
        chat.rows.asReversed(), library.chatLeft, library.chatWidth, chatTextSize(library.chatSize),
        library.chatAvatars, controls, status
    ) { arrival.value }
}

internal fun liveOverlayCount(controls: Boolean, status: Boolean): Int =
    (if (controls) 2 else 3) - (if (status) 1 else 0)

// Newest first, as in the reverse-layout side list. This same stack renders in
// the settings preview at scaled density. It never requests focus or handles keys.
@Composable
internal fun LiveOverlayStack(
    recent: List<LiveMessage>, left: Boolean, widthIndex: Int, font: Int, avatars: Boolean,
    controls: Boolean = false, status: String? = null, progress: () -> Float
) {
    if (recent.isEmpty() && status == null) return
    val rows = recent.take(liveOverlayCount(controls,status != null))
    Box(Modifier.fillMaxSize(),
        contentAlignment = if (left) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.BottomRight) {
        // The live player puts its title at the top and the timeline and
        // transport buttons at the bottom. Keep the whole stack between them.
        val top = if (controls) 110.dp else 24.dp
        val bottom = if (controls) 165.dp else 24.dp
        Layout(
            modifier = Modifier.fillMaxWidth(chatPaneFraction(widthIndex)).fillMaxHeight()
                .padding(start = 16.dp, end = 16.dp, top = top, bottom = bottom).clipToBounds(),
            content = {
                if (status != null) Label(status,14,lines = 2,
                    modifier = Modifier.fillMaxWidth().background(liveOverlayColor,Corner).padding(10.dp))
                for (row in rows) key(row.id) {
                    ChatBubble(row,font,avatars,full = false,overlay = true)
                }
            }
        ) { cells, bounds ->
            val gap = chatGap.roundToPx()
            val textBounds = bounds.copy(minHeight = 0,maxHeight = Constraints.Infinity)
            val bubbles = cells.map { it.measure(textBounds) }
            layout(bounds.maxWidth,bounds.maxHeight) {
                // Place complete messages only. Read animation progress here so
                // each frame moves existing text without remeasuring it.
                val slide = if (status != null) 0 else
                    ((bubbles.first().height + gap) * (1f - progress())).roundToInt()
                var y = bounds.maxHeight
                for (bubble in bubbles) {
                    y -= bubble.height
                    if (y < 0) break
                    bubble.place(0, y + slide)
                    y -= gap
                }
            }
        }
    }
}
