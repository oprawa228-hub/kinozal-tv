package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.URI
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit

private val tubeSlots = Semaphore(2)

// Share the IO budget between channel tabs and the guest catalogue. Don't expose request URLs.
private suspend fun <T> fromTube(load: () -> T): T = tubeSlots.withPermit {
    currentCoroutineContext().ensureActive()
    try {
        runInterruptible(Dispatchers.IO) {
            ensureTube()
            load()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: UpcomingLive) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        throw IOException("Не удалось загрузить данные YouTube")
    }
}

private fun String?.ownerId(): String {
    val value = orEmpty()
    val path = value.removePrefix("/").removePrefix("channel/").substringBefore('/')
    if (Resource(Kind.CHANNEL,path).valid) return path
    return resource(value)?.takeIf { it.kind == Kind.CHANNEL }?.id.orEmpty()
}
internal fun List<Image>?.imageUrl() = orEmpty().asSequence().filter { image ->
    val url = image.url
    if(url.length !in 1..8192) return@filter false
    val uri = runCatching { URI(url) }.getOrNull() ?: return@filter false
    val host = uri.host?.lowercase() ?: return@filter false
    uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1,443) &&
        listOf("ytimg.com","ggpht.com","googleusercontent.com").any { host == it || host.endsWith(".$it") }
}.maxByOrNull { it.width }?.url.orEmpty()

private fun StreamType?.isLive() = this == StreamType.LIVE_STREAM || this == StreamType.AUDIO_LIVE_STREAM

private fun milliseconds(duration: Long, live: Boolean) =
    if (live || duration <= 0) 0L else TimeUnit.SECONDS.toMillis(duration)

internal fun StreamInfoItem.catalogVideo(owner: Film? = null): Film? {
    val ref = resource(url.orEmpty())?.takeIf { it.kind == Kind.VIDEO } ?: return null
    if (name.isNullOrBlank() || contentAvailability == ContentAvailability.MEMBERSHIP ||
        contentAvailability == ContentAvailability.PAID) return null
    // NewPipe uses an exact DateWrapper from upcomingEventData.startTime for premieres.
    // A regular upload date or a relative publication label alone cannot prove a schedule.
    val upcoming = contentAvailability == ContentAvailability.UPCOMING
    val scheduledAt = if (upcoming) {
        if (streamType != StreamType.VIDEO_STREAM || uploadDate?.isApproximation != false) return null
        scheduledMillis(uploadDate?.instant?.epochSecond).takeIf { it > 0L } ?: return null
    } else 0L
    val channel = owner?.takeIf { it.kind == Kind.CHANNEL }
    val uploaderId = uploaderUrl.ownerId()
    if (channel != null && uploaderId.isNotBlank() && channel.id != uploaderId) return null
    val live = streamType.isLive()
    return Film(ref.id, name, uploaderName.orEmpty().ifBlank { channel?.title.orEmpty() },
        live = live, length = milliseconds(duration, live || upcoming),
        thumb = thumbnails.imageUrl().ifEmpty { "https://i.ytimg.com/vi/${ref.id}/hqdefault.jpg" },
        channelId = uploaderId.ifBlank { channel?.id.orEmpty() },
        info = shortDescription.orEmpty().take(5000), published = if (upcoming) 0L else uploadDate?.instant?.toEpochMilli() ?: 0L,
        short = !upcoming && !live && !streamType.isReplay() && (isShortFormContent || "/shorts/" in url),
        scheduledAt = scheduledAt, replay = streamType.isReplay(),
        publishedText = if (upcoming) "" else textualUploadDate.orEmpty().take(100),
        authorThumb = uploaderAvatars.imageUrl().ifBlank { channel?.thumb.orEmpty() })
}

private fun ChannelInfo.asChannel(): Film {
    require(Resource(Kind.CHANNEL, id).valid && name.isNotBlank())
    return Film(id, name, name, kind = Kind.CHANNEL, channelId = id,
        thumb = avatars.imageUrl(), info = description.orEmpty().take(5000))
}

internal enum class ChannelSection(val label: String) {
    VIDEOS("Видео"), LIVE("Эфиры"), SHORTS("Shorts"), PLAYLISTS("Плейлисты")
}

private val ChannelSection.filterName: String get() = when(this) {
    ChannelSection.VIDEOS -> ChannelTabs.VIDEOS
    ChannelSection.LIVE -> ChannelTabs.LIVESTREAMS
    ChannelSection.SHORTS -> ChannelTabs.SHORTS
    ChannelSection.PLAYLISTS -> ChannelTabs.PLAYLISTS
}

internal class ChannelBatch(val items: List<Film>, val next: Page?)

