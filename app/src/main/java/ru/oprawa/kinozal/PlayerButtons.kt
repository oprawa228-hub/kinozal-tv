package ru.oprawa.kinozal

import ru.oprawa.kinozal.NativeAction.*

internal const val PLAYER_BUTTONS_KEY = "player.buttons.v1"

// Slots persist even when hidden or unavailable for a particular video. The
// order is always screen order, left to right, with a fixed centre on PLAY.
private val leftSlots = listOf(NIGHT, SAVE, CHANNEL, DETAILS, DIM, EDGE)
private val rightSlots = listOf(SPEED, CAPTIONS, AUDIO)
private val optional = leftSlots + rightSlots

@ConsistentCopyVisibility
internal data class PlayerButtons private constructor(
    val order: List<NativeAction>,
    val hidden: Set<NativeAction>
) {
    companion object {
        fun read(value: String? = null): PlayerButtons {
            val encoded = value.orEmpty().take(256).split(',')
            val requested = encoded.mapNotNull { name ->
                optional.firstOrNull { it.name == name.removePrefix("-") }
            }
            // Old layouts have no moon slot. Add it at the far left once,
            // without moving it again after the user edits or hides it.
            val all = ((if (NIGHT in requested) requested else listOf(NIGHT) + requested) + optional).distinct()
            val hidden = optional.filterTo(mutableSetOf()) { "-" + it.name in encoded }
            // v1 saved both visible and hidden slots. An explicit AUDIO is a
            // user layout, even if it matches the former default.
            if (AUDIO !in requested) hidden.add(AUDIO)
            return PlayerButtons(all.filter { it in leftSlots } + all.filter { it in rightSlots }, hidden)
        }
    }

    fun encode(): String = order.joinToString(",") { (if (it in hidden) "-" else "") + it.name }

    fun toggle(action: NativeAction): PlayerButtons {
        if (action !in order) return this
        return copy(hidden = if (action in hidden) hidden - action else hidden + action)
    }

    fun peers(action: NativeAction, available: List<NativeAction>): List<NativeAction> =
        order.filter { it in available && it !in hidden && (it in leftSlots) == (action in leftSlots) }

    fun move(action: NativeAction, delta: Int, available: List<NativeAction>): PlayerButtons {
        val side = peers(action, available)
        val index = side.indexOf(action)
        if (index < 0 || delta !in listOf(-1,1)) return this
        val other = side.getOrNull(index + delta) ?: return this
        // Swap only the visible pair. A hidden button will return to its own slot.
        return copy(order = order.map { when (it) {
            action -> other
            other -> action
            else -> it
        } })
    }

    fun layout(available: Collection<NativeAction>, widthDp: Int = 884): PlayerStrip {
        val enabled = order.filter { it in available && it !in hidden }
        val left = enabled.filter { it in leftSlots }.toMutableList()
        left.addAll(listOf(LIKE, COMMENTS, CHAT).filter { it in available })
        val right = enabled.filter { it in rightSlots }.toMutableList()
        if (QUALITY in available) right.add(0, QUALITY)
        // The middle button is 56 dp. Reserve at least 10 dp on both sides.
        val room = (widthDp - 76) / 2
        fun fits(group: List<NativeAction>, gap: Int) = playerGroupWidth(group, gap) <= room
        val gap = when {
            fits(left,5) && fits(right,5) -> 5
            // Even beside the widest chat on a compact TV, leave room for
            // quality and overflow on the right, the moon and chat on the left.
            QUALITY in right && !fits(listOf(QUALITY,MORE),3) -> 1
            else -> 3
        }
        val overflow = mutableSetOf<NativeAction>()
        if (!fits(left,gap) || !fits(right,gap)) {
            // Use one overflow entry even if both sides run out of space.
            val moreLeft = !fits(right + MORE,gap) &&
                (fits(left + MORE,gap) || QUALITY in right && !fits(listOf(QUALITY,MORE),gap))
            if (moreLeft) left.add(if (left.firstOrNull() == NIGHT) 1 else 0, MORE) else right.add(MORE)
            while (!fits(left,gap)) {
                val extra = left.firstOrNull { it in leftSlots && it != NIGHT }
                    ?: left.firstOrNull { it == NIGHT } ?: break
                left.remove(extra)
                overflow.add(extra)
            }
            while (!fits(right,gap)) {
                val extra = right.lastOrNull { it in rightSlots } ?: break
                right.remove(extra)
                overflow.add(extra)
            }
        }
        return PlayerStrip(left + PLAY + right, order.filter { it in overflow }, gap)
    }
}

internal fun Library.playerButtons(): PlayerButtons =
    PlayerButtons.read(runCatching { prefs.getString(PLAYER_BUTTONS_KEY,null) }.getOrNull())

internal data class PlayerStrip(
    val actions: List<NativeAction>,
    val overflow: List<NativeAction> = emptyList(),
    val gap: Int = 5
) {
    val left get() = actions.takeWhile { it != PLAY }
    val right get() = actions.drop(actions.indexOf(PLAY) + 1)

    fun anchor(action: NativeAction) = when (action) {
        in actions -> action
        in overflow -> MORE
        else -> PLAY
    }
}

internal fun playerButtonWidth(action: NativeAction): Int = when (action) {
    PLAY -> 56
    QUALITY -> 76
    EDGE -> 84
    else -> 44
}

internal fun playerGroupWidth(actions: List<NativeAction>, gap: Int): Int =
    if (actions.isEmpty()) 0 else actions.sumOf(::playerButtonWidth) + (actions.size + 1) * gap
