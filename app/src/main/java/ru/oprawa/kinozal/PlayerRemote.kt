package ru.oprawa.kinozal

import android.view.KeyEvent

internal enum class PlayerButton(val direction: Int, val chapter: Boolean = false) {
    LEFT(-1), RIGHT(1), REWIND(-1), FORWARD(1), PREVIOUS(-1,true), NEXT(1,true)
}

internal fun playerButton(code: Int): PlayerButton? = when (code) {
    KeyEvent.KEYCODE_DPAD_LEFT -> PlayerButton.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> PlayerButton.RIGHT
    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> PlayerButton.REWIND
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> PlayerButton.FORWARD
    KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> PlayerButton.PREVIOUS
    KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> PlayerButton.NEXT
    else -> null
}

internal enum class PlayerGesture { PASS, SCRUB, CHAPTER_SEEK, CHAPTER_FOCUS, CHAPTER_PREVIEW }

internal fun playerGesture(
    button: PlayerButton, panel: NativePanel, short: Boolean, live: Boolean, heldMs: Long
): PlayerGesture {
    if (short || live) return PlayerGesture.PASS
    if (heldMs > 0 && (panel != NativePanel.SEEK || button.chapter)) return PlayerGesture.PASS
    if (button.chapter) return when (panel) {
        NativePanel.HIDDEN, NativePanel.BAR -> PlayerGesture.CHAPTER_SEEK
        NativePanel.SEEK -> PlayerGesture.CHAPTER_PREVIEW
        NativePanel.CHAPTERS -> PlayerGesture.CHAPTER_FOCUS
        else -> PlayerGesture.PASS
    }
    return when (panel) {
        NativePanel.HIDDEN, NativePanel.SEEK -> PlayerGesture.SCRUB
        NativePanel.BAR -> if (button == PlayerButton.REWIND || button == PlayerButton.FORWARD)
            PlayerGesture.SCRUB else PlayerGesture.PASS
        else -> PlayerGesture.PASS
    }
}

internal fun seekCursor(from: Long, length: Long, direction: Int, heldMs: Long): Long {
    val step = when {
        heldMs >= 4000 -> 60000L
        heldMs >= 2400 -> 30000L
        heldMs >= 1300 -> 20000L
        else -> 10000L
    }
    val end = length.coerceAtLeast(0)
    val base = from.coerceIn(0,end)
    return if (direction < 0) (base - step).coerceAtLeast(0) else base + minOf(step,end - base)
}

internal fun chapterTarget(chapters: List<NativeChapter>, from: Long, length: Long, direction: Int): Long? {
    if (chapters.isEmpty() || length <= 0) return null
    val starts = chapters.map { it.start }.filter { it in 0L until length }.distinct().sorted()
    if (starts.isEmpty()) return null
    val current = starts.indexOfLast { it <= from }
    if (direction > 0) return starts.getOrNull(current + 1)
    return starts.getOrNull(current - 1) ?: 0L.takeIf { from > 0 }
}

internal fun interface PlayerInput {
    fun press(button: PlayerButton, heldMs: Long): Boolean
}

/** Only undo a pause we initiated. User transport commands and leaving the app take priority. */
internal class ReadingPause {
    private var resume = false

    fun enter(enabled: Boolean, playing: Boolean, live: Boolean): Boolean {
        resume = enabled && playing && !live
        return resume
    }

    fun cancel() { resume = false }

    fun leave(ended: Boolean): Boolean {
        val shouldPlay = resume && !ended
        cancel()
        return shouldPlay
    }
}

// Physical key repeats differ across TV remotes. One timer belongs to the original
// player only, and key-up stops it without ever committing the selection.
internal class PlayerHold {
    private var target: PlayerInput? = null
    private var key = -1
    private var started = 0L
    val repeating get() = target != null

    fun start(code: Int, owner: PlayerInput?, now: Long): Boolean {
        cancel()
        val button = playerButton(code) ?: return false
        if (owner == null || !owner.press(button,0)) return false
        // Consume matching key-up even for a chapter key or after a boundary.
        key = code
        if (!button.chapter) {
            started = now
            target = owner
        }
        return true
    }

    fun owns(code: Int) = key >= 0 && key == code

    fun repeat(owner: PlayerInput?, now: Long): Boolean {
        if (!repeating) return false
        val button = playerButton(key)
        if (owner == null || owner !== target || button == null) {
            cancel()
            return false
        }
        val elapsed = now - started
        if (elapsed < DELAY) return true
        if (owner.press(button, elapsed)) return true
        target = null
        return false
    }

    fun cancel() {
        target = null
        key = -1
    }

    companion object {
        const val DELAY = 420L
        const val INTERVAL = 175L
    }
}
