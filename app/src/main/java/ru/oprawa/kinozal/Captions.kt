@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.text.Cue
import androidx.media3.ui.SubtitleView

internal fun captionFraction(size: Int) = when (size) {
    0 -> .040f
    2 -> .062f
    else -> .050f
}

// Scale to the unpadded video view, so moving a caption clear of the controls
// never changes its size. Keep cue position, colour and emphasis from the source.
internal fun SubtitleView.configureCaptions(size: Int) {
    setApplyEmbeddedFontSizes(false)
    setFractionalTextSize(captionFraction(size),true)
    setBottomPaddingFraction(.065f)
}

@Composable
internal fun CaptionExample(size: Int, line: String = "Сейчас начнётся самое интересное.") {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context -> SubtitleView(context) },
        update = {
            it.configureCaptions(size)
            if(it.tag != line) {
                it.setCues(listOf(Cue.Builder().setText(line).build()))
                it.tag = line
            }
        }
    )
}
