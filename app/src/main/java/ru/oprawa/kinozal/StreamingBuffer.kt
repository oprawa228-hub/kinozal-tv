@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

internal data class StreamingBuffer(val window: Int, val start: Int, val restart: Int)

internal fun streamingBuffer(mode: Int): StreamingBuffer? = when(mode) {
    0 -> StreamingBuffer(20_000, 800, 1_500)
    2 -> StreamingBuffer(75_000, 2_500, 5_000)
    else -> null // Media3 defaults, including its memory cap.
}

internal fun configureVideoBuffer(builder: ExoPlayer.Builder, mode: Int) {
    streamingLoadControl(mode)?.let { builder.setLoadControl(it) }
}

internal fun streamingLoadControl(mode: Int): DefaultLoadControl? {
    val plan = streamingBuffer(mode) ?: return null
    return DefaultLoadControl.Builder()
        .setBufferDurationsMsForStreaming(plan.window,plan.window,plan.start,plan.restart)
        .build()
}
