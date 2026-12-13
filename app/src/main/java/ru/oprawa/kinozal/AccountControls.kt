package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal val AccountAction.resourcePath get() = when(this) {
    AccountAction.SUBSCRIBE -> "subscription/subscribe"
    AccountAction.UNSUBSCRIBE -> "subscription/unsubscribe"
    AccountAction.LIKE -> "like/like"
    AccountAction.REMOVE_LIKE -> "like/removelike"
    AccountAction.ADD_LATER, AccountAction.REMOVE_LATER -> "browse/edit_playlist"
}

internal val AccountAction.later get() = this == AccountAction.ADD_LATER || this == AccountAction.REMOVE_LATER
internal val AccountAction.rating get() = this == AccountAction.LIKE || this == AccountAction.REMOVE_LIKE

internal val AccountAction.label get() = when(this) {
    AccountAction.SUBSCRIBE -> "Подписаться"
    AccountAction.UNSUBSCRIBE -> "Отписаться"
    AccountAction.LIKE -> "Нравится"
    AccountAction.REMOVE_LIKE -> "Убрать отметку «Нравится»"
    AccountAction.ADD_LATER -> "Смотреть позже"
    AccountAction.REMOVE_LATER -> "Убрать из «Смотреть позже»"
}

private val AccountAction.reverse get() = when(this) {
    AccountAction.SUBSCRIBE -> AccountAction.UNSUBSCRIBE
    AccountAction.UNSUBSCRIBE -> AccountAction.SUBSCRIBE
    AccountAction.LIKE -> AccountAction.REMOVE_LIKE
    AccountAction.REMOVE_LIKE -> AccountAction.LIKE
    AccountAction.ADD_LATER -> AccountAction.REMOVE_LATER
    AccountAction.REMOVE_LATER -> AccountAction.ADD_LATER
}

// A successful HTTP exchange alone does not establish that the account changed.
// Never retry a write, even on a timeout. Re-read only the targeted control.
internal suspend fun confirmAction(
    item: Film, expected: AccountAction, read: suspend (Film) -> AccountButton?,
    send: suspend (AccountButton) -> Unit
): Boolean {
    val type = if(expected.rating || expected.later) Kind.VIDEO else Kind.CHANNEL
    require(item.youtube && item.kind == type && Resource(type,item.id).valid)
    val fresh = read(item)?.takeIf { it.target == item.id && it.action == expected } ?: return false
    currentCoroutineContext().ensureActive()
    send(fresh)
    // The channel header can lag behind a successful subscription change.
    // Only poll a missing or stale header. A different target is never valid.
    // The TV service can still return the old header after two seconds.
    // Space out the same three reads within the caller's 20 s timeout.
    val waits = if(type == Kind.CHANNEL) longArrayOf(0,1500,4800) else longArrayOf(0)
    for(wait in waits) {
        if(wait > 0) delay(wait)
        currentCoroutineContext().ensureActive()
        val after = read(item)
        currentCoroutineContext().ensureActive()
        if(after == null) continue
        if(after.target != item.id) return false
        if(after.action == expected.reverse) return true
        if(after.action != expected) return false
    }
    return false
}

@Composable
internal fun accountAction(item: Film): AccountAction? {
    if(!LocalLibrary.current.signedIn || !item.youtube ||
        item.kind == Kind.PLAYLIST || !Resource(item.kind,item.id).valid) return null
    val tv = LocalTvAccount.current
    val version by tv.version.collectAsState()
    var action by remember(tv,version,item.key) { mutableStateOf<AccountAction?>(null) }
    LaunchedEffect(tv,version,item.key) {
        try {
            val result = tv.button(item)
            ensureActive()
            if (version == tv.version.value) action = result?.takeIf { it.target == item.id }?.action
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* No verified button, no action. */ }
    }
    return action
}

