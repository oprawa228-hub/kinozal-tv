package ru.oprawa.kinozal

internal const val PLAY_TAB = "ru.oprawa.kinozal.PLAY_TAB"
internal const val PLAY_TAB_GUEST = "ru.oprawa.kinozal.PLAY_TAB_GUEST"
internal fun lessonAction(action: String?) = action == PLAY_TAB_GUEST || action == PLAY_TAB
private const val WATCH = "https://www.youtube.com/watch?v="

/** Tabs starts this activity for result so Android supplies the caller's package.
 * The player builds its own YouTube URL. Never follow a caller-provided address. */
internal fun tabLesson(caller: String?, url: String?, title: String?, author: String?): Film? {
    if (caller != "tv.oprawa.tabs" && caller != "tv.oprawa.tabs.dev") return null
    if (url == null || !url.startsWith(WATCH) || url.length != WATCH.length + 11) return null
    val id = url.substring(WATCH.length)
    if (!Resource(Kind.VIDEO, id).valid) return null
    fun label(value: String?) = value.orEmpty().take(180).replace(Regex("\\s+"), " ").trim()
    return Film(id, label(title).ifBlank { "YouTube · $id" }, label(author),
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
}
