package ru.oprawa.kinozal

import android.text.Html
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.json.JSONObject

private val serviceDomains = listOf("youtube.com","youtu.be","youtube-nocookie.com","googlevideo.com",
    "youtubei.googleapis.com","youtube.googleapis.com","ytimg.com","ggpht.com")
internal fun tubeAddress(raw: String, media: Boolean = false): Boolean {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1,443)) return false
    if (media) return host.endsWith(".googlevideo.com")
    return serviceDomains.any { host == it || host.endsWith(".$it") }
}

// The extractor can fall back to its English parser locale even with a preferred
// localization. Request Russian metadata at the wire, leaving media URLs, tokens,
// binary bodies, scripts and every other endpoint unchanged.
internal fun localizeMetadata(link: String, data: ByteArray): ByteArray {
    val uri = URI(link)
    if(uri.scheme != "https" || uri.rawAuthority !in setOf("www.youtube.com","youtubei.googleapis.com","youtube.googleapis.com") ||
        uri.rawPath !in setOf("/youtubei/v1/browse","/youtubei/v1/search","/youtubei/v1/next","/youtubei/v1/player") ||
        data.size !in 2..524288 || data.first().toInt() != '{'.code) return data
    val body = try { JSONObject(data.toString(Charsets.UTF_8)) } catch(_: org.json.JSONException) { return data }
    val client = body.optJSONObject("context")?.optJSONObject("client") ?: return data
    client.put("hl","ru").put("gl","RU")
    return body.toString().toByteArray(Charsets.UTF_8)
}

// NewPipe's numeric parser reads "1,55 млн подписчиков" as one subscriber.
// Normalize only the numeric metadata part of a channel header, never video titles.
private val channelCount = Regex("""([0-9]{1,3}(?:[.,][0-9]{1,3})?)[\s\u00a0\u202f]*(тыс\.?|млн|млрд)[\s\u00a0\u202f]+подписчик(?:ов|а)?""")
private val pageHeader = Regex(""""pageHeaderRenderer"\s*:\s*\{""")
private val metadataText = Regex(""""content"\s*:\s*("(?:[^"\\]|\\.){1,144}")""")

internal fun normalizeChannelCount(raw: String): String {
    // responseContext also lists renderer names as strings, before the actual header.
    val header = pageHeader.find(raw)?.range?.first ?: return raw
    val fragment = raw.substring(header, minOf(raw.length,header+65536))
    val rows = fragment.indexOf("\"metadataRows\"")
    if(rows < 0) return raw
    for (field in metadataText.findAll(fragment.substring(rows,minOf(fragment.length,rows+8192))).take(4)) {
        val quoted = field.groups[1] ?: continue
        val label = try { org.json.JSONTokener(quoted.value).nextValue() as? String }
            catch (_: org.json.JSONException) { null } ?: continue
        val (amount,unit) = channelCount.matchEntire(label)?.destructured ?: continue
        val multiplier = when(unit) { "млрд" -> 9; "млн" -> 6; else -> 3 }
        val number = amount.replace(',','.').toBigDecimal().movePointRight(multiplier).longValueExact()
        return raw.replaceRange(header+rows+quoted.range.first,header+rows+quoted.range.last+1,
            "\"$number subscribers\"")
    }
    return raw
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
            if(c.url.host == "www.youtube.com") c.setRequestProperty("Accept-Language","ru-RU,ru;q=0.9")
            request.dataToSend()?.let { original ->
                val bytes = localizeMetadata(link,original)
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val status = c.responseCode
            if (status >= 400) throw TubeHttpError(status)
            val stream = c.inputStream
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
            if (c.url.path == "/youtubei/v1/player") observeTubePlayer(body, request.dataToSend())
            val result = if (c.url.path == "/youtubei/v1/browse") normalizeChannelCount(body) else body
            return Response(status, c.responseMessage.orEmpty(), c.headerFields, result, link)
        } finally { c.disconnect() }
    }
}

private val tubeReady by lazy { NewPipe.init(TubeHttp(), Localization("ru", "RU"), ContentCountry("RU")) }
internal fun ensureTube() { tubeReady }
private val resolutions = Semaphore(2)

