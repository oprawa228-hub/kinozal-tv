@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.oprawa.kinozal

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import ru.oprawa.kinozal.NativeAction.AUDIO
import ru.oprawa.kinozal.NativeAction.CAPTIONS

internal const val AUDIO_TAG = "track.audio.language"
internal const val TEXT_TAG = "track.text.language"
internal const val TEXT_OFF = "-"

internal data class TrackDefaults(val audio: String?, val captions: String?, val captionsOff: Boolean) {
    // The automatic choice must never become an explicit choice on disk.
    val preferredAudio get() = audio ?: "ru"
}

/** Per-player state backed by the active profile. Store no stream URL, video ID, label or group. */
internal class TrackPreferences(
    private val read: (String) -> String?,
    private val write: (String,String?) -> Unit
) {
    constructor(prefs: SharedPreferences) : this(
        { key -> try { prefs.getString(key,null) } catch (_: ClassCastException) { null } },
        { key, value -> prefs.edit().putString(key,value).apply() }
    )

    private class Change(val key: String, val previous: String?, val current: String)
    private var pending: Change? = null

    internal fun defaults(): TrackDefaults {
        val text = read(TEXT_TAG)
        return TrackDefaults(trackLanguageTag(read(AUDIO_TAG)),trackLanguageTag(text),text == TEXT_OFF)
    }

    fun prepare(current: TrackSelectionParameters): TrackSelectionParameters {
        val preferred = defaults()
        val builder = current.buildUpon().setPreferredAudioLanguage(preferred.preferredAudio)
        when {
            preferred.captionsOff -> builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true)
            preferred.captions != null -> builder.preferCaptions(preferred.captions)
        }
        return builder.build()
    }

    private fun TrackSelectionParameters.Builder.preferCaptions(tag: String) {
        setTrackTypeDisabled(C.TRACK_TYPE_TEXT,false)
        setPreferredTextLanguage(tag)
        setSelectUndeterminedTextLanguage(false)
        // A provider's default or forced flag must not turn on an unrelated language.
        setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT or C.SELECTION_FLAG_FORCED)
    }

    /** Called only by OK in the picker. onTracksChanged must never persist an automatic fallback. */
    fun choose(action: NativeAction, option: NativeOption, builder: TrackSelectionParameters.Builder) {
        rememberChoice(action,option)
        when(action) {
            AUDIO -> option.languageTag?.let { builder.setPreferredAudioLanguage(it) }
            CAPTIONS -> if(option.off) builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true)
                else option.languageTag?.let { builder.preferCaptions(it) }
            else -> Unit
        }
    }

    internal fun rememberChoice(action: NativeAction, option: NativeOption) {
        // Media3 rolls back only its last change. A later quality change supersedes it too.
        pending = null
        val key = when(action) {
            AUDIO -> AUDIO_TAG
            CAPTIONS -> TEXT_TAG
            else -> return
        }
        val next = if(action == CAPTIONS && option.off) TEXT_OFF else trackLanguageTag(option.languageTag) ?: return
        val previous = read(key)
        if(next == previous) return
        pending = Change(key,previous,next)
        write(key,next)
    }

    fun rollback() {
        val change = pending ?: return
        pending = null
        if(read(change.key) == change.current) write(change.key,change.previous)
    }
}
