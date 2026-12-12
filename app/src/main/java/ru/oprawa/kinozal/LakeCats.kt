package ru.oprawa.kinozal

import android.graphics.Canvas as Frame
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// The cats share a silhouette, but have different masks, fur, eyes and gestures.
// All contours and shaders live across frames, including the small menu tiles.
internal object LakeCats : Illustration() {
    private val snow = 0xfffefdfb.toInt()
    private val shadeWhite = 0xffe6e3e5.toInt()
    private val dark = 0xff302a30.toInt()
    private val pupil = 0xff151820.toInt()
    private val pink = 0xfff3a5ab.toInt()
    private val white = 0xffffffff.toInt()
    private val gold = 0xffffca59.toInt()

    private val fur = wash(-45f, 56f, 0xffd7d4d7.toInt(), snow, white, 0xffe1e0e5.toInt())
    private val masyusya = wash(-50f, 19f, 0xff29262a.toInt(), 0xff51443d.toInt(), 0xff826e5c.toInt())
    private val moisey = wash(-48f, 24f, 0xff423933.toInt(), 0xff927d67.toInt(), 0xffc8b49a.toInt())
    private val nosePatch = wash(-7f, 21f, 0xff928271.toInt(), 0xff68422d.toInt(), 0xff492b24.toInt())
    private val cocoa = 0xff292427.toInt()
    private val chest = wash(-105f, 0f, 0xffaaa8b1.toInt(), snow, shadeWhite, 0xffc9c8d1.toInt())
    private val plume = wash(-80f, 0f, 0xff706155.toInt(), 0xff463d39.toInt(), 0xff28272b.toInt())
    private val bib = wash(-62f, -8f, 0xffb6b3be.toInt(), 0xfff5f4f4.toInt(), white)
    private val earFur = wash(-75f, -20f, 0xff322d2d.toInt(), 0xff716359.toInt())
    private val velvet = wash(-59f, -24f, 0xff9f776e.toInt(), 0xffe2baa4.toInt())
    private val olive = wash(-12f, 12f, 0xff394638.toInt(), 0xff899954.toInt(), 0xffc5d98c.toInt())
    private val sage = wash(-12f, 12f, 0xff294038.toInt(), 0xff6fa06b.toInt(), 0xffc2dd91.toInt())
    private val blueScarf = wash(-70f, -34f, 0xffa4efff.toInt(), 0xff49c8ff.toInt(), 0xff2376c1.toInt())
    private val roseScarf = wash(-70f, -34f, 0xffffceec.toInt(), 0xffff85bc.toInt(), 0xffdc407d.toInt())
    private val glow = RadialGradient(0f,0f,18f,0xbffff677.toInt(),0, Shader.TileMode.CLAMP)
    private val spark = outline("M0 -7 Q1 -1 6 0 Q1 1 0 7 Q-1 1 -6 0 Q-1 -1 0 -7")
    private val love = outline("M0 -5 C-9 -16 -22 -3 0 11 C22 -3 9 -16 0 -5")

