package ru.oprawa.kinozal

import android.graphics.Canvas as Frame
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

// The setting owns the playhead. The same phase always produces the same picture,
// including when paused or used as a thumbnail in another example.
@Composable
internal fun PreviewScene(phase: Float, variant: Int, modifier: Modifier = Modifier,
                          reserveClock: Boolean = false, menuWidth: Dp = 0.dp) {
    val picture = remember(variant, reserveClock) { LakePicture(variant, reserveClock) }
    Canvas(modifier) {
        drawIntoCanvas { picture.draw(it.nativeCanvas, size.width, size.height, phase, menuWidth.toPx()) }
    }
}

private const val TURN = (2 * PI).toFloat()
internal fun outline(data: String): Path = PathParser().parsePathString(data).toPath().asAndroidPath()
internal fun wash(y0: Float, y1: Float, vararg colors: Int) =
    LinearGradient(0f, y0, 0f, y1, colors, null, Shader.TileMode.CLAMP)

internal inline fun Frame.layer(draw: Frame.() -> Unit) {
    val checkpoint = save()
    draw()
    restoreToCount(checkpoint)
}

internal open class Illustration {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    fun ink(color: Int): Paint {
        brush.shader = null
        brush.color = color
        return brush
    }
    fun shade(gradient: Shader): Paint {
        brush.color = android.graphics.Color.WHITE
        brush.shader = gradient
        return brush
    }
}

// Each landscape has its own palette. The paths are shared between thumbnails.
private object Hills {
    val cloud = outline("M0 0 Q1 -4 15 -4 Q18 -12 32 -10 Q46 -26 62 -13 Q76 -13 83 -7 Q104 -7 112 0 Z")
    val far = outline("M-60 92 L25 102 55 73 70 87 121 46 165 88 182 78 244 120 274 98 " +
        "285 105 297 97 319 115 363 75 372 77 400 52 464 107 540 63 V164 H-60 Z")
    val snow = outline("M67 90 L121 46 153 77 128 67 135 80 114 66 90 91 97 76 Z " +
        "M350 87 L363 75 372 77 400 52 434 81 408 71 388 95 394 73 379 88 367 82 Z")
    val rock = outline("M121 46 L165 88 182 78 244 120 267 156 207 150 151 107 130 102 95 133 " +
        "112 91 104 94 Z M400 52 L464 107 525 91 493 160 372 163 406 102 382 123 Z")
    val near = outline("M-60 75 L8 76 41 96 65 93 143 122 163 119 201 138 " +
        "224 129 262 139 288 131 315 138 354 121 367 121 394 104 428 109 486 74 540 89 V158 H-60 Z")
    val shore = outline("M-60 113 Q13 117 67 135 Q98 142 122 139 Q162 149 254 154 H-60 Z " +
        "M540 103 Q484 127 429 134 Q404 140 371 141 Q346 149 298 154 H540 Z")
    val pine = outline("M0 -100 L-10 -69 -5 -72 -17 -49 -9 -52 -23 -27 -14 -31 -30 -5 " +
        "-3 -10 -3 0 3 0 3 -10 28 -4 13 -31 21 -27 8 -53 16 -49 5 -72 10 -69 Z")
    val moon = outline("M7 -23 C-26 -21 -33 25 0 25 Q19 25 25 8 C-6 23 -19 -15 7 -23 Z")
    val bird = outline("M-10 -4 Q-4 -5 0 -1 Q4 -6 10 -4 Q3 -3 0 2 Q-4 -3 -10 -4")
    val blade = outline("M0 0 Q-10 -10 -23 -11 Q-9 -12 -3 -7 Q-13 -21 -11 -31 Q-1 -22 1 -11 " +
        "Q3 -29 17 -38 Q17 -27 7 -12 Q17 -20 27 -18 Q16 -13 9 0 Z")
    val ledge = outline("M-70 229 C16 212 70 224 105 213 Q153 206 217 213 Q260 211 294 219 " +
        "Q323 222 349 235 Q384 231 417 222 Q477 206 563 216 V285 H-70 Z")
    val edge = outline("M69 217 Q95 216 105 213 Q153 206 217 213 Q260 211 294 219 Q323 222 349 235 " +
        "L279 226 292 234 Q247 220 165 224 L141 223 97 226 Z")
}

