package ru.oprawa.kinozal

import android.text.Html
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

private val serviceDomains = listOf("youtube.com","youtu.be","youtube-nocookie.com","googlevideo.com",
    "youtubei.googleapis.com","youtube.googleapis.com","ytimg.com","ggpht.com")
internal fun tubeAddress(raw: String, media: Boolean = false): Boolean {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1,443)) return false
    if (media) return host.endsWith(".googlevideo.com")
    return serviceDomains.any { host == it || host.endsWith(".$it") }
}

private class TubeHttp : Downloader() {
    override fun execute(request: Request): Response {
        val link = request.url()
        if (!tubeAddress(link) || request.httpMethod() !in setOf("GET","HEAD","POST")) throw IOException("Unsupported request")
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val c = URL(link).openConnection() as HttpURLConnection
        try {
            c.requestMethod = request.httpMethod()
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 5000
            c.readTimeout = 7500
            request.headers().forEach { (k, values) ->
                if (!k.equals("Accept-Encoding",true) && !k.equals("Authorization",true) && !k.equals("Cookie",true))
                    values.forEach { c.addRequestProperty(k,it) }
            }
            request.dataToSend()?.let { bytes ->
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use {
                val buf = CharArray(8192)
                val result = StringBuilder()
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val count = it.read(buf)
                    if (count < 0) break
                    if (result.length + count > 9000000) throw IOException("Response too large")
                    result.append(buf,0,count)
                }
                result.toString()
            }.orEmpty()
            return Response(status, c.responseMessage.orEmpty(), c.headerFields, body, link)
        } finally { c.disconnect() }
    }
}

private val tubeReady by lazy { NewPipe.init(TubeHttp()) }
internal fun ensureTube() { tubeReady }
private val resolutions = Semaphore(2)

// Keep expiring HLS links in the player only. Catalogue entries and history never contain them.
internal class TubePlayback(val film: Film, val manifest: String, val chapters: List<NativeChapter>, val chatToken: String?,
    val frames: List<org.schabi.newpipe.extractor.stream.Frameset>)

internal suspend fun resolveTube(item: Film): TubePlayback = resolutions.withPermit {
    require(item.youtube && item.kind == Kind.VIDEO && item.id.matches(Regex("[a-zA-Z0-9_-]{11}")))
    runInterruptible(Dispatchers.IO) {
        ensureTube()
        val extractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=" + item.id)
        extractor.fetchPage()
        if (extractor.id != item.id) throw IOException("Different video")
        val manifest = extractor.hlsUrl
        if (manifest.isNullOrBlank() || !tubeAddress(manifest,true)) throw IOException("No playable HLS")
        val live = extractor.streamType == StreamType.LIVE_STREAM
        val description = runCatching {
            val text = extractor.description.content().take(24000)
            Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString().trim()
        }.getOrDefault("").ifBlank { item.info }
        val channel = runCatching { extractor.uploaderUrl.substringAfterLast("/") }.getOrDefault("")
        val length = runCatching { extractor.length * 1000L }.getOrDefault(0L)
        val model = item.copy(
            title = runCatching { extractor.name }.getOrDefault("").ifBlank { item.title },
            author = runCatching { extractor.uploaderName }.getOrDefault("").ifBlank { item.author },
            channelId = channel.takeIf { it.matches(Regex("UC[\\w-]{22}")) } ?: item.channelId,
            length = if (live) 0L else length.takeIf { it > 0 } ?: item.length, info = description,
            live = live, short = !live && (item.short || runCatching { extractor.isShortFormContent }.getOrDefault(false))
        )
        val chapters = if (live || model.short) emptyList() else runCatching {
            extractor.streamSegments.map { NativeChapter(it.startTimeSeconds * 1000L,it.title) }
                .filter { it.start >= 0 && it.start < model.length && it.title.isNotBlank() }
                .distinctBy { it.start }.sortedBy { it.start }.take(200)
        }.getOrDefault(emptyList()).ifEmpty { parseChapters(description,model.length) }
        val chat = if (live) runCatching { extractor.liveChatContinuation }.getOrNull() else null
        val frames = if (live || model.short) emptyList() else runCatching { extractor.frames }.getOrNull().orEmpty()
        TubePlayback(model,manifest,chapters,chat,frames)
    }
}
