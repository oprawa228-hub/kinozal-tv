package ru.oprawa.kinozal

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import ru.oprawa.kinozal.Setting.*

private const val homeShape = "M3 10 L12 2.8 L21 10 V21 H15 V14 H9 V21 H3 Z"
private const val sliders = "M3 6 H8 M12 6 H21 M3 17 H13 M17 17 H21 M8 4 H12 V8 H8 Z M13 15 H17 V19 H13 Z"
private const val playShape = "M4 5 Q4 3 6 4 L20 11 Q22 12 20 13 L6 21 Q4 22 4 20 Z"
private const val clockShape = "M12 2.4 A9.6 9.6 0 1 1 11.99 2.4 Z M12 6.4 V12 L16 14.5"
private const val textShape = "M2 5 H14 M8 5 V20 M13 20 L17.5 10 L22 20 M15 16 H20"
private const val bookmark = "M6 3.5 H18 V21 L12 17 L6 21 Z"
private const val history = "M2 5 V10 H7 M2.3 10 A9.5 9.5 0 1 1 4.5 18 M12 6 V12 L16 14"
private const val search = "M10 3 A7 7 0 1 1 9.9 3 Z M15 15 L21 21"
private const val remove = "M3 6 H21 M9 3 H15 M6 6 L7 21 H17 L18 6 M10 10 V17 M14 10 V17"
private const val screen = "M3 4 H21 V18 H3 Z M8 21 H16"
private const val grid = "M3 4 H10 V10 H3 Z M14 4 H21 V10 H14 Z M3 14 H10 V20 H3 Z M14 14 H21 V20 H14 Z"
private const val skip = "M4 5 L15 12 L4 19 Z M19 5 V19"
private const val portrait = "M8 2.5 H16 Q18 2.5 18 5 V19 Q18 21.5 16 21.5 H8 Q6 21.5 6 19 V5 Q6 2.5 8 2.5 Z M10 9 L14 12 L10 15 Z"
private const val live = "M9 8 Q5 12 9 16 M6 5 Q-1 12 6 19 M15 8 Q19 12 15 16 M18 5 Q25 12 18 19 M12 11 A1 1 0 1 1 11.9 11 Z"

private fun glyphShape(item: Setting?, group: SettingsGroup?): String {
    if(group != null) return when(group) {
        SettingsGroup.HOME -> homeShape
        SettingsGroup.PLAYER -> playShape
        SettingsGroup.LIVE -> live
        SettingsGroup.SHORTS -> portrait
        SettingsGroup.SPONSOR -> skip
        SettingsGroup.EXTRA -> sliders
        else -> ""
    }
    return when(item) {
        CLOCK,TIMEOUT -> clockShape
        MOTION -> "M2 7 H9 M2 12 H6 M2 17 H9 M12 5 L21 12 L12 19 Z"
        SECTIONS -> "M4 6 H5 M4 12 H5 M4 18 H5 M10 6 H20 M10 12 H20 M10 18 H20"
        MARKS -> "M2 12 H22 M7 9 V15 M17 9 V15"
        SKIP -> skip
        RESUME -> playShape
        HIDDEN -> "M3 3 L21 21 M10 5 Q17 4 22 12 L19 16 M5 7 L2 12 Q7 21 17 18"
        PINS -> bookmark
        PREFETCH,AHEAD -> grid
        READ_PAUSE -> "M7 5 H9 V19 H7 Z M15 5 H17 V19 H15 Z"
        CHAT_SIDE -> "M3 4 H21 V20 H3 Z M14 4 V20"
        CHAT_WIDTH -> "M2 12 H22 M7 7 L2 12 L7 17 M17 7 L22 12 L17 17"
        READ_SIZE,LARGE,CAPTION_SIZE,CHAT_SIZE -> textShape
        RANK -> "M3 6 H14 M3 12 H11 M3 18 H8 M18 5 V19 M14 15 L18 19 L22 15"
        BUTTONS -> sliders
        HINT -> "M12 3 V20 M4 12 L12 20 L20 12"
        SHORT_PANEL -> "M2 5 H22 V19 H2 Z M6 15 H8 M11 15 H13 M16 15 H18"
        SHORT_PREVIEW -> "M2 4 H22 V20 H2 Z M8 4 V20 M4.5 9 H5.5 M4.5 12 H5.5 M13 9 L17 12 L13 15 Z"
        QUALITY -> screen
        REPEAT -> "M3 11 V9 Q3 6 6 6 H21 M17 2 L21 6 L17 10 M21 13 V15 Q21 18 18 18 H3 M7 14 L3 18 L7 22"
        DIRECT -> "M5 10 L12 3 L15 6 M9 9 L15 15 M19 14 L12 21 L9 18 M6 12 L3 15 M18 12 L21 9"
        BUFFER -> "M3 19 V15 H6 V19 Z M10 19 V10 H13 V19 Z M17 19 V5 H20 V19 Z"
        CLEAR_VIEWS,CLEAR_SEARCH -> remove
        SAVE_SEARCH,INDEX -> search
        UPDATE -> "M12 2 V15 M7 10 L12 15 L17 10 M4 16 V21 H20 V16"
        else -> history
    }
}

@Composable
internal fun SettingGlyph(item: Setting?, group: SettingsGroup?, tint: Color, modifier: Modifier) {
    val action = when {
        group == SettingsGroup.READING -> NativeAction.COMMENTS
        group == SettingsGroup.ACCOUNT -> NativeAction.CHANNEL
        group != null -> null
        else -> when(item) {
            ACCOUNT,PROFILE,CHAT_ICONS,READ_AVATARS -> NativeAction.CHANNEL
            CHAT -> NativeAction.CHAT
            SOUND -> NativeAction.AUDIO
            SUBTITLES -> NativeAction.CAPTIONS
            SPEED,BOOST -> NativeAction.SPEED
            ABOUT -> NativeAction.DETAILS
            else -> null
        }
    }
    if(action != null) return PlayerGlyph(action,tint,modifier)
    val path = remember(item,group) { PathParser().parsePathString(glyphShape(item,group)).toPath() }
    Canvas(modifier) {
        val scale = size.minDimension / 24f
        withTransform({ scale(scale,scale,Offset.Zero) }) {
            drawPath(path,tint,style=Stroke(1.75f,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}