private class LakePicture(private val variant: Int, private val reserveClock: Boolean) : Illustration() {
    private fun tone(dusk: Long, night: Long, day: Long) =
        when (variant) { 1 -> night; 2 -> day; else -> dusk }.toInt()

    private val sky = wash(0f, 151f,
        tone(0xff65578c, 0xff101434, 0xff2475ba), tone(0xffe78689, 0xff284780, 0xff52c5e1),
        tone(0xffffb16d, 0xff3378a0, 0xffa5e8e3), tone(0xffffdf93, 0xff7ac7cf, 0xffffe6af))
    private val halo = RadialGradient(0f, 0f, 103f,
        tone(0xffffe689, 0x746acfff, 0xaafffdb6), 0, Shader.TileMode.CLAMP)
    private val disc = tone(0xfffff4bd, 0xffd0ffff, 0xfffffff1)
    private val mist = tone(0x71ffe4af, 0x325bb9cd, 0x94fffdef)
    private val peak = tone(0xffc46c76, 0xff335487, 0xff769dba)
    private val rock = tone(0xff9e5773, 0xff243970, 0xff5585a1)
    private val snow = tone(0xffffc08b, 0xff72afdc, 0xffeefbea)
    private val hills = tone(0xff744b71, 0xff212e59, 0xff306980)
    private val forest = tone(0xff453658, 0xff111e40, 0xff224962)
    private val pine = tone(0xff241f3e, 0xff0a122f, 0xff10324a)
    private val lake = wash(154f, 225f,
        tone(0xffffbe80, 0xff60aec0, 0xff78ddd3), tone(0xffb96575, 0xff2e507f, 0xff2d9cae),
        tone(0xff51496b, 0xff141e48, 0xff245274))
    private val ridge = wash(207f, 268f, tone(0xff41304c, 0xff131734, 0xff16435a), 0xff0a1021.toInt())
    private val rim = tone(0xff985165, 0xff375480, 0xff29777d)
    private val ripple = tone(0xccfff5b4, 0xaa9bfcff, 0x99f5ffdd)
    private val leaf = tone(0xff7b425d, 0xff204365, 0xff20817c)
    private val light = tone(0xffffec93, 0xffa0ffdd, 0xfffffdda)

