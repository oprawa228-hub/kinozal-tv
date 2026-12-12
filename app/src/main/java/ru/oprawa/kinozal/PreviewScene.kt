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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

// The setting owns the playhead. The same phase always produces the same picture,
// including when paused or used as a thumbnail in another example.
@Composable
internal fun PreviewScene(phase: Float, variant: Int, modifier: Modifier = Modifier) {
    val picture = remember(variant) { LakePicture(variant) }
    Canvas(modifier) {
        drawIntoCanvas { picture.draw(it.nativeCanvas, size.width, size.height, phase) }
    }
}

private const val TURN = (2 * PI).toFloat()
private fun outline(data: String): Path = PathParser().parsePathString(data).toPath().asAndroidPath()
private fun wash(y0: Float, y1: Float, vararg colors: Int) =
    LinearGradient(0f, y0, 0f, y1, colors, null, Shader.TileMode.CLAMP)

private inline fun Frame.layer(draw: Frame.() -> Unit) {
    val checkpoint = save()
    draw()
    restoreToCount(checkpoint)
}

private open class Illustration {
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

private class LakePicture(private val variant: Int) : Illustration() {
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

    fun draw(c: Frame, width: Float, height: Float, phase: Float) {
        if (width <= 0f || height <= 0f) return
        val unit = max(height / 270f, width / 550f)
        val span = width / unit
        val angle = phase * TURN
        val wind = sin(angle)
        // Recompose for portrait. Keep the fox on the left third and the sun
        // above its ears rather than cropping a landscape frame down the middle.
        val wide = ((span - 150f) / 260f).coerceIn(0f, 1f)
        val sun = span * (.72f - .063f * wide)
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
                translate(sun, 57f + wide * 28f + 2f * wind)
                drawCircle(0f, 0f, 103f, shade(halo))
                if (variant == 1) drawPath(Hills.moon, ink(disc))
                else drawCircle(0f, 0f, 25f, ink(disc))
            }
            cloud(span * .54f + 13f * wind, 37f, .72f)
            cloud(span * .02f - 9f * wind, 52f, 1.18f)
            cloud(span * .65f + 7f * wind, 96f, .51f)
            if (variant != 1 && wide > .4f) {
                for (i in 0..2) layer {
                    translate(span * .55f + i * 15f + 15f * wind, 70f - i * 5 + 6f * cos(angle + i))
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
            layer {
                translate(span * .39f, 218f)
                val zoom = .785f + .26f * wide
                scale(zoom, zoom)
                LittleFox.paint(this, angle)
            }
            for (i in 0..6) {
                val x = (i * 23f - 4f) * (.44f + .56f * wide)
                val y = 221f + i * 5f
                tuft(x + 4f * wind, y, .83f + .06f * i, wind, if (i % 3 == 1) leaf else pine)
                tuft(span - x + 5f * wind, y, 1f + (i % 3) * .25f, wind, if (i % 3 == 0) leaf else pine)
            }
            for (i in 0..10) {
                val x = span * ((i * 59 + 8) % 97) / 97f
                val y = 139f + i * 29 % 83
                if (x < span * .24f || x > span * .58f)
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

// Coordinates are local to the paws. The head rocks about the neck, while
// the tail pivots independently at the hip and the scarf follows the breeze.
private object LittleFox : Illustration() {
    private val fur = wash(-133f, -54f, 0xffffac37.toInt(), 0xffff7126.toInt(), 0xffd73e20.toInt())
    private val chest = wash(-60f, 0f, 0xffbd3122.toInt(), 0xfff8631d.toInt(), 0xff9b2625.toInt())
    private val tail = wash(-70f, 0f, 0xffffad2d.toInt(), 0xffff6d1b.toInt(), 0xffc63324.toInt())
    private val bib = wash(-88f, -48f, 0xfffff8dd.toInt(), 0xffffd6a4.toInt())
    private val iris = wash(-9f, 9f, 0xff231525.toInt(), 0xff351926.toInt(), 0xff985032.toInt())
    private val scarf = wash(-57f, -31f, 0xff77ece6.toInt(), 0xff10aeb7.toInt(), 0xff156681.toInt())
    private val cream = 0xffffefce.toInt()
    private val rim = 0xffffba49.toInt()
    private val dark = 0xff371d2b.toInt()
    private val white = 0xfffffff4.toInt()

    private val brushTail = outline("M-12 -13 C6 -37 39 -24 62 -51 Q87 -80 105 -76 " +
        "Q118 -77 132 -91 Q132 -67 124 -51 L130 -55 Q123 -33 102 -20 L108 -21 " +
        "Q77 9 -12 -13 Z")
    private val tip = outline("M77 -65 Q91 -77 105 -76 Q118 -77 132 -91 Q132 -67 124 -51 " +
        "L130 -55 Q123 -33 102 -20 L108 -21 Q101 -14 89 -11 Q98 -25 93 -41 L88 -34 Q87 -49 76 -55 L83 -55 Z")
    private val tailLight = outline("M30 -34 Q50 -38 62 -51 Q87 -80 105 -76 Q118 -77 132 -91 " +
        "Q126 -76 105 -73 Q87 -73 64 -47 Q52 -35 30 -34")
    private val back = outline("M-31 -66 Q-22 -51 -35 -36 C-52 -7 -28 -2 -13 -3 L14 -3 " +
        "Q47 -2 32 -33 Q26 -48 32 -61 Z")
    private val breast = outline("M-18 -47 Q-15 -28 -1 -17 L0 -22 6 -13 Q22 -24 25 -45 Z")
    private val paw = outline("M-8 -23 Q0 -17 8 -22 L8 -11 C12 -9 14 -1 7 0 H-6 Q-15 -2 -8 -12 Z")
    private val ribbon = outline("M-23 -52 C-42 -62 -57 -41 -89 -53 L-81 -43 -93 -36 " +
        "C-60 -25 -44 -49 -25 -36 Z")
    private val collar = outline("M-34 -58 Q1 -49 34 -58 L33 -44 Q16 -28 -5 -31 Q-24 -35 -34 -44 Z")
    private val badge = outline("M5 -36 L11 -31 5 -24 -1 -31 Z")
    private val ear = outline("M-54 -98 C-61 -113 -63 -150 -57 -163 " +
        "C-54 -171 -22 -144 -12 -121 L-20 -99 Z")
    private val earInside = outline("M-51 -111 Q-59 -137 -54 -154 Q-37 -144 -26 -123 Z")
    private val fluff = outline("M-50 -113 L-52 -134 -43 -128 -43 -137 -30 -124 Z")
    private val head = outline("M-54 -92 C-48 -121 -25 -131 -6 -130 L-12 -136 Q0 -136 8 -130 " +
        "L4 -135 Q16 -135 21 -128 Q47 -121 53 -92 L61 -84 56 -83 65 -77 " +
        "Q43 -52 5 -48 Q-34 -49 -67 -76 L-58 -82 -63 -83 Z")
    private val mask = outline("M-54 -92 Q-44 -81 -26 -80 Q-13 -79 -2 -84 Q6 -88 14 -84 " +
        "Q36 -75 53 -92 L61 -84 56 -83 65 -77 Q48 -66 43 -66 L48 -66 " +
        "Q24 -48 5 -48 Q-15 -47 -43 -64 L-37 -64 Q-56 -67 -67 -76 L-58 -82 -63 -83 Z")
    private val glow = outline("M5 -130 Q9 -132 4 -135 Q16 -135 21 -128 Q47 -121 53 -92 " +
        "L61 -84 49 -89 Q39 -122 5 -130")
    private val brow = outline("M-9 -1 Q-5 -6 3 -5 Q9 -4 7 0 Q6 2 0 0 Q-6 0 -9 3 Z")
    private val blink = outline("M-9 1 Q0 -10 9 1 Q0 -4 -9 1")
    private val nose = outline("M-1 -79 Q5 -83 13 -79 Q15 -76 6 -71 Q-4 -75 -1 -79")
    private val smile = outline("M-6 -70 Q1 -67 6 -72 Q12 -68 18 -71 " +
        "Q15 -68 14 -68 C11 -58 2 -57 -2 -68 Q-5 -68 -6 -70")
    private val tongue = outline("M1 -64 Q5 -68 11 -64 Q6 -57 1 -64")

    fun paint(canvas: Frame, t: Float) = with(canvas) {
        drawOval(-54f, -11f, 100f, 5f, ink(0x73160c26))
        layer {
            rotate(4f * sin(t * 3f) + 1.5f * sin(t), 12f, -18f)
            drawPath(brushTail, shade(tail))
            drawPath(tip, ink(cream))
            drawPath(tailLight, ink(0xffffd378.toInt()))
        }
        layer {
            rotate(6f * sin(t * 4f), -23f, -43f)
            drawPath(ribbon, shade(scarf))
        }
        drawPath(back, shade(chest))
        drawPath(breast, ink(cream))
        for (i in -1..1 step 2) layer {
            translate(4f + 12f * i, 0f)
            drawPath(paw, ink(dark))
            drawOval(-4f, -7f, 3f, -4f, ink(0xff673133.toInt()))
        }
        translate(0f, 1.45f * sin(4f * t))
        drawPath(collar, shade(scarf))
        drawPath(badge, ink(0xffffcc50.toInt()))
        drawCircle(5f, -31f, 2f, ink(white))
        rotate(3f * sin(2 * t) - 3f, 2f, -57f)
        val twitch = 9f * max(0f, cos(t * 8)) * max(0f, -cos(t * 2))
        for (i in -1..1 step 2) layer {
            scale(i.toFloat(), 1f)
            if (i == 1) rotate(-twitch, -36f, -112f)
            drawPath(ear, ink(rim))
            drawPath(earInside, ink(0xff853138.toInt()))
            drawPath(fluff, ink(0xffffa179.toInt()))
        }
        drawPath(head, shade(fur))
        drawPath(glow, ink(rim))
        drawPath(mask, shade(bib))
        val open = ((abs(cos(1.5f * t)) - .035f) * 9f).coerceIn(0f, 1f)
        for (i in -1..1 step 2) layer {
            translate(5f + 23f * i, -94f)
            layer {
                scale(-i.toFloat(), 1f)
                translate(0f, -14f)
                drawPath(brow, ink(cream))
            }
            if (open <= .15f) {
                drawPath(blink, ink(dark))
            } else {
                scale(1f, open)
                drawOval(-8f, -10f, 8f, 10f, shade(iris))
                drawCircle(1f + sin(t), -1f, 6f, ink(0xff211729.toInt()))
                drawCircle(3f, -5f, 3.1f, ink(white))
                drawCircle(-3f, 3f, 1.55f, ink(cream))
            }
        }
        drawPath(smile, ink(dark))
        drawPath(tongue, ink(0xfff97269.toInt()))
        drawPath(nose, ink(dark))
        drawOval(5f, -79f, 10f, -77f, ink(0xffad6460.toInt()))
        for (i in -1..1 step 2) {
            drawCircle(5f + i * 18f, -72f, 1.4f, ink(0xffcf7960.toInt()))
            drawCircle(5f + i * 23f, -74f, 1.1f, ink(0xffcf7960.toInt()))
        }
    }
}
