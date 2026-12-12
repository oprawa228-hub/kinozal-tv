package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.ContentAvailability
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

private val tubeSlots = Semaphore(2)

// Called only from Catalog's IO context. Never propagate response bodies or request URLs.
private suspend fun <T> fromTube(load: () -> T): T = tubeSlots.withPermit {
    currentCoroutineContext().ensureActive()
    try {
        runInterruptible(Dispatchers.IO) {
            ensureTube()
            load()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        throw IOException("Не удалось загрузить данные YouTube")
    }
}

private fun String?.ownerId() = resource(orEmpty())?.takeIf { it.kind == Kind.CHANNEL }?.id.orEmpty()
private fun List<Image>?.imageUrl() = orEmpty().filter {
    it.url.startsWith("https://")
}.maxByOrNull { it.width }?.url.orEmpty()

private fun StreamType?.isLive() = this == StreamType.LIVE_STREAM || this == StreamType.AUDIO_LIVE_STREAM

private fun milliseconds(duration: Long, live: Boolean) =
    if (live || duration <= 0) 0L else TimeUnit.SECONDS.toMillis(duration)

internal fun StreamInfoItem.catalogVideo(owner: Film? = null): Film? {
    val ref = resource(url.orEmpty())?.takeIf { it.kind == Kind.VIDEO } ?: return null
    if (name.isNullOrBlank() || contentAvailability == ContentAvailability.UPCOMING ||
        contentAvailability == ContentAvailability.MEMBERSHIP || contentAvailability == ContentAvailability.PAID) return null
    val channel = owner?.takeIf { it.kind == Kind.CHANNEL }
    val uploaderId = uploaderUrl.ownerId()
    if (channel != null && uploaderId.isNotBlank() && channel.id != uploaderId) return null
    val live = streamType.isLive()
    return Film(ref.id, name, uploaderName.orEmpty().ifBlank { channel?.title.orEmpty() },
        live = live, length = milliseconds(duration, live),
        thumb = "https://i.ytimg.com/vi/${ref.id}/hqdefault.jpg",
        channelId = uploaderId.ifBlank { channel?.id.orEmpty() },
        info = shortDescription.orEmpty().take(5000), published = uploadDate?.instant?.toEpochMilli() ?: 0L,
        short = isShortFormContent || "/shorts/" in url)
}

private fun ChannelInfo.asChannel(): Film {
    require(Resource(Kind.CHANNEL, id).valid && name.isNotBlank())
    return Film(id, name, name, kind = Kind.CHANNEL, channelId = id,
        thumb = avatars.imageUrl(), info = description.orEmpty().take(5000))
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
            page.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { it.catalogVideo(owner) }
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
    video.fetchPage()
    require(video.id == id && video.name.isNotBlank())
    val live = video.streamType.isLive()
    Film(id, video.name, optionalField { video.uploaderName }.orEmpty(), live = live,
        length = milliseconds(optionalField { video.length } ?: 0L, live),
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        channelId = optionalField { video.uploaderUrl }.ownerId(),
        published = optionalField { video.uploadDate?.instant?.toEpochMilli() } ?: 0L,
        short = optionalField { video.isShortFormContent } == true)
}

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
