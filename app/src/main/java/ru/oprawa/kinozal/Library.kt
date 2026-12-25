package ru.oprawa.kinozal

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class Kind { VIDEO, CHANNEL, PLAYLIST }

data class Film(
    val id: String, val title: String, val author: String, val live: Boolean = false,
    val youtube: Boolean = true, val length: Long = 0, val thumb: String = "",
    val channelId: String = "", val kind: Kind = Kind.VIDEO, val info: String = "",
    val published: Long = 0, val short: Boolean = false, val stream: String = "",
    val authorThumb: String = "", val publishedText: String = "",
    // Supplied by YouTube. Never serialized as guest progress.
    val remotePosition: Long = 0,
    val scheduledAt: Long = 0, val replay: Boolean = false
) {
    // Film is immutable. Reusing the key avoids building a string for every
    // skipped item when a D-pad selection is restored in a long shelf.
    val key = (if (youtube) "yt" else "media") + "/" + kind + "/" + id
    fun channel(): Film? = when {
        kind == Kind.CHANNEL -> this
        channelId.isBlank() -> null
        else -> Film(channelId, author, author, kind = Kind.CHANNEL, thumb = authorThumb, channelId = channelId)
    }
}

val beast = Film("0e3GPea1Tyg","$456,000 Squid Game In Real Life!","MrBeast", length = 1541241,
    channelId = "UCX6OQ3DkcsbYNE6H8uQQuVA")
val lofi = Film("4t4AQ15yj1M","christmas lofi radio 🎄 cozy ambience to relax to","Lofi Girl",true,
    channelId = "UCSJ4gkVC6NrvII8umztf0Ow")
val nasa = Film("zY-ep8L9KGQ","Live Video from the International Space Station (Official NASA Stream)","NASA",true,
    channelId = "UCLA_DiR1FfKNvjuUpBHmylQ")
val games = Film("lnbauMvIlVE","Когда выйдут Twin Mirror, Amnesia: Rebirth и Ghostrunner, 2-й сезон Fallout 76, анонс EA Desktop…","StopGame",channelId="UCq7JZ8ATgQWeu6sDM1czjhg")
val google = Film("M7lc1UVf-VE","YouTube Developers Live: Embedded Web Player Customization","Google for Developers",channelId="UC_x5XG1OV2P6uZZ5FSM9Ttw")
// A live URL in a bundled list expires while its channel stays searchable.
// Only offer broadcasts from a current provider response.
val featured = listOf(beast, games, google)
// Keep the fixtures out of LibraryKt's static initializer so release shrinking can discard them.
private object DebugFilms {
    val iceland = Film("iceland","Исландия. Деттифосс","Jason Eppink", youtube = false, length = 29575,
        info = "Контрольное видео · H.264 / AAC · 720p")
    val controls = listOf(
        iceland,
        iceland.copy(id = "segment-test", title = "Пропуск и возврат", author = "Тестовые интервалы", info = "Искусственные метки · 0:05–0:12 и 0:20–0:24"),
        Film("mux", "Big Buck Bunny", "Mux · контрольный HLS", youtube = false, stream = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"),
        Film("live","Тестовый эфир HLS","Unified Streaming",true,false,stream = "https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8"),
        Film("fmDvykGJqhs", "KDE is firing on all cylinders", "The Linux Experiment · PeerTube", youtube = false,
            length = 1821233L, thumb = "https://tilvids.com/lazy-static/thumbnails/caf5360a-0295-4f0e-9797-0e8337625e36.jpg",
            info = "CC BY-SA · https://tilvids.com/videos/watch/4fba6221-c3e3-49c1-adf8-2202e47f9691",
            stream = "https://tilvids.com/static/streaming-playlists/hls/4fba6221-c3e3-49c1-adf8-2202e47f9691/3a50de5f-a558-44ee-9e14-92abe9633d03-master.m3u8"),
        Film("5npl2KCt2ok", "Mastodon, Peertube, Pixelfed", "The Linux Experiment · PeerTube", youtube = false,
            length = 941401L, thumb = "https://tilvids.com/lazy-static/thumbnails/d7c59681-86bd-4cc6-86de-8bbfb8de09fc.jpg",
            info = "Публикация автора · https://tilvids.com/w/gDWVaqerFypYu6y1XjdoM3",
            stream = "https://tilvids.com/static/streaming-playlists/hls/7ec57164-aef3-4861-a33b-61dd7629faac/0c15cb93-7487-4df0-b0af-847e8add8dbd-master.m3u8"),
        beast, nasa, google, games, lofi
    )
}
internal val iceland get() = DebugFilms.iceland
internal val controls get() = DebugFilms.controls
internal val playerChecks = if (BuildConfig.DEBUG && BuildConfig.LOCAL_SAMPLES) controls else emptyList()

internal fun encodeFilms(items: List<Film>): String = JSONArray().apply {
    items.forEach { f ->
        put(JSONObject().put("id",f.id).put("title",f.title).put("author",f.author).put("live",f.live)
            .put("yt",f.youtube).put("length",f.length).put("thumb",f.thumb).put("channel",f.channelId)
            .put("kind",f.kind.name).put("info",f.info.take(5000)).put("date",f.published).put("authorThumb",f.authorThumb).put("publishedText",f.publishedText).put("short",f.short)
            .apply {
                if (f.scheduledAt > 0) put("scheduledAt",f.scheduledAt)
                if (f.replay) put("replay",true)
            })
    }
}.toString()

internal fun decodeFilms(raw: String, allowedMedia: List<Film> = controls): List<Film> {
    val entries = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    return buildList {
        for(i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (!obj.optBoolean("yt",true)) {
                allowedMedia.find { !it.youtube && it.id == id }?.let { add(it) }
                continue
            }
            val kind = Kind.entries.find { it.name == obj.optString("kind") } ?: continue
            add(Film(id,obj.optString("title"),obj.optString("author"),obj.optBoolean("live"),
                true,obj.optLong("length"),obj.optString("thumb"),obj.optString("channel"),kind,
                obj.optString("info"),obj.optLong("date"),obj.optBoolean("short"),
                authorThumb = obj.optString("authorThumb"), publishedText = obj.optString("publishedText"),
                scheduledAt = obj.optLong("scheduledAt").coerceAtLeast(0L), replay = obj.optBoolean("replay")))
        }
    }.distinctBy { it.key }
}

fun resumePoint(pos: Long, length: Long, ended: Boolean): Long =
    if (ended || pos <= 0 || pos >= length - 1000) 0L else pos

internal enum class ChatDisplayMode(val label: String) {
    SIDE("Сбоку"), OVERLAY("Поверх"), HIDDEN("Скрыт");

