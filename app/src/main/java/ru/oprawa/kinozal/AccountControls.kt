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
}

internal val AccountAction.label get() = when(this) {
    AccountAction.SUBSCRIBE -> "Подписаться"
    AccountAction.UNSUBSCRIBE -> "Отписаться"
    AccountAction.LIKE -> "Нравится"
    AccountAction.REMOVE_LIKE -> "Убрать отметку «Нравится»"
}

private val AccountAction.reverse get() = when(this) {
    AccountAction.SUBSCRIBE -> AccountAction.UNSUBSCRIBE
    AccountAction.UNSUBSCRIBE -> AccountAction.SUBSCRIBE
    AccountAction.LIKE -> AccountAction.REMOVE_LIKE
    AccountAction.REMOVE_LIKE -> AccountAction.LIKE
}

// A successful HTTP exchange alone does not establish that the account changed.
// Never retry a write, even on a timeout. Re-read only the targeted control.
internal suspend fun confirmAction(
    item: Film, expected: AccountAction, read: suspend (Film) -> AccountButton?,
    send: suspend (AccountButton) -> Unit
): Boolean {
    val type = if(expected == AccountAction.LIKE || expected == AccountAction.REMOVE_LIKE) Kind.VIDEO else Kind.CHANNEL
    require(item.youtube && item.kind == type && Resource(type,item.id).valid)
    val fresh = read(item)?.takeIf { it.target == item.id && it.action == expected } ?: return false
    currentCoroutineContext().ensureActive()
    send(fresh)
    currentCoroutineContext().ensureActive()
    val after = read(item)
    return after?.target == item.id && after.action == expected.reverse
}

@Composable
internal fun accountAction(item: Film, refresh: Int): AccountAction? {
    if(!LocalLibrary.current.signedIn || !item.youtube ||
        item.kind == Kind.PLAYLIST || !Resource(item.kind,item.id).valid) return null
    val tv = LocalTvAccount.current
    var action by remember(tv,item.key,refresh) { mutableStateOf<AccountAction?>(null) }
    LaunchedEffect(tv,item.key,refresh) {
        try {
            val result = tv.button(item)
            ensureActive()
            action = result?.takeIf { it.target == item.id }?.action
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* No verified button, no action. */ }
    }
    return action
}

@Composable
internal fun AccountFollow(h: HomeState, owner: Film, screen: ChannelScreen) {
    var refresh by remember(screen) { mutableIntStateOf(0) }
    val action = accountAction(owner,refresh)
    LaunchedEffect(screen,action) {
        screen.membership = action?.let { it == AccountAction.UNSUBSCRIBE }
    }
    if(screen.confirmFollow && action != null) {
        ConfirmYouTubeAction(h,owner,action) { submitted ->
            screen.confirmFollow = false
            if(submitted) refresh++
        }
    }
}

@Composable
internal fun ConfirmYouTubeAction(h: HomeState,item: Film,action: AccountAction,close: (Boolean) -> Unit) {
    val tv = LocalTvAccount.current
    val revision = remember(tv) { tv.version.value }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    UpperKeys { key ->
        if(!busy) when(key) {
            Remote.BACK -> close(false)
            Remote.RIGHT -> confirm = true
            Remote.LEFT -> confirm = false
            Remote.OK -> if(!confirm) close(false) else {
                busy = true
                scope.launch {
                    val changed = try {
                        withTimeoutOrNull(20000) { tv.changeButton(item,action,revision) } == true
                    } catch(e: CancellationException) { throw e }
                    catch(_: Exception) { false }
                    ensureActive()
                    if(tv.version.value != revision) return@launch
                    if(item.kind == Kind.CHANNEL) {
                        val stale = h.fetched.keys.filter { it == "channels" || it.startsWith("subs/") }
                        for(key in stale) {
                            h.fetched.remove(key)
                            h.continuations.remove(key)
                        }
                        if(h.channel == item.id && action == AccountAction.UNSUBSCRIBE && changed) h.channel = ""
                    } else {
                        h.continuations.remove("liked")
                        h.fetched.remove("liked")
                    }
                    h.retry++
                    h.message = if(!changed) "Не удалось подтвердить изменение в YouTube" else when(action) {
                        AccountAction.SUBSCRIBE -> "Подписка оформлена"
                        AccountAction.UNSUBSCRIBE -> "Подписка отменена"
                        AccountAction.LIKE -> "Добавлено в понравившиеся"
                        AccountAction.REMOVE_LIKE -> "Отметка снята"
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
                Chip(if(action == AccountAction.REMOVE_LIKE) "Убрать отметку" else action.label,confirm)
            }
        }
    }
}
