package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal fun shortPanelTimeout(mode: ShortPanelMode, regularSeconds: Int): Long = when(mode) {
    ShortPanelMode.ALWAYS -> 0L
    ShortPanelMode.TWO_SECONDS -> SHORT_PANEL_DURATION_MS
    ShortPanelMode.ON_OK -> regularSeconds.coerceAtLeast(0) * 1000L
}

@Composable
internal fun BoxScope.ShortActions(session: NativeSession, h: HomeState) {
    var refresh by remember(session) { mutableIntStateOf(0) }
    var requested by remember(session) { mutableStateOf(false) }
    if(session.panel == NativePanel.BAR && h.connected) SideEffect { requested = true }
    if(requested) {
        val action = accountAction(session.film,refresh)
        LaunchedEffect(session,action) {
            session.updateLike(action?.takeIf { it == AccountAction.LIKE || it == AccountAction.REMOVE_LIKE })
        }
    }
    val confirm = session.confirmLike
    if(confirm != null) {
        ConfirmYouTubeAction(h,session.film,confirm) { submitted ->
            session.confirmLike = null
            if(submitted) {
                session.reactionFeedback(h.message)
                h.message = ""
                refresh++
            }
        }
    }
    var firstHint by remember(session) { mutableStateOf(!h.lib.flag("shortIntroSeen",false)) }
    if(firstHint && session.panel != NativePanel.HIDDEN) SideEffect { firstHint = false }
    if(firstHint && session.panel == NativePanel.HIDDEN && !session.settingsOpen && session.error == null) {
        LaunchedEffect(session) {
            h.lib.set("shortIntroSeen",true)
            delay(3000)
            firstHint = false
        }
        Label("Следующий ролик  ↓",15,bold=true,modifier=Modifier.align(Alignment.BottomEnd)
            .padding(28.dp).background(Panel,CircleShape).padding(16.dp,10.dp))
    }
}
