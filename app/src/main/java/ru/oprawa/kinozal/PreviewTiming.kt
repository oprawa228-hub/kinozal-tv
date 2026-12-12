package ru.oprawa.kinozal

internal data class PreviewTime(val time: Long, val showPanel: Boolean, val remaining: Int)

internal fun panelFrame(elapsed: Long, seconds: Int, motion: Boolean): PreviewTime {
    val timeout = seconds * 1000L
    val current = if(!motion) timeout else if(seconds==0) elapsed else elapsed % (timeout + 2100)
    return PreviewTime(current,seconds == 0 || current < timeout,((timeout-current+999)/1000).coerceAtLeast(0).toInt())
}

internal data class ShortsFrame(val current: Int, val next: Int, val progress: Float, val slide: Float)

internal fun shortsFrame(elapsed: Long, repeat: Boolean, motion: Boolean): ShortsFrame {
    if(!motion) return ShortsFrame(if(repeat) 0 else 1,if(repeat) 0 else 2,1f,0f)
    val tick = elapsed % 4000
    val index = if(repeat) 0 else (elapsed/4000 % 3).toInt()
    val move = if(repeat) 0f else ((tick-3540)/460f).coerceIn(0f,1f)
    return ShortsFrame(index,if(repeat) 0 else (index+1)%3,(tick/3500f).coerceAtMost(1f),move*move*(3-2*move))
}

internal data class IntegrationFrame(val position: Long, val notice: Boolean)

internal fun integrationFrame(elapsed: Long, mode: SkipMode, motion: Boolean): IntegrationFrame {
    val tick = if(!motion) 3000 else elapsed % (if(mode == SkipMode.AUTO) 7400 else 10500)
    val skip = mode == SkipMode.AUTO && tick >= 2300
    val notice = when(mode) {
        SkipMode.ASK -> tick in 2300 until 5400
        SkipMode.AUTO -> tick in 2300 until 5100
        SkipMode.OFF -> false
    }
    return IntegrationFrame(if(skip) tick+3100 else tick,notice)
}

internal fun previewPlayhead(ms: Long, speed: Float = 1f): Float =
    ((ms * speed) % 10000f) / 10000f
