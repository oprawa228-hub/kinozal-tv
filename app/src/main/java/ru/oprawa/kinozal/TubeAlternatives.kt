package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.net.URI
import java.net.URLDecoder

internal data class TubeAlternative(val url: String, val audioUrl: String? = null, val height: Int = 0) {
    // Signed playback addresses are short-lived and must not enter diagnostics.
    override fun toString() = "TubeAlternative(height=$height, separateAudio=${audioUrl != null})"
}

private inline fun <T> readTracks(read: () -> T): T? = try {
    read()
} catch (e: CancellationException) {
    throw e
} catch (e: InterruptedException) {
    throw e
} catch (_: Exception) {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
    null
}

private fun Stream.directFormat(): MediaFormat? {
    // NewPipe marks OTF as non-URL content, and live/post-live representations as DASH.
    if (!isUrl || deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP || !tubeAddress(content, media = true)) return null
    val uri = URI(content)
    if (uri.rawPath != "/videoplayback" || uri.rawFragment != null) return null
    var mime = ""
    // Inspect only the delivery hints. Keep the original URL byte-for-byte, including its signature.
    for (field in uri.rawQuery.orEmpty().split('&')) {
        val key = URLDecoder.decode(field.substringBefore('='), "UTF-8").lowercase()
        when (key) {
            "sq", "range", "otf", "sabr" -> return null
            "source", "type", "mime", "live" -> {
                val value = URLDecoder.decode(field.substringAfter('=', ""), "UTF-8").lowercase()
                if (key == "mime") mime = value.substringBefore(';')
                if (value in setOf("yt_otf", "format_stream_type_otf", "yt_live_broadcast", "yt_live") ||
                    key == "live" && value == "1") return null
            }
        }
    }
    val declared = format ?: itagItem?.mediaFormat
    val inferred = when (mime) {
        "" -> return declared
        "video/mp4" -> MediaFormat.MPEG_4
        "video/webm" -> MediaFormat.WEBM
        "audio/mp4" -> MediaFormat.M4A
        "audio/webm" -> MediaFormat.WEBMA
        else -> return null
    }
    if (declared == null || declared == inferred) return inferred
    if (inferred == MediaFormat.WEBMA && (declared == MediaFormat.WEBMA_OPUS || declared == MediaFormat.OPUS))
        return declared
    return null
}

private data class Picture(val stream: VideoStream, val height: Int, val webm: Boolean)

private fun VideoStream.picture(only: Boolean): Picture? {
    if (isVideoOnly() != only) return null
    val codecName = codec.orEmpty().trim().lowercase()
    val webm = when (directFormat()) {
        MediaFormat.MPEG_4 -> {
            if (codecName.isNotEmpty() && !codecName.startsWith("avc") && !codecName.startsWith("h264")) return null
            false
        }
        MediaFormat.WEBM -> {
            if (!only || codecName.isNotEmpty() && !codecName.startsWith("vp9") && !codecName.startsWith("vp09")) return null
            true
        }
        else -> return null
    }
    val pixels = height.takeIf { it > 0 } ?: getResolution().takeWhile(Char::isDigit).toIntOrNull() ?: 0
    return Picture(this, pixels, webm)
}

private val pictureOrder = compareBy<Picture> { it.height > 1080 }
    .thenBy { it.webm }
    .thenByDescending { it.height }
    .thenBy { it.stream.fps > 30 }

private data class Sound(val stream: AudioStream, val webm: Boolean) {
    val tag = trackLanguageTag(stream.audioLocale?.toLanguageTag())
        ?: trackLanguageTag(stream.audioTrackId)
        ?: languageFromLabel(stream.audioTrackName.orEmpty())

    fun preference(target: String) = when {
        stream.audioTrackType == AudioTrackType.DESCRIPTIVE ||
            stream.audioTrackType == AudioTrackType.SECONDARY -> 0
        tag == target -> 2
        tag?.substringBefore('-') == target.substringBefore('-') -> 1
        else -> 0
    }
}

private fun AudioStream.sound(): Sound? {
    val codecName = codec.orEmpty().trim().lowercase()
    return when (directFormat()) {
        MediaFormat.M4A -> if (codecName.isEmpty() || codecName.startsWith("mp4a") || codecName.startsWith("aac"))
            Sound(this, false) else null
        MediaFormat.WEBMA, MediaFormat.WEBMA_OPUS, MediaFormat.OPUS ->
            if (codecName.isEmpty() || codecName.startsWith("opus") || codecName.startsWith("vorbis"))
                Sound(this, true) else null
        else -> null
    }
}

private fun Sound.languageRank() = when (stream.audioTrackType) {
    AudioTrackType.ORIGINAL -> 0
    null -> 1
    AudioTrackType.DUBBED -> 2
    AudioTrackType.SECONDARY -> 3
    AudioTrackType.DESCRIPTIVE -> 4
}

/** Read the already fetched VOD page. A failed track family must not invalidate another. */
internal fun tubeAlternatives(extractor: StreamExtractor, preferredAudio: String = "ru"): List<TubeAlternative> {
    val type = readTracks { extractor.streamType }
    if (type != null && type != StreamType.VIDEO_STREAM) return emptyList()
    val complete = readTracks { extractor.videoStreams }.orEmpty()
        .mapNotNull { readTracks { it.picture(only = false) } }.sortedWith(pictureOrder)
        .map { TubeAlternative(it.stream.content, height = it.height) }.distinctBy { it.url }
    val pictures = readTracks { extractor.videoOnlyStreams }.orEmpty()
        .mapNotNull { readTracks { it.picture(only = true) } }.sortedWith(pictureOrder)
    if (pictures.isEmpty()) return complete
    val sounds = readTracks { extractor.audioStreams }.orEmpty()
        .mapNotNull { readTracks { it.sound() } }
    if (sounds.isEmpty()) return complete
    val target = trackLanguageTag(preferredAudio) ?: "ru"
    val preferred = mutableListOf<TubeAlternative>()
    val other = mutableListOf<TubeAlternative>()
    for (picture in pictures) {
        val sound = sounds.asSequence().filter { it.stream.content != picture.stream.content }
            .minWithOrNull(compareByDescending<Sound> { it.preference(target) }
                .thenBy { it.languageRank() }
                .thenBy { it.webm != picture.webm }
                .thenByDescending { it.stream.averageBitrate }
                .thenByDescending { it.stream.bitrate }) ?: continue
        // A muxed URL cannot promise a particular voice. Prefer a known match when available.
        val group = if (sound.preference(target) > 0) preferred else other
        group.add(TubeAlternative(picture.stream.content, sound.stream.content, picture.height))
    }
    return (preferred + complete + other).distinctBy { it.url }
}
