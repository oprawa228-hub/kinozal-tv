package ru.oprawa.kinozal

/** A 9:16 video is centred in the player. Keep the controls in its right margin. */
internal data class ShortControlLayout(val frame: Int, val gutter: Int, val card: Int) {
    val capacity = if (card >= 260) 5 else 3
    // Reserve room on each side for a continuation chevron. No change of focus,
    // track availability or label length may resize the buttons.
    val diameter = ((card - 36 - (capacity - 1) * 7) / capacity).coerceIn(1,44)
}

internal fun shortControlLayout(widthDp: Int, heightDp: Int): ShortControlLayout {
    val frame = minOf(widthDp, heightDp * 9 / 16)
    val gutter = (widthDp - frame) / 2
    val card = minOf(gutter, (gutter - 40).coerceIn(184,300))
    return ShortControlLayout(frame,gutter,card)
}