    fun draw(c: Frame, width: Float, height: Float, phase: Float, menuWidth: Float) {
        if (width <= 0f || height <= 0f) return
        val unit = max(height / 270f, width / 550f)
        val span = width / unit
        val angle = phase * TURN
        val wind = sin(angle)
        val wide = ((span - 150f) / 260f).coerceIn(0f, 1f)
        val sun = span * (.78f - .027f * wide)
        c.layer {
            clipRect(0f, 0f, width, height)
            scale(unit, unit)
            translate(0f, (height / unit - 270f) * .46f)
            drawRect(0f, 0f, span, 156f, shade(sky))
            if (variant == 1) for (i in 0..29) {
                val x = span * ((i * 47 + 4) % 97) / 97f
                drawCircle(x, (i * 29 % 80) + 6f, .8f + .43f * sin(i + angle * 2f), ink(disc))
            }
            layer {
                translate(sun, 54f + wide * 5f + 2f * wind)
                drawCircle(0f, 0f, 103f, shade(halo))
                if (variant == 1) drawPath(Hills.moon, ink(disc))
                else drawCircle(0f, 0f, 25f, ink(disc))
            }
            cloud(span * .54f + 13f * wind, 37f, .72f)
            cloud(span * .02f - 9f * wind, 52f, 1.18f)
            cloud(span * .65f + 7f * wind, 96f, .51f)
            if (variant != 1 && wide > .4f) {
                for (i in 0..2) layer {
                    translate(span * .54f + i * 14f + 12f * wind, 31f - i * 5 + 4f * cos(angle + i))
                    scale(.55f + .1f * i, .6f + .54f * sin(angle * 10 + i))
                    drawPath(Hills.bird, ink(forest))
                }
            }
            val depth = .56f + .44f * wide
            layer {
                translate((span - 480f * depth) * .5f + 2f * wind, 0f)
                scale(depth, 1f)
                drawPath(Hills.far, ink(peak))
                drawPath(Hills.rock, ink(rock))
                drawPath(Hills.snow, ink(snow))
                translate(2f * wind, 0f)
                drawPath(Hills.near, ink(hills))
            }
            drawRect(0f, 154f, span, 242f, shade(lake))
            // Rays change length and drift sideways, the shoreline stays fixed.
            for (i in 0..16) {
                val wave = angle * 3f + i * 2.4f
                val x = sun + sin(wave) * (4f + i * .8f)
                val y = 155f + i * 2.25f + i * i * .12f
                val r = (8f + i * .8f) * (1.2f + .63f * cos(wave))
                drawOval(x - r, y, x + r, y + 1.1f + i * .07f, ink(ripple))
            }
            layer {
                translate((span - 480f * depth) * .5f + 6f * wind, 0f)
                scale(depth, 1f)
                drawPath(Hills.shore, ink(forest))
                for (i in 0..14) {
                    tree(365f + i * 9f, 147f - i, 9f + i * 1.7f + (i * 13 % 15), forest)
                    tree(i * 9f, 140f + i * .4f, 45f - i * 2.5f + (i * 7 % 13), forest)
                }
                tree(14f, 213f, 203f, pine)
                tree(51f, 223f, 139f, pine)
                tree(83f, 222f, 92f, pine)
                tree(451f, 218f, 100f, pine)
                tree(489f, 222f, 184f, pine)
            }
            layer {
                translate((span - 480f) * .42f, 0f)
                drawPath(Hills.ledge, shade(ridge))
                drawPath(Hills.edge, ink(rim))
            }
            // The real date and clock share the upper-right corner of the home example.
            layer {
                if (reserveClock) scale(.86f, .86f, span * .44f, 211f)
                // Mirror Home: the landscape stays still and the foreground
                // uses the remaining width. Keep both faces inside the preview.
                val inset = (menuWidth / unit).coerceIn(0f,(span - 262f).coerceAtLeast(0f))
                translate(inset,0f)
                LakeCats.paint(this, span-inset, phase, variant)
            }
            for (i in 0..5) {
                val x = (i * 23f - 4f) * (.20f + .80f * wide)
                val y = 221f + i * 5f
                tuft(x + 4f * wind, y, .83f + .06f * i, wind, if (i % 3 == 1) leaf else pine)
                tuft(span - x + 5f * wind, y, 1f + (i % 3) * .25f, wind, if (i % 3 == 0) leaf else pine)
            }
            for (i in 0..10) {
                val x = span * ((i * 59 + 8) % 97) / 97f
                val y = 139f + i * 29 % 83
                if (x < span * .07f || x > span * .83f)
                    drawCircle(x + 9f * sin(angle + i), y + 5f * cos(2 * angle + i),
                        1.45f + .75f * sin(2 * angle + i * 3), ink(light))
            }
        }
    }

    private fun Frame.tree(x: Float, y: Float, height: Float, color: Int) = layer {
        translate(x, y)
        scale(height / 110f, height / 100f)
        drawPath(Hills.pine, ink(color))
    }

    private fun Frame.cloud(x: Float, y: Float, zoom: Float) = layer {
        translate(x, y)
        scale(zoom, zoom)
        drawPath(Hills.cloud, ink(mist))
    }

    private fun Frame.tuft(x: Float, y: Float, zoom: Float, wind: Float, color: Int) = layer {
        translate(x, y)
        rotate(wind * 5f)
        scale(zoom, zoom)
        drawPath(Hills.blade, ink(color))
    }
}
