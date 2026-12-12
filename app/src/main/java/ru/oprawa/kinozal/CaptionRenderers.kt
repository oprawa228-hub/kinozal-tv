@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import android.content.Context
import android.os.Looper
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput

// Restrict this to one presentation timestamp. Never compare unrelated lines from
// consecutive times, merge translations or touch bitmap captions.
internal class CaptionRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(
        context: Context, output: TextOutput, outputLooper: Looper,
        extensionRendererMode: Int, out: ArrayList<Renderer>
    ) {
        val distinct = TextOutput { group ->
            val cues = group.cues
            val clean = distinctCaptions(cues) { cue ->
                captionKey(cue.text, cue.lineType == Cue.LINE_TYPE_NUMBER, cue.line,
                    cue.position, cue.positionAnchor)
            }
            output.onCues(if (clean === cues) group else CueGroup(clean,group.presentationTimeUs))
        }
        super.buildTextRenderers(context,distinct,outputLooper,extensionRendererMode,out)
    }
}

internal data class CaptionKey(val text: String, val position: Float, val anchor: Int)

internal fun captionKey(
    text: CharSequence?, numbered: Boolean, line: Float, position: Float, anchor: Int
): CaptionKey? {
    // WebVTT packs overlapping auto-positioned cues into -1, -2, ... from the bottom.
    // Preserve absolute placements, including intentionally repeated signs and labels.
    if (!numbered || line >= 0f || text.isNullOrBlank()) return null
    return CaptionKey(text.toString().trim(),position,anchor)
}

internal inline fun <T> distinctCaptions(cues: List<T>, key: (T) -> CaptionKey?): List<T> {
    if (cues.size < 2) return cues
    val seen = HashSet<CaptionKey>()
    val unique = cues.filter { cue -> key(cue)?.let { seen.add(it) } ?: true }
    return if (unique.size == cues.size) cues else unique
}