@Composable
internal fun AccountFollow(h: HomeState, owner: Film, screen: ChannelScreen) {
    val revision by LocalTvAccount.current.version.collectAsState()
    var verified by remember(screen,owner.key,revision) { mutableStateOf<AccountAction?>(null) }
    val action = verified ?: accountAction(owner)
    LaunchedEffect(screen,action) {
        screen.membership = action?.let { it == AccountAction.UNSUBSCRIBE }
    }
    if(screen.confirmFollow && action != null) {
        ConfirmYouTubeAction(h,owner,action,onConfirmed = { verified = it }) {
            screen.confirmFollow = false
        }
    }
}

@Composable
internal fun ConfirmYouTubeAction(
    h: HomeState, item: Film, action: AccountAction,
    onConfirmed: (AccountAction) -> Unit = {}, close: (Boolean) -> Unit
) = key(h,item.key,action) {
    val tv = LocalTvAccount.current
    val revision = remember(tv) { tv.version.value }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    UpperKeys { key ->
        if (!h.connected || revision != tv.version.value) {
            close(false)
            return@UpperKeys
        }
        if(!busy) when(key) {
            Remote.BACK -> close(false)
            Remote.RIGHT -> confirm = true
            Remote.LEFT -> confirm = false
            Remote.OK -> if(!confirm) close(false) else {
                busy = true
                scope.launch {
                    val changed = try {
                        withTimeoutOrNull(20000) { tv.changeButton(item,action,revision) } == true
                    } catch(e: CancellationException) {
                        // A token refresh may supersede this operation without
                        // cancelling the visible dialog. Never leave it busy.
                        ensureActive()
                        false
                    }
                    catch(_: Exception) { false }
                    ensureActive()
                    if(tv.version.value != revision) {
                        close(false)
                        return@launch
                    }
                    if(item.kind == Kind.CHANNEL) {
                        // Even an unconfirmed change may be visible on a fresh
                        // subscriptions page before the button catches up.
                        val stale = h.fetched.keys.filter { it == "channels" || it.startsWith("subs/") }
                        for(key in stale) {
                            h.fetched.remove(key)
                            h.continuations.remove(key)
                        }
                        if(changed && h.channel == item.id && action == AccountAction.UNSUBSCRIBE) h.channel = ""
                    } else if (changed) {
                        val shelf = if(action.later) "later" else "liked"
                        h.continuations.remove(shelf)
                        h.fetched.remove(shelf)
                    }
                    if (changed) {
                        // confirmAction has already read back this exact control.
                        // Keep focus on the same button without another read.
                        onConfirmed(action.reverse)
                        h.retry++
                    }
                    h.message = if(!changed) "Не удалось подтвердить изменение в YouTube" else when(action) {
                        AccountAction.SUBSCRIBE -> "Подписка оформлена"
                        AccountAction.UNSUBSCRIBE -> "Подписка отменена"
                        AccountAction.LIKE -> "Добавлено в понравившиеся"
                        AccountAction.REMOVE_LIKE -> "Отметка снята"
                        AccountAction.ADD_LATER -> "Добавлено в «Смотреть позже»"
                        AccountAction.REMOVE_LATER -> "Убрано из «Смотреть позже»"
                    }
                    close(true)
                }
            }
            else -> Unit
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(.72f)),contentAlignment=Alignment.Center) {
        Column(Modifier.width(546.dp).background(Panel,RoundedCornerShape(22.dp)).padding(30.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Label(action.label + "?",24,bold=true)
            Label(item.title,19,lines=2)
            val identity = h.profiles.singleOrNull { it.selected }?.identity ?: h.identity
            val handle = identity?.handle?.ifBlank { identity.name }.orEmpty()
            Label(if(handle.isNotEmpty()) "YouTube  ·  $handle" else "Для текущего канала YouTube",16,Muted)
            if(busy) Label("Проверяем изменение в YouTube…",17)
            else Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Chip("Отмена",!confirm)
                Chip(when(action) {
                    AccountAction.REMOVE_LIKE -> "Убрать отметку"
                    AccountAction.REMOVE_LATER -> "Убрать"
                    else -> action.label
                },confirm)
            }
        }
    }
}