    // The player toggles just visibility. Hiding must preserve the last placement.
    val changes get() = if (this == HIDDEN) mapOf("chatVisible" to false)
        else mapOf("chatVisible" to true, "chatOverlay" to (this == OVERLAY))
}

internal class ChatPreferences(private val flag: (String, Boolean) -> Boolean) {
    val visible get() = flag("chatVisible",true)
    val overlay get() = flag("chatOverlay",false)
    val mode get() = when {
        !visible -> ChatDisplayMode.HIDDEN
        overlay -> ChatDisplayMode.OVERLAY
        else -> ChatDisplayMode.SIDE
    }
}

class Library private constructor(val profile: Int, val signedIn: Boolean, val prefs: SharedPreferences,
                                  internal val hasLegacyProfiles: Boolean) {
    constructor(context: Context, profile: Int = 0, signedIn: Boolean = false) : this(
        profile, signedIn, context.getSharedPreferences("profile-$profile", Context.MODE_PRIVATE),
        !signedIn && (profile != 0 || context.getSharedPreferences("profile-1", Context.MODE_PRIVATE).all.isNotEmpty())
    )
    internal companion object {
        fun lesson() = Library(-1, false, LessonDefaults, false)
    }
    internal val isolatedLesson get() = prefs === LessonDefaults
    internal val searchSession = SearchSession()
    private val owner = SearchOwner(profile,signedIn,channelLifetime.current)
    private val homes = java.util.WeakHashMap<HomeState,Unit>()
    internal fun attach(home: HomeState) { homes[home] = Unit }
    internal fun canRestoreSearch(previous: Library): Boolean =
        owner == previous.owner && owner.channel == channelLifetime.current
    internal fun clearedSearch() {
        searchSession.clear()
        homes.keys.toList().forEach { it.fields.clear() }
    }
    internal val access get() = ProviderAccess(flag("wikimediaIndex",false))
    var revision by mutableIntStateOf(0)
        private set
    fun refreshSettings() { revision++ }
    fun flag(key: String, default: Boolean = true): Boolean {
        if (isolatedLesson && (key == "record" || key == "resume" || key == SAVE_KEY)) return false
        if (signedIn && (key == "record" || key == SAVE_KEY)) return false
        if ((key == "youtubeHistory" || key == "youtubeSearch") &&
            (!signedIn || owner.channel != channelLifetime.current)) return false
        revision
        return prefs.getBoolean(key, default)
    }
    fun set(key: String, value: Boolean) {
        fun write() { prefs.edit().putBoolean(key,value).apply(); revision++ }
        if(key == "youtubeHistory" || key == "youtubeSearch") {
            if(signedIn) channelLifetime.consent(owner.channel,::write)
        } else write()
    }
    fun set(key: String, value: Int) { prefs.edit().putInt(key,value).apply(); revision++ }
    val mode get() = SkipMode.entries.getOrNull(prefs.getInt("skip", SkipMode.OFF.ordinal)) ?: SkipMode.OFF
    val marks get() = flag("marks", false)
    val timeout get() = prefs.getInt("timeout",3)
    val captionSize get() = prefs.getInt("captionSize",1).coerceIn(0,2)
    val readingSize get() = prefs.getInt("readingSize",1).coerceIn(0,2)
    private val chat = ChatPreferences(::flag)
    val chatVisible get() = chat.visible
    val chatOverlay get() = chat.overlay
    internal val chatMode get() = chat.mode
    val chatSize get() = prefs.getInt("chatSize",1).coerceIn(0,2)
    val chatAvatars get() = flag("chatAvatars", true)
    val chatLeft get() = flag("chatLeft",false)
    val chatWidth get() = prefs.getInt("chatWidth",1).coerceIn(0,2)
    val shortHint get() = flag("shortHint",false)
    val shortAhead get() = flag("shortAhead")
    internal val shortPanel: ShortPanelMode get() {
        revision
        return ShortPanelMode.read(prefs.getInt("shortPanel",ShortPanelMode.ON_OK.ordinal))
    }
    internal val shortPreview: ShortPreviewMode get() {
        revision
        return ShortPreviewMode.read(prefs.getInt("shortPreview",ShortPreviewMode.MUTED.ordinal))
    }
    val shortBoost get() = boostOptions.getOrNull(prefs.getInt("shortBoost",2)) ?: 2f
    val defaultSpeed get() = speedOptions.getOrNull(prefs.getInt("defaultSpeed",2)) ?: 1f
    val prefetchRows get() = prefs.getInt("prefetchRows",2).coerceIn(0,2)
    val bufferMode get() = prefs.getInt("bufferMode",1).coerceIn(0,2)
    val qualityCap get() = prefs.getInt("qualityCap",0).takeIf { it in qualityHeights } ?: 0
    val resume get() = flag("resume")
    private val cache = mutableStateMapOf<String,List<Film>>()
    private var clearingViews = false
    // Apply the same media policy to every profile, without rewriting stored data on read.
    fun list(key: String): List<Film> = if (signedIn || isolatedLesson) emptyList() else cache[key] ?: decodeFilms(prefs.getString(key,"[]") ?: "[]", playerChecks)
        .also { cache[key] = it }
    fun replace(key: String, films: List<Film>) {
        if (signedIn || isolatedLesson || clearingViews && (key == "history" || key == "feed.v3")) return
        val unique = (if (BuildConfig.DEBUG) films else films.filter { it.youtube }).distinctBy { it.key }
        prefs.edit().putString(key,encodeFilms(unique)).apply()
        cache[key] = unique
        revision++
    }
    fun has(key: String, film: Film) = list(key).any { it.key == film.key }
    fun isPinned(id: String) = list("pins").any { it.id == id }
    fun toggle(key: String, film: Film) {
        val items = list(key)
        replace(key, if (has(key,film)) items.filterNot { it.key == film.key } else listOf(film) + items)
        if(key == "history") restart(film)
    }
    fun pin(film: Film) {
        if (film.kind == Kind.CHANNEL && !isPinned(film.id)) replace("pins",list("pins") + film)
    }
    fun watched(film: Film) {
        if (!clearingViews && flag("record") && film.kind == Kind.VIDEO) {
            val previous = list("history").filterNot { it.key == film.key }
            previous.drop(149).forEach { restart(it) }
            replace("history", listOf(film) + previous.take(149))
        }
    }
    internal suspend fun clearGuestHistory(): Boolean {
        if(signedIn || clearingViews) return false
        clearingViews = true
        // A feed response or player callback can arrive while commit runs on IO.
        // Complete the memory reset even if the settings panel was dismissed.
        return try {
            withContext(NonCancellable) {
                if (!savePreferences(prefs, guestHistoryChanges(prefs.all.keys))) return@withContext false
                cache.remove("history")
                cache.remove("feed.v3")
                homes.keys.toList().forEach { it.forgetGuestHistory() }
                revision++
                true
            }
        } finally { clearingViews = false }
    }
    internal suspend fun putPins(ordered: List<Film>): Boolean {
        if(signedIn) return false
        val pins = ordered.filter { it.youtube && it.kind == Kind.CHANNEL }.distinctBy { it.id }
        if(!persist(prefs,"pins",encodeFilms(pins))) return false
        cache["pins"] = pins
        revision++
        return true
    }
    fun restart(film: Film) {
        if(signedIn) return
        prefs.edit().remove("pos/" + film.key).remove("len/" + film.key).apply()
        revision++
    }
    fun start(film: Film): Long = when {
        film.live || !resume -> 0
        signedIn -> resumePoint(film.remotePosition,film.length,false)
        !flag("record") -> 0
        else -> prefs.getLong("pos/" + film.key,0)
    }
    fun duration(film: Film) = if(signedIn) film.length else prefs.getLong("len/" + film.key,film.length)
    fun save(film: Film, pos: Long, length: Long, ended: Boolean = false) {
        if (clearingViews || film.live || length <= 0 || pos < 0 || !resume || !flag("record")) return
        // A paused player behind Settings may still issue a final save on Back.
        // Do not recreate a removed position after the viewer cleared history.
        if (!has("history",film)) return
        prefs.edit().putLong("pos/" + film.key,resumePoint(pos,length,ended))
            .putLong("len/" + film.key,length).apply()
    }
    fun unfinished() = list("history").firstOrNull {
        it.youtube && !it.short && !it.live && start(it) > 0 && start(it) < duration(it)*.96
    }
}