    // Feet sit on y=0. Fur tufts and rings follow the moving tail, rooted at the hip.
    private val tail = outline("M16 -9 Q41 -29 56 -34 C79 -43 64 -69 91 -75 L90 -71 " +
        "Q100 -78 108 -71 L104 -70 C130 -58 94 -16 76 -14 L81 -13 Q57 -1 16 -9")
    private val rings = outline("M72 -52 Q90 -54 101 -36 L95 -29 Q86 -45 69 -46 Z " +
        "M57 -35 Q74 -33 81 -17 L73 -13 Q68 -29 50 -31 Z")
    private val tailEnd = outline("M80 -69 Q84 -73 91 -75 L90 -71 Q100 -78 108 -71 L104 -70 " +
        "Q116 -65 109 -49 Q100 -63 91 -61 L94 -56 Q88 -62 77 -61 Z")
    private val body = outline("M-36 -76 Q-38 -53 -47 -39 L-43 -40 C-70 -3 -28 0 -6 -3 " +
        "L24 -3 Q59 -6 45 -37 L49 -35 Q37 -57 36 -80 Z")
    private val ruff = outline("M-36 -61 Q-37 -45 -45 -39 L-39 -39 Q-43 -31 -47 -29 " +
        "Q-39 -28 -34 -35 Q-35 -22 -23 -16 L-25 -22 Q-21 -15 -10 -11 L-11 -16 " +
        "Q-6 -11 0 -7 L6 -15 L8 -11 Q19 -14 24 -22 L24 -17 Q33 -23 35 -35 " +
        "Q40 -29 47 -30 L41 -39 46 -37 Q38 -50 39 -62 Z")
    private val foreleg = outline("M-14 -7 Q-11 -19 -15 -30 L-10 -25 L-9 -32 " +
        "Q-3 -26 1 -28 L4 -32 Q12 -23 12 -5 Z")
    // Moisey has a low, round, mostly white body. The tabby markings on his
    // flanks are separate patches. Masyusya has a much darker back and tail.
    private val belly = outline("M-43 -122 C-63 -115 -80 -86 -81 -62 L-85 -66 " +
        "Q-88 -55 -85 -50 L-90 -54 C-100 -15 -73 -3 -46 -3 Q-19 1 11 -3 " +
        "C65 2 108 -14 89 -68 L86 -63 Q84 -100 57 -116 Z")
    private val patch = outline("M60 -108 Q80 -92 84 -73 L86 -63 89 -68 Q97 -46 90 -29 " +
        "Q83 -27 76 -34 L79 -33 Q68 -41 70 -53 L65 -49 Q65 -62 60 -65 Z")
    private val sideSpot = outline("M-87 -49 Q-78 -43 -72 -44 L-74 -40 Q-65 -39 -64 -29 " +
        "L-66 -30 Q-62 -24 -66 -19 L-71 -20 Q-78 -16 -86 -25 Q-92 -35 -87 -49 Z")
    private val mane = outline("M-52 -108 Q-64 -104 -73 -87 L-69 -89 Q-80 -77 -78 -57 L-73 -63 " +
        "Q-74 -44 -56 -28 L-57 -36 Q-45 -20 -21 -16 L-25 -22 Q-11 -12 7 -12 " +
        "L3 -16 Q34 -13 52 -31 L49 -24 Q72 -36 72 -59 L77 -54 Q81 -83 60 -100 Z")
    private val bibShade = outline("M-54 -49 Q-49 -27 -22 -21 L-28 -29 Q-16 -23 -12 -24 " +
        "Q-44 -33 -54 -49 M53 -51 Q50 -31 26 -20 L32 -28 19 -24 Q40 -34 53 -51")
    private val sleeve = outline("M-37 -45 Q-25 -39 -16 -33 L-13 -6 -32 -6 Q-37 -24 -37 -45")
    private val scarf = outline("M-41 -72 Q0 -57 41 -72 L38 -53 Q28 -46 3 -39 L-1 -36 " +
        "Q-22 -41 -39 -53 Z")
    private val scarfLight = outline("M-38 -58 Q-9 -48 32 -55 Q-6 -44 -38 -58 M15 -46 Q27 -51 35 -51 L33 -50 Z")
    private val ribbon = outline("M26 -61 C39 -64 45 -43 69 -52 L62 -42 L69 -38 " +
        "Q53 -28 29 -48 Z")
    private val toes = outline("M-14 -4 Q-14 -14 -5 -15 Q2 -19 7 -14 Q14 -13 14 -5 " +
        "Q14 1 0 1 Q-14 1 -14 -4 Z")
    private val toeLines = outline("M-6 0 Q-7 -4 -4 -7 L-4 0 Z M4 0 Q4 -4 3 -7 Q7 -4 6 0 Z")
    private val arm = outline("M-4 10 C6 9 10 5 10 0 Q11 -24 9 -49 L-10 -49 " +
        "C-8 -31 -24 1 -4 10")
    private val pawPads = outline("M-7 1 Q-4 -5 0 -5 Q4 -5 7 1 Q10 8 3 6 Q0 5 -3 6 Q-10 8 -7 1")

