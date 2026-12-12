package ru.oprawa.kinozal

// Only count contiguous foreground buffering while the viewer expects playback.
// An alternate transport is terminal (ONLY_HLS or ONLY_DIRECT), so it cannot loop.
internal enum class VodAction { WAIT, SWITCH, PREPARE, STOP }

internal class VodWatchdog {
    private var since: Long? = null
    private var retried = false
    private var healthy: Long? = null

    fun sample(now: Long, expected: Boolean, buffering: Boolean, playing: Boolean, alternate: Boolean): VodAction {
        if(!expected || !buffering) {
            since = null
            if(expected && playing) {
                val start = healthy ?: now.also { healthy = it }
                if(now - start >= 30_000L) retried = false
            } else healthy = null
            return VodAction.WAIT
        }
        healthy = null
        val start = since ?: now.also { since = it }
        if(now - start < 20_000L) return VodAction.WAIT
        since = null
        if(retried) return VodAction.STOP
        retried = true
        return if(alternate) VodAction.SWITCH else VodAction.PREPARE
    }
}