/** A tab handler can include the first page. Keep the actual handler returned by NewPipe. */
internal class ChannelCatalog(
    val owner: Film,
    val banner: String,
    private val serviceId: Int,
    private val tabs: Map<ChannelSection,ListLinkHandler>,
    val subscribers: Long
) {
    val sections = tabs.keys.toList()

    // Let callers retry a failed page. A different channel or section must never consume its cursor.
    private val cursors = WeakHashMap<Page,ChannelSection>()

    @Synchronized internal fun handler(section: ChannelSection, next: Page?): ListLinkHandler {
        if(next != null && cursors[next] != section) throw IOException("Страница из другого раздела")
        return tabs[section] ?: throw IOException("Этот раздел недоступен")
    }

    internal fun batch(section: ChannelSection, entries: List<InfoItem>, next: Page?,
                       errors: List<Throwable>, previous: Page? = null): ChannelBatch {
        checkCancellation(errors)
        val rows = entries.asSequence().filter { it.serviceId == serviceId }.mapNotNull { item ->
            when(section) {
                ChannelSection.PLAYLISTS -> (item as? PlaylistInfoItem)?.channelPlaylist(owner)
                else -> (item as? StreamInfoItem)?.catalogVideo(owner)?.let { video ->
                    when(section) {
                        ChannelSection.SHORTS -> if(video.live || video.replay || video.scheduledAt > 0) null else video.copy(short = true)
                        // Completed broadcasts can arrive as ordinary VIDEO_STREAMs on the Live tab.
                        ChannelSection.LIVE -> video.takeUnless { it.short }?.asBroadcast()
                        else -> video.takeUnless { it.short || it.live }
                    }
                }
            }
        }.distinctBy { it.key }.toList()
        val more = next?.takeIf { Page.isValid(it) && !it.repeats(previous) }
        if(rows.isEmpty() && more == null && errors.isNotEmpty()) throw IOException("Не удалось открыть раздел")
        if(more != null) synchronized(this) { cursors[more] = section }
        return ChannelBatch(rows,more)
    }
}

private fun checkCancellation(errors: List<Throwable>) {
    for (error in errors) if (error is CancellationException) throw error
}

private fun Page.repeats(previous: Page?): Boolean = previous != null &&
    (this === previous || url == previous.url && id == previous.id && ids == previous.ids &&
        body.contentEquals(previous.body))

private fun PlaylistInfoItem.channelPlaylist(owner: Film): Film? {
    val ref = resource(url.orEmpty())?.takeIf { it.kind == Kind.PLAYLIST } ?: return null
    if(name.isNullOrBlank() || playlistType?.let { it != PlaylistInfo.PlaylistType.NORMAL } == true) return null
    val author = uploaderUrl.ownerId()
    if(author.isNotEmpty() && author != owner.id) return null
    return Film(ref.id,name,uploaderName.orEmpty().ifBlank { owner.title },kind=Kind.PLAYLIST,
        channelId=owner.id,thumb=thumbnails.imageUrl(),authorThumb=owner.thumb)
}

internal fun ChannelInfo.channelCatalog(requested: Film): ChannelCatalog {
    checkCancellation(errors.orEmpty())
    if(!requested.youtube || requested.kind != Kind.CHANNEL || id != requested.id ||
        !Resource(Kind.CHANNEL,id).valid || name.isNullOrBlank()) throw IOException("Канал недоступен")
    val owner = asChannel().let { profile ->
        profile.copy(thumb=profile.thumb.ifBlank { posterRequest(requested)?.primary.orEmpty() },
            info=profile.info.ifBlank { requested.info })
    }
    val handles = linkedMapOf<ChannelSection,ListLinkHandler>()
    for(section in ChannelSection.entries) {
        val handle = tabs.orEmpty().firstOrNull { tab ->
            section.filterName in tab.contentFilters.orEmpty() &&
                listOf(tab.id,tab.url).none { it.ownerId().let { target -> target.isNotEmpty() && target != id } }
        }
        if(handle != null) handles[section] = handle
    }
    if(handles.isEmpty()) throw IOException("Разделы канала недоступны")
    return ChannelCatalog(owner,banners.imageUrl(),serviceId,handles,subscriberCount)
}

internal suspend fun channelDirectory(owner: Film): ChannelCatalog = fromTube {
    require(owner.youtube && owner.kind == Kind.CHANNEL && Resource(Kind.CHANNEL,owner.id).valid)
    ChannelInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/channel/${owner.id}").channelCatalog(owner)
}