    // The asymmetric blaze crosses the eye on the viewer's left. The other
    // eye is set in the dark cap and has a small dark inner corner.
    private val ear = outline("M-52 -12 C-61 -30 -59 -63 -53 -71 L-50 -67 Q-51 -72 -48 -71 " +
        "Q-30 -64 -13 -36 L-18 -14 Z")
    private val innerEar = outline("M-50 -16 C-56 -27 -55 -52 -49 -62 Q-30 -53 -23 -33 Z")
    private val tuft = outline("M-51 -28 Q-57 -36 -55 -49 L-48 -39 L-50 -52 Q-44 -48 -39 -41 " +
        "L-39 -48 Q-34 -43 -28 -33 Z")
    private val head = outline("M-59 -4 Q-54 -34 -19 -45 L-23 -49 Q-11 -50 -4 -47 " +
        "L-7 -51 Q4 -52 14 -46 L12 -50 Q25 -47 31 -41 Q52 -33 59 -4 " +
        "Q62 5 66 8 L63 8 Q67 18 65 24 L61 21 Q57 39 36 45 L40 46 " +
        "Q25 54 10 52 L4 55 -2 53 -11 55 -11 52 Q-28 53 -41 46 L-37 45 " +
        "Q-59 38 -62 22 L-66 26 Q-68 17 -63 7 L-67 9 Q-62 4 -59 -4 Z")
    private val crown = "M-59 -4 Q-54 -34 -19 -45 L-23 -49 Q-11 -50 -4 -47 " +
        "L-7 -51 Q4 -52 14 -46 L12 -50 Q25 -47 31 -41 Q52 -33 59 -4 Q62 5 66 8 L63 8 "
    private val darkCap = outline(crown + "Q65 15 64 18 Q59 16 53 20 L54 17 " +
        "Q45 21 29 15 L34 14 Q18 14 12 6 Q11 -8 12 -16 L9 -12 L5 -26 " +
        "L2 -20 -2 -32 -5 -25 -10 -28 Q-15 -18 -29 -14 L-26 -13 " +
        "Q-37 -6 -41 5 L-40 1 Q-49 14 -59 15 L-56 12 -64 14 -63 7 -67 9 Q-62 4 -59 -4 Z")
    private val tabbyCap = outline(crown + "Q54 18 40 19 L44 16 Q32 17 20 10 L21 13 " +
        "Q12 11 9 5 L3 0 -7 4 Q-13 12 -23 13 L-20 10 Q-34 18 -46 16 " +
        "L-42 19 Q-58 17 -63 7 L-67 9 Q-62 4 -59 -4 Z")
    private val blaze = outline("M-16 -23 L-10 -21 -9 -27 -4 -24 0 -35 5 -24 8 -28 " +
        "L10 -19 L15 -23 Q7 -11 10 8 L-10 8 Q-9 -9 -16 -23 Z")
    private val bridge = outline("M-8 1 Q-4 -5 1 -5 L0 -7 Q10 -4 10 6 " +
        "Q13 17 7 19 L-7 19 Q-13 14 -8 1 Z")
    private val fringe = outline("M-29 -40 Q-22 -35 -17 -26 L-18 -40 -22 -44 Z " +
        "M-14 -46 Q-12 -37 -6 -32 L-8 -44 -3 -36 -3 -46 Z M5 -46 " +
        "Q9 -37 14 -32 L12 -44 Z M19 -44 L16 -19 Q22 -24 28 -40 Z")
    private val stripes = outline("M-31 -40 Q-29 -24 -20 -19 Q-23 -32 -24 -43 Z " +
        "M-20 -44 Q-17 -32 -9 -27 L-14 -45 Z M-7 -46 Q-5 -32 0 -24 L6 -46 " +
        "L0 -43 Z M13 -45 L9 -26 Q18 -32 20 -44 Z M25 -43 Q19 -27 20 -18 " +
        "Q29 -26 31 -40 Z")
    private val temple = outline("M-56 -12 Q-47 -9 -35 -5 Q-42 -12 -54 -17 Z " +
        "M-60 0 Q-50 7 -43 6 Q-53 2 -57 -5 Z")
    private val tear = outline("M13 1 Q9 7 11 12 Q15 11 18 8 Z")
    private val muzzle = outline("M0 13 Q-15 5 -25 15 C-35 30 -10 34 0 25 " +
        "C10 34 35 30 25 15 Q15 5 0 13 Z")
    private val blink = outline("M-12 0 Q-1 7 12 0 Q0 14 -12 0")
    private val happy = outline("M-12 3 Q-1 -12 12 3 Q-1 -5 -12 3")
    private val spot = outline("M5 18 Q9 14 15 16 L14 17 Q19 18 17 25 L15 24 Q10 26 6 23 Z")
    private val nose = outline("M-7 14 Q-7 11 0 11 Q8 11 7 14 Q6 18 0 21 Q-6 18 -7 14")
    private val smile = outline("M-9 23 Q-5 25 0 19 Q5 25 9 23 L6 26 Q0 33 -6 26 Z")
    private val tongue = outline("M-4 27 Q0 24 4 27 Q0 31 -4 27")
    private val pout = outline("M-10 23 Q-4 25 0 19 Q4 25 10 23 Q6 28 0 23 Q-6 28 -10 23")
    private val whiskers = outline("M-25 23 Q-52 15 -76 24 Q-51 17 -25 23 M-25 26 " +
        "Q-54 25 -75 39 Q-50 22 -25 26 M-24 29 Q-50 30 -63 45 Q-50 28 -24 29")

