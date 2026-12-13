@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.io.Closeable

// Do not compete for bandwidth when even the current clip is running out.
internal fun canBufferShort(bufferedMs: Long, remainingMs: Long): Boolean =
    bufferedMs >= 3000 || (remainingMs > 0 && bufferedMs >= remainingMs - 100 && bufferedMs > 0)

// Only the exact resolved descriptor can use its samples. Matching a video ID
// alone is unsafe after a retry with a different stream or a changed resume point.
internal class ShortBufferSlot<T : Closeable> {
    private var owner: TubePlayback? = null
    private var position = 0L
    private var resource: T? = null

    fun stage(source: TubePlayback, at: Long, load: () -> T) {
        clear()
        if (!source.film.short || source.film.live || source.transport.hls == null ||
            at < 0 || (source.film.length > 0 && at >= source.film.length)) return
        resource = load()
        owner = source
        position = at
    }

    fun claim(source: TubePlayback, at: Long): T? {
        val result = resource
        if (source !== owner || at != position) {
            clear()
            return null
        }
        owner = null
        resource = null
        return result
    }

    fun clear() {
        owner = null
        resource?.close()
        resource = null
    }
}

// One HLS source, no disk cache, hidden player, decoder or audio session.
// The player that actually displays it must share Media3's preload looper,
// renderer configuration and LoadControl until that player has been released.
internal class ShortBuffer(
    context: Context, playback: TubePlayback, at: Long, library: Library
) : PreloadManagerListener, Closeable {
    private val item = MediaItem.Builder().setMediaId(playback.film.id)
        .setUri(requireNotNull(playback.transport.hls)).setMimeType(MimeTypes.APPLICATION_M3U8).build()
    private val builder = DefaultPreloadManager.Builder(context) {
        DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(at, 1500L)
    }.apply {
        val cap = library.qualityCap
        val preferences = TrackPreferences(library.prefs)
        setTrackSelectorFactory { ctx ->
            DefaultTrackSelector(ctx).apply {
                val tracks = parameters.buildUpon()
                if (cap > 0) tracks.setMaxVideoSize(Int.MAX_VALUE, cap)
                setParameters(preferences.prepare(tracks.build()))
            }
        }
        setRenderersFactory(CaptionRenderers(context))
        streamingLoadControl(library.bufferMode)?.let { setLoadControl(it) }
    }
    private val manager = builder.build()
    private var closed = false
    var completed = false
        private set

    init {
        try {
            manager.addListener(this)
            manager.add(item, 0)
            manager.invalidate()
        } catch (e: RuntimeException) {
            close()
            throw e
        }
    }

    override fun onCompleted(mediaItem: MediaItem) { completed = true }
    override fun onError(exception: PreloadException) { close() }

    // Media3 may have consumed the builder before rejecting a preload. Let the
    // session retry the ordinary stream with an entirely fresh builder.
    fun attach(config: () -> ExoPlayer.Builder): Pair<ExoPlayer, MediaSource>? {
        if (closed) return null
        try {
            manager.removeListener(this)
            val source = manager.getMediaSource(item)
            if (source != null) return builder.buildExoPlayer(config()) to source
        } catch (_: RuntimeException) {
            // A failed speculative load must not prevent normal playback.
        }
        close()
        return null
    }

    override fun close() {
        if (closed) return
        closed = true
        manager.release()
    }
}
