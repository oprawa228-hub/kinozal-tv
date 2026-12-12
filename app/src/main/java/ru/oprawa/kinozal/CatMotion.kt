package ru.oprawa.kinozal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// Re-use the preview's ten-second playhead, including speed, seeks and pauses.
// The first gesture fits in the first 3.5 seconds shown by the Shorts sample.
internal class CatMotion(phase: Float) {
    private val t = phase - kotlin.math.floor(phase)
    val angle = t * (2 * PI).toFloat()

    private fun ramp(a: Float, b: Float): Float {
        val x = ((t - a) / (b - a)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun action(a: Float, b: Float, c: Float, d: Float) = ramp(a, b) - ramp(c, d)

    val reach = action(.068f, .153f, .242f, .298f)
    val tap = action(.145f, .167f, .172f, .195f) + action(.204f, .224f, .23f, .252f)
    val snuggle = action(.455f, .59f, .747f, .877f)
    val doze = action(.301f, .385f, .753f, .864f)
    val brightEyes = 1f - action(.031f, .041f, .047f, .058f) -
        action(.544f, .583f, .726f, .773f) - action(.909f, .92f, .924f, .938f)
    val sleepyEyes = 1f - action(.097f, .113f, .122f, .139f) - doze
    val heartRise = ramp(.575f, .789f)
    val heart = action(.575f, .62f, .703f, .789f)

    // The light drifts within reach, then bounces away from the raised paw.
    val flight = action(.01f, .146f, .228f, .36f)
    val flyX = -97f + 19f * flight - 8f * tap + 5f * sin(3 * angle)
    val flyY = -136f + 47f * flight - 12f * tap - 7f * cos(4 * angle)
}