    fun paint(canvas: Frame, span: Float, phase: Float, variant: Int) = with(canvas) {
        val pose = CatMotion(phase)
        if (span < 258f) {
            // In Shorts Masyusya peeks over Moisey's shoulder. Keep both faces
            // inside the portrait crop, even while the next clip is sliding in.
            val zoom = min(span / 152f, 1.14f)
            cat(pose, false, span * .377f, 136f, .632f * zoom, true)
            cat(pose, true, span * .578f, 229f, .635f * zoom, true)
        } else {
            val zoom = min(1f, span / 416f)
            val center = span * .44f
            cat(pose, false, center - 68f * zoom, 214f, .92f * zoom, false)
            cat(pose, true, center + 68f * zoom, 222f, zoom, false)
            if (pose.heart > 0f) layer {
                translate(center - 11f, 31f - 17f * pose.heartRise)
                rotate(-8f + pose.heartRise * 15f)
                scale(zoom * pose.heart, zoom * pose.heart)
                drawPath(love, ink(if (variant == 1) 0xffff9fb8.toInt() else 0xffe43e65.toInt()))
                drawOval(-7f, -6.5f, -3f, -3.8f, ink(snow))
            }
        }
    }

    private fun Frame.cat(pose: CatMotion, boy: Boolean, x: Float, floor: Float, zoom: Float,
                          portrait: Boolean) = layer {
        translate(x, floor)
        scale(zoom, zoom)
        val t = pose.angle
        val outside = if (boy) 1f else -1f
        val width = if (boy) 1.39f else .97f
        val scarfColor = if (boy) blueScarf else roseScarf
        val breath = sin(t * 3f + outside) * 1.6f
        val reach = if (boy) 0f else pose.reach
        val nap = if (boy) pose.doze else 0f
        val lean = if (portrait) .2f else pose.snuggle
        if (!portrait || boy)
            drawOval(-51f * width, -10f, 52f * width, 5f, ink(0x73160c26))
        layer {
            scale(outside, 1f)
            translate(if (boy) 17f else -6f, -4f)
            rotate(6f * sin(t * 2f + outside) - 5f * reach, 24f, -19f)
            drawPath(tail, shade(plume))
            drawPath(rings, ink(if (boy) cocoa else 0xff322e2f.toInt()))
            drawPath(tailEnd, ink(if (boy) 0xff362f2d.toInt() else 0xff29282c.toInt()))
        }
        if (boy) {
            drawPath(belly, shade(chest))
            drawPath(patch, shade(plume))
            drawPath(sideSpot, shade(plume))
            layer {
                translate(0f, breath)
                drawPath(mane, shade(bib))
                drawPath(bibShade, ink(0x20a29bb6))
            }
        } else layer {
            scale(1.09f, 1f)
            drawPath(body, shade(plume))
            drawOval(-35f, -57f, 30f, -2f, shade(chest))
            translate(0f, breath * .5f)
            drawPath(ruff, shade(bib))
            drawPath(sleeve, shade(plume))
        }
        layer {
            scale(width * outside, 1f)
            translate(0f, breath * .5f)
            rotate(6f * sin(4f * t + outside), 27f, -53f)
            drawPath(ribbon, shade(scarfColor))
        }
        // The feet stay planted as the chest breathes.
        paw(if (boy) 24f else 14f, boy)
        if (reach < .01f) paw(if (boy) -24f else -14f, boy, tabby = !boy)
        layer {
            translate(0f, breath + nap * 1.9f)
            scale(if (boy) 1.37f else .99f, 1f)
            drawPath(scarf, shade(scarfColor))
            drawPath(scarfLight, ink(0x70ffffff))
        }
        layer {
            val sway = sin(t * 2 + outside)
            val inward = if (boy) 6f else 5f
            translate(-outside * lean * inward - reach * 5f, breath + nap * 5f + if (boy) -115f else -108f)
            rotate(if (boy) 2.5f * sway - lean * 8f - nap * 2f
                   else 2f * sway + lean * 8f - reach * 8f)
            scale(if (boy) 1.15f else .98f, if (boy) 1.085f else 1f)
            face(pose, boy)
        }
        if (!boy) {
            if (reach >= .01f) reachingPaw(pose, portrait)
            firefly(pose, portrait)
        }
    }

