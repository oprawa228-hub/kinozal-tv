package ru.oprawa.kinozal

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme

/** Separate :tabs process. Shares the player and remote dispatch, never the main profile. */
class TabLessonActivity : MainActivity() {
    internal var expanded by mutableStateOf(false)
        private set
    internal var canExpand by mutableStateOf(false)

    internal fun expandOnOk(key: Remote): Boolean {
        if (key != Remote.OK || expanded || !canExpand) return false
        expanded = true
        return true
    }

    private fun leave() {
        if (expanded) expanded = false else finish()
    }

    internal fun showLesson(back: () -> Unit) {
        if (!lessonAction(intent.action)) { finish(); return }
        val film = tabLesson(callingPackage, intent.dataString, intent.getStringExtra("title"),
            intent.getStringExtra("author")) ?: run { finish(); return }
        java.net.CookieHandler.setDefault(null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val library = Library.lesson()
        setContent {
            MaterialTheme {
                BackHandler { if (inputs.isEmpty()) leave() else back() }
                CompositionLocalProvider(LocalLibrary provides library) {
                    LessonWindow(film, library)
                }
            }
        }
    }

    @Composable
    private fun LessonWindow(film: Film, library: Library) {
        BoxWithConstraints(Modifier.fillMaxSize().background(if (expanded) Color.Black else Color(0xBE020709)),
            contentAlignment = Alignment.Center) {
            val scale = if (expanded) 1f else .65f
            val videoWidth = maxWidth * scale
            val videoHeight = maxHeight * scale
            val frame = if (expanded) 0.dp else 6.dp
            val density = LocalDensity.current
            Column(Modifier.background(Color(0xFF132127), RoundedCornerShape(14.dp)).padding(frame)) {
                // Keep one Media3 session and one SurfaceView when changing the window size.
                Box(Modifier.size(videoWidth, videoHeight)) {
                    CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale)) {
                        TubePlayer(film, library, ::leave, {}, false, {}, {}) { false }
                        if (night.active) Box(Modifier.fillMaxSize().background(Color.Black))
                    }
                }
                if (!expanded) {
                    Row(Modifier.width(videoWidth).height(72.dp).padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Label(film.title, 16, bold = true)
                            Label("Гость  ·  Без истории", 13, Color(0xFF8EE6D9))
                        }
                        if (canExpand) ExpandButton()
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandButton() {
    val ink = Color(0xFF062C2A)
    Row(Modifier.highlight(true).background(Color(0xFF72F0DB), CircleShape).padding(17.dp, 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Canvas(Modifier.size(16.dp)) {
            val half = size.width / 2
            for (dx in listOf(-1,1)) for (dy in listOf(-1,1)) {
                val edge = Offset(half + dx * half * .85f, half + dy * half * .85f)
                drawLine(ink, edge, edge - Offset(dx * half * .72f, 0f), 1.8.dp.toPx())
                drawLine(ink, edge, edge - Offset(0f, dy * half * .72f), 1.8.dp.toPx())
            }
        }
        Label("На весь экран", 15, ink, true)
    }
}
