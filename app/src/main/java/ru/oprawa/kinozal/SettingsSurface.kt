package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SettingsIdentity(h: HomeState, tv: TvAccount) {
    LaunchedEffect(h,tv) {
        if(h.connected && (h.identity == null || h.profiles.isEmpty())) {
            h.identityLoading = true
            try {
                val details = tv.channelDetails()
                h.profiles = details.profiles
                h.identity = details.identity
            } catch(e: CancellationException) { throw e }
            catch(e: LoginFailure) {
                if (e.issue == LoginIssue.REVOKED) {
                    h.profiles = emptyList()
                    h.identity = null
                }
            }
            catch(_: Exception) { /* Account controls stay available without an identity. */ }
            finally { h.identityLoading = false }
        }
    }
}

@Composable
internal fun AccountPanel(h: HomeState, tv: TvAccount) {
    if(h.connected) ChannelSettings(h,tv) { h.area = h.beforeAccount }
    else AccountScreen(false, tv::login, tv::logout, h.identity) { h.area = h.beforeAccount }
}

@Composable
internal fun PlayerSettingsOverlay(library: Library, back: () -> Unit) {
    val h = remember(library) { HomeState(library).apply { area = Area.SETTINGS } }
    SettingsSurface(h,LocalTvAccount.current,LocalProfileSwitch.current,true,back)
}

// Keep just the cursor while an editor, login or search is open. Neither an
// animation nor a key handler for a hidden screen should remain mounted.
@Composable
internal fun SettingsSurface(h: HomeState, tv: TvAccount, change: (Int) -> Unit, player: Boolean, back: () -> Unit) {
    val place = remember(h) { SettingsPlace(player) }
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    SettingsIdentity(h,tv)
    Box(Modifier.fillMaxSize().background(Base)) {
        when(h.area) {
            Area.ACCOUNT -> AccountPanel(h,tv)
            Area.EDIT_PINS, Area.EDIT_SECTIONS ->
                Editor(h,h.area == Area.EDIT_SECTIONS) { h.area = Area.SETTINGS }
            Area.FIND -> Search(h.find,h.lib,true,{ channel ->
                if(!adding) {
                    adding = true
                    scope.launch {
                        val ok = h.lib.putPins(h.pins + channel)
                        if(ok) h.pinIndex = h.pins.indexOfFirst { it.id == channel.id } + 1
                        else h.message = "Не удалось закрепить канал"
                        adding = false
                        if(h.area == Area.FIND) h.area = Area.EDIT_PINS
                    }
                }
            },{ if(!adding) h.area = Area.EDIT_PINS })
            else -> Settings(h.lib,place,{ h.area = Area.EDIT_PINS },change,back,
                { h.area = Area.EDIT_SECTIONS },h::account,h.identity,h.identityLoading)
        }
    }
}
