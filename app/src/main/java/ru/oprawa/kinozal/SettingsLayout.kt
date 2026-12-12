package ru.oprawa.kinozal

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import ru.oprawa.kinozal.Setting.*

internal val SettingsMint = Color(0xff90e6c6)

internal fun settingWindow(index: Int, count: Int) = (index-5).coerceIn(0,(count-8).coerceAtLeast(0))

@Composable
internal fun SettingsLayout(lib: Library, place: SettingsPlace, item: Setting, rows: List<Setting>,
                            choices: List<String>, cursor: Int?, selected: Int, identity: AccountIdentity?,
                            loading: Boolean, message: String?) {
    val group = place.group
    val root = !place.inside
    val heading = if(root) "Настройки" else if(cursor != null) item.title else group.title
    val count = if(root) SettingsGroup.entries.size else if(cursor != null) choices.size else rows.size
    val at = if(root) group.ordinal else cursor ?: rows.indexOf(item)
    val first = settingWindow(at,count)
    val confirmation = item == CLEAR_VIEWS || item == CLEAR_SEARCH || item == INDEX
    Column(Modifier.fillMaxSize().background(Base).padding(horizontal=38.dp,vertical=25.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).background(Color(0xff222427),CircleShape),contentAlignment=Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack,null,Modifier.size(18.dp),tint=White)
            }
            Spacer(Modifier.width(13.dp))
            Label(heading,25,bold=true,modifier=Modifier.weight(1f))
            Label(if(cursor != null && !confirmation) "Предпросмотр варианта" else "Предпросмотр",14,Muted)
        }
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(37.dp)) {
            Column(Modifier.width(351.dp).fillMaxHeight()) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    for(i in first until minOf(count,first+8)) {
                        when {
                            root -> {
                                val g = SettingsGroup.entries[i]
                                val status = when(g) {
                                    SettingsGroup.ACCOUNT -> ACCOUNT.value(lib)
                                    SettingsGroup.SPONSOR -> if(lib.mode == SkipMode.OFF && lib.marks)
                                        "Только метки" else modeLabel(lib.mode)
                                    else -> ""
                                }
                                PreferenceRow(g.title,at==i,group=g,value=status)
                            }
                            cursor != null -> PreferenceRow(choices[i],cursor==i,checked=!confirmation && i==selected,
                                destructive=(item==CLEAR_SEARCH || item==CLEAR_VIEWS) && i==1)
                            else -> {
                                val row = rows[i]
                                val toggle = row.toggle?.let { lib.flag(it,row.default) }
                                PreferenceRow(row.title,at==i,item=row,value=row.value(lib),on=toggle)
                            }
                        }
                    }
                }
                Row(Modifier.height(28.dp).fillMaxWidth().padding(start=5.dp),verticalAlignment=Alignment.CenterVertically) {
                    if(message != null) Label(message,13,SettingsMint,lines=2)
                    else {
                        val action = when {
                            root -> "Открыть"
                            cursor != null -> if(confirmation) "Выбрать" else "Применить"
                            item.toggle != null -> if(lib.flag(item.toggle,item.default)) "Выключить" else "Включить"
                            choices.isNotEmpty() -> "Выбрать"
                            else -> "Открыть"
                        }
                        Label("OK",11,White,true,modifier=Modifier.border(1.dp,Muted.copy(.55f),RoundedCornerShape(5.dp))
                            .padding(horizontal=5.dp,vertical=2.dp))
                        Spacer(Modifier.width(7.dp))
                        Label(action,13,Muted)
                        Spacer(Modifier.weight(1f))
                        if(count>8) Label("${at+1}  /  $count",13,Muted)
                    }
                }
            }
            SettingsPreview(lib,item,cursor,identity,loading,if(root) group else null)
        }
    }
}

@Composable
private fun PreferenceRow(title: String, focused: Boolean, item: Setting? = null, group: SettingsGroup? = null,
                          value: String = "", on: Boolean? = null, checked: Boolean = false, destructive: Boolean = false) {
    val tint = when {
        destructive && focused -> White
        focused -> Base
        destructive -> Color(0xffff8290)
        else -> White
    }
    val shape = RoundedCornerShape(12.dp)
    val bg = when {
        focused && destructive -> Red
        focused -> White
        checked -> Panel
        else -> Color.Transparent
    }
    Row(Modifier.fillMaxWidth().height(45.dp).highlight(focused).background(bg,shape)
        .semantics(mergeDescendants=true) {
            if(on != null) stateDescription = if(on) "Включено" else "Выключено"
            if(checked) selected = true
        }.padding(horizontal=14.dp),
        horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
        if(item!=null || group!=null) SettingGlyph(item,group,tint,Modifier.size(21.dp))
        Label(title,16,tint,focused || group!=null,modifier=Modifier.weight(1f))
        val status = if(focused) Color(0xff34383e) else Muted
        if(on!=null) {
            if(item == LARGE) Label(value,13,status)
            SettingSwitch(on,focused)
        } else {
            if(value.isNotEmpty() && item!=ABOUT) Label(value,14,status,modifier=Modifier.widthIn(max=140.dp))
            if(checked) Icon(Icons.Default.Check,null,Modifier.size(21.dp),if(focused) Base else SettingsMint)
            if(group!=null || item!=null && (value.isEmpty() || item==ABOUT || item==HIDDEN || item==PINS))
                Label("›",22,status)
        }
    }
}

@Composable
internal fun AboutOprawaTube(update: () -> Unit, back: () -> Unit) {
    RemoteHandler { when(it) {
        Remote.LEFT,Remote.BACK -> back()
        Remote.OK -> update()
        else -> Unit
    } }
    Row(Modifier.fillMaxSize().background(Base).padding(48.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(48.dp)) {
        Column(Modifier.width(310.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
            Image(painterResource(R.drawable.mark),null,Modifier.size(72.dp))
            Label("OprawaTube",35,bold=true)
            Label("Android TV   ·   oprawa228-hub",16,Muted)
            Label(BuildConfig.VERSION_NAME+"  ("+BuildConfig.VERSION_CODE+")",16)
            Label("GitHub Releases   ·   Preview",15,Muted)
            Spacer(Modifier.height(12.dp))
            Chip("Обновление",true)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Label("Что нового",25,bold=true)
            listOf(
                "Preview 11" to "Shorts из бокового меню. Выбор звука, боковая панель и подготовка следующего ролика.",
                "Preview 10" to "Новое имя и логотип OprawaTube. Настройки из плеера, живые примеры, редактор кнопок и выбор стороны чата.",
                "Preview 9" to "Переход на канал из плеера, рекомендации к ролику, история просмотров и русский звук."
            ).forEach { (version,note) ->
                Spacer(Modifier.height(4.dp))
                Label(version,16,SettingsMint,true)
                Label(note,16,lines=4)
            }
        }
    }
}


@Composable
internal fun SettingSwitch(on: Boolean, focused: Boolean) {
    Box(Modifier.size(34.dp,19.dp).background(when {
        on && focused -> Color(0xff137958)
        on -> SettingsMint
        focused -> Color(0xffbec2c9)
        else -> Color(0xff484d55)
    },CircleShape).padding(3.dp)) {
        Box(Modifier.align(if(on) Alignment.CenterEnd else Alignment.CenterStart)
            .size(13.dp).background(if(on && !focused) Base else White,CircleShape))
    }
}