// Some stream responses ignore hl. Keep the Russian title selected in the catalogue.
internal fun String.hasRussian() = any { it in 'А'..'я' || it == 'Ё' || it == 'ё' }
internal fun localizedVideoTitle(card: String, player: String?): String {
    val value = player?.trim().orEmpty()
    return if (value.isBlank() || card.hasRussian() && !value.hasRussian()) card else value
}

// Keep expiring playback links in the player only. Catalogue entries and history never contain them.
internal class TubePlayback(val film: Film, val transport: TubeTransport, val chapters: List<NativeChapter>, val chatToken: String?,
    val frames: List<org.schabi.newpipe.extractor.stream.Frameset>)

internal suspend fun resolveTube(item: Film, route: TubeRoute, cap: Int, preferredAudio: String): TubePlayback {
    try {
        return fetchTube(item,route,cap,preferredAudio)
    } catch (e: Exception) {
        if (e is CancellationException || !temporaryTubeFailure(e)) throw e
        currentCoroutineContext().ensureActive()
        report("Tube temporary failure, retry once")
        delay(400)
        return fetchTube(item,route,cap,preferredAudio)
    }
}

private suspend fun fetchTube(item: Film, route: TubeRoute, cap: Int, preferredAudio: String): TubePlayback = resolutions.withPermit {
    require(item.youtube && item.kind == Kind.VIDEO && item.id.matches(Regex("[a-zA-Z0-9_-]{11}")))
    runInterruptible(Dispatchers.IO) {
        ensureTube()
        val extractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=" + item.id)
        val broadcast = fetchBroadcast(item.id) { extractor.fetchPage() }
        if (extractor.id != item.id) throw IOException("Different video")
        val live = extractor.streamType == StreamType.LIVE_STREAM || extractor.streamType == StreamType.AUDIO_LIVE_STREAM
        val replay = broadcast.isRecording(item, extractor.streamType)
        val transport = try {
            selectTubeTransport(live, route, cap, { extractor.hlsUrl }, { tubeAlternatives(extractor,preferredAudio) })
        } catch (e: NoTubeStream) {
            if (broadcast.endedOffline) throw BroadcastEnded(item.id)
            throw e
        }
        val description = runCatching {
            val text = extractor.description.content().take(24000)
            Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString().trim()
        }.getOrDefault("").ifBlank { item.info }
        val channel = runCatching { extractor.uploaderUrl.substringAfterLast("/") }.getOrDefault("")
        val length = runCatching { extractor.length * 1000L }.getOrDefault(0L)
        val model = item.copy(
            title = localizedVideoTitle(item.title, runCatching { extractor.name }.getOrNull()),
            authorThumb = runCatching { extractor.uploaderAvatars.imageUrl() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: item.authorThumb.takeIf { channel.isBlank() || channel == item.channelId }.orEmpty(),
            author = runCatching { extractor.uploaderName }.getOrDefault("").ifBlank { item.author },
            channelId = channel.takeIf { it.matches(Regex("UC[\\w-]{22}")) } ?: item.channelId,
            length = if (live) 0L else length.takeIf { it > 0 } ?: item.length, info = description,
            live = live, scheduledAt = 0L, replay = replay,
            short = !live && !replay && (item.short || runCatching { extractor.isShortFormContent }.getOrDefault(false))
        )
        val chapters = if (live || model.short) emptyList() else runCatching {
            extractor.streamSegments.map { NativeChapter(it.startTimeSeconds * 1000L,it.title) }
                .filter { it.start >= 0 && it.start < model.length && it.title.isNotBlank() }
                .distinctBy { it.start }.sortedBy { it.start }.take(200)
        }.getOrDefault(emptyList()).ifEmpty { parseChapters(description,model.length) }
        val chat = if (live) runCatching { extractor.liveChatContinuation }.getOrNull() else null
        val frames = if (live || model.short) emptyList() else runCatching { extractor.frames }.getOrNull().orEmpty()
        TubePlayback(model,transport,chapters,chat,frames)
    }
}