    private fun Frame.paw(at: Float, boy: Boolean, tabby: Boolean = false) = layer {
        translate(at, 0f)
        if (boy) scale(1.05f, 1.07f)
        drawPath(foreleg, if (tabby) shade(plume) else ink(0xffeeeef1.toInt()))
        drawPath(toes, ink(snow))
        drawPath(toeLines, ink(0xffcac7cb.toInt()))
    }

    private fun Frame.reachingPaw(pose: CatMotion, portrait: Boolean) = layer {
        val amount = pose.reach
        // Bend the foreleg at the shoulder, then turn the pads towards the viewer.
        val x = -14f - (if (portrait) 34f else 53f) * amount - 6f * pose.tap
        val y = -8f - 58f * amount - 10f * pose.tap
        layer {
            translate(-27f, -28f)
            val dx = x + 27f
            val dy = y + 28f
            rotate(Math.toDegrees(kotlin.math.atan2(dx, -dy).toDouble()).toFloat())
            scale(1f, kotlin.math.sqrt(dx * dx + dy * dy) / 49f)
            drawPath(arm, shade(plume))
        }
        translate(x, y)
        rotate(-22f * amount - 11f * pose.tap)
        drawPath(toes, ink(snow))
        drawOval(-14f, -11f, 14f, 4f + 10f * amount, ink(snow))
        if (amount > .48f) layer {
            val turn = (amount - .48f) / .52f
            scale(turn, turn)
            drawPath(pawPads, ink(pink))
            for (i in -1..1) drawCircle(i * 7f, if (i == 0) -10f else -7f, 2.6f, ink(pink))
        }
    }

    private fun Frame.firefly(pose: CatMotion, portrait: Boolean) = layer {
        val t = pose.angle
        translate(if (portrait) -72f + pose.flight * 9f else pose.flyX, pose.flyY)
        val light = 1f + .12f * sin(8 * t) + .25f * pose.tap
        scale(light, light)
        drawCircle(0f, 0f, 18f, shade(glow))
        for (i in -1..1 step 2) layer {
            scale(i.toFloat(), 1f)
            rotate(24f * sin(30 * t), 0f, -1f)
            drawOval(0f, -5f, 8f, -1f, ink(0xccfffde7.toInt()))
        }
        drawCircle(0f, 0f, 4.7f, ink(gold))
        drawCircle(0f, 0f, 3.2f, ink(white))
        if (pose.tap > .01f) layer {
            translate(-10f, -10f)
            scale(pose.tap, pose.tap)
            drawPath(spark, ink(white))
        }
    }