internal suspend fun ChannelCatalog.load(section: ChannelSection, next: Page? = null): ChannelBatch {
    suspend fun read(page: Page?): ChannelBatch {
        val handle = handler(section,page)
        return fromTube {
            if(page == null) {
                val first = ChannelTabInfo.getInfo(ServiceList.YouTube,handle)
                batch(section,first.relatedItems.orEmpty(),first.nextPage,first.errors.orEmpty())
            } else {
                val more = ChannelTabInfo.getMoreItems(ServiceList.YouTube,handle,page)
                batch(section,more.items.orEmpty(),more.nextPage,more.errors.orEmpty(),page)
            }
        }
    }
    // An entire page may contain only restricted entries. Keep a strict request cap.
    var result = read(next)
    repeat(2) {
        val cursor = result.next ?: return result
        if(result.items.isNotEmpty()) return result
        result = read(cursor)
    }
    return result
}

internal suspend fun tubeChannel(handle: String): Film = fromTube {
    require(channelHandle(handle) == handle)
    val address = URI("https", "www.youtube.com", "/$handle", null).toASCIIString()
    ChannelInfo.getInfo(ServiceList.YouTube, address).asChannel()
}

internal suspend fun tubeFeed(ref: Resource): Feed = fromTube {
    require(ref.valid && ref.kind != Kind.VIDEO)
    val service = ServiceList.YouTube
    if (ref.kind == Kind.CHANNEL) {
        val info = ChannelInfo.getInfo(service, "https://www.youtube.com/channel/${ref.id}")
        val owner = info.asChannel()
        require(owner.id == ref.id)
        // The channel's default uploads tab is already in the first response. For channels
        // without ordinary videos, use the streams or Shorts tab, never unrelated suggestions.
        val tab = listOf(ChannelTabs.VIDEOS, ChannelTabs.LIVESTREAMS, ChannelTabs.SHORTS)
            .firstNotNullOfOrNull { type -> info.tabs.firstOrNull { type in it.contentFilters } }
        val posts = if (tab == null) emptyList() else {
            val page = ChannelTabInfo.getInfo(service, tab)
            if (page.relatedItems.isEmpty() && page.errors.isNotEmpty()) throw IOException()
            val streams = ChannelTabs.LIVESTREAMS in tab.contentFilters
            page.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { it.catalogVideo(owner) }
                .map { if (streams) it.asBroadcast() else it }
                .distinctBy { it.id }.sortedByDescending { it.published }
        }
        Feed(owner, posts)
    } else {
        val info = PlaylistInfo.getInfo(service, "https://www.youtube.com/playlist?list=${ref.id}")
        require(info.id == ref.id && info.name.isNotBlank())
        if (info.relatedItems.isEmpty() && info.errors.isNotEmpty()) throw IOException()
        val rows = info.relatedItems.mapNotNull { it.catalogVideo() }.distinctBy { it.id }
        val owner = Film(ref.id, info.name, info.uploaderName.orEmpty(), kind = Kind.PLAYLIST,
            thumb = info.thumbnails.imageUrl().ifEmpty { rows.firstOrNull()?.thumb.orEmpty() },
            channelId = info.uploaderUrl.ownerId())
        Feed(owner, rows)
    }
}

private inline fun <T> optionalField(read: () -> T): T? = try {
    read()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal suspend fun tubeVideo(id: String): Film = fromTube {
    require(Resource(Kind.VIDEO, id).valid)
    val video = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=$id")
    val broadcast = try { fetchBroadcast(id) { video.fetchPage() } }
    catch (e: UpcomingLive) {
        val card = e.card ?: throw e
        return@fromTube if (card.title.isBlank()) card.copy(title = "YouTube · $id") else card
    }
    require(video.id == id && video.name.isNotBlank())
    val live = video.streamType.isLive()
    val replay = !live && (broadcast.replay || video.streamType.isReplay())
    Film(id, video.name, optionalField { video.uploaderName }.orEmpty(), live = live,
        length = milliseconds(optionalField { video.length } ?: 0L, live),
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        channelId = optionalField { video.uploaderUrl }.ownerId(),
        published = optionalField { video.uploadDate?.instant?.toEpochMilli() } ?: 0L,
        replay = replay, short = !live && !replay && optionalField { video.isShortFormContent } == true)
}

private fun Film.asBroadcast() = if (live || scheduledAt > 0 || short || replay) this else copy(replay = true)

internal suspend fun tubePlaylists(query: String): List<Film> = fromTube {
    val search = ServiceList.YouTube.getSearchExtractor(query, listOf(YoutubeSearchQueryHandlerFactory.PLAYLISTS), "")
    search.fetchPage()
    SearchInfo.getInfo(search).relatedItems.filterIsInstance<PlaylistInfoItem>().mapNotNull { item ->
        val ref = resource(item.url.orEmpty())?.takeIf { it.kind == Kind.PLAYLIST } ?: return@mapNotNull null
        if (item.name.isNullOrBlank()) return@mapNotNull null
        Film(ref.id, item.name, item.uploaderName.orEmpty(), kind = Kind.PLAYLIST,
            channelId = item.uploaderUrl.ownerId(), thumb = item.thumbnails.imageUrl())
    }.distinctBy { it.id }
}