    private fun Frame.face(pose: CatMotion, boy: Boolean) {
        val t = pose.angle
        val open = if (boy) pose.sleepyEyes else pose.brightEyes
        val twitch = 13f * maxOf(0f, cos(t * 9f)) * maxOf(0f, sin(t * 2f + if (boy) 2f else 0f))
        for (i in -1..1 step 2) layer {
            scale(i.toFloat(), 1f)
            val outer = (i == 1) != boy
            val flick = if (outer) twitch else 0f
            rotate(-flick - (if (boy) 8f + pose.doze * 6f else 0f), -37f, -28f)
            drawPath(ear, shade(earFur))
            drawPath(innerEar, shade(velvet))
            drawPath(tuft, ink(shadeWhite))
        }
        drawPath(head, shade(fur))
        if (boy) {
            drawPath(tabbyCap, shade(moisey))
            drawPath(blaze, ink(0x80e7ded2.toInt()))
            drawPath(stripes, ink(cocoa))
            drawPath(bridge, shade(nosePatch))
        } else {
            drawPath(darkCap, shade(masyusya))
            drawPath(fringe, ink(cocoa))
        }
        drawPath(tear, ink(0xff3f332d.toInt()))
        if (boy) layer {
            scale(-1f, 1f)
            drawPath(tear, ink(0xff403430.toInt()))
        }
        drawPath(muzzle, ink(white))
        for (i in -1..1 step 2) layer {
            scale(i.toFloat(), 1f)
            drawPath(temple, ink(0xd52b2424.toInt()))
            if ((i == 1) != boy) drawPath(whiskers, ink(0xffcdc6c1.toInt()))
            else layer {
                scale(.73f - .34f * pose.snuggle, 1f, -28f, 26f)
                drawPath(whiskers, ink(0x909a908a.toInt()))
            }
            drawCircle(-19f, 19f, .9f, ink(0xffc7bcb7.toInt()))
            drawCircle(-23f, 21.5f, .85f, ink(0xffc7bcb7.toInt()))
        }
        if (!boy) {
            drawPath(spot, ink(0xffd5ac71.toInt()))
            drawCircle(14.5f, 18f, 1.35f, ink(0xff775d43.toInt()))
            drawCircle(13f, 23f, .9f, ink(0xff9f783f.toInt()))
        }
        val look = if (boy) -1f + .5f * sin(t * 2f) else .6f - 3.2f * pose.flight + pose.snuggle
        for (i in -1..1 step 2) layer {
            translate(i * 24f, if (boy) 1f else 0f)
            if (open < .42f) {
                drawPath(if (boy) blink else happy, ink(dark))
            } else {
                scale(if (boy) 1.08f else 1f, open * .81f + .19f)
                drawOval(-12.2f, -13.1f, 12.2f, 13.1f, ink(dark))
                drawOval(-10.8f, -11.5f, 10.8f, 11.5f, shade(if (boy) sage else olive))
                translate(look, -1f + if (boy) 1f else pose.flight * 2f)
                drawOval(-7.65f, -9.1f, 7.65f, 9.1f, ink(pupil))
                drawCircle(3f, -5f, 3f, ink(white))
                drawCircle(-3f, 4.4f, 1.4f, ink(snow))
            }
        }
        if (boy || pose.snuggle > .55f) drawPath(pout, ink(dark))
        else {
            drawPath(smile, ink(dark))
            drawPath(tongue, ink(pink))
        }
        drawPath(nose, ink(dark))
        layer {
            scale(.83f, .76f, 0f, 14f)
            drawPath(nose, ink(if (boy) 0xffb16c51.toInt() else pink))
        }
        drawOval(-3f, 12.6f, 1.2f, 14.3f, ink(0x98fff3cb.toInt()))
    }
}
