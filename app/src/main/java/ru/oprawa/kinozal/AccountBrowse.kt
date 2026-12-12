package ru.oprawa.kinozal

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

internal enum class AccountFeed {
    HOME, SUBSCRIPTIONS, CHANNELS, HISTORY, LATER, LIKED, PLAYLISTS, SHORTS
}

internal data class AccountPage(val items: List<Film>, val next: String? = null) {
    override fun toString() = "AccountPage(count=${items.size}, hasNext=${next != null})"
}

internal class AccountSignInRequired : IOException("Нужно войти в YouTube")
internal class AccountFeedNudge : IOException("YouTube показал приглашение вместо списка")

/** Already fetched channel/playlist page, including a browse continuation. No account data is retained. */
internal fun parseAccountCollection(response: JSONObject): AccountPage =
    AccountReader(null, EmptyCoroutineContext).read(response, null)

private val AccountFeed.destination: String get() = when (this) {
    AccountFeed.HOME -> "FEwhat_to_watch"
    AccountFeed.SUBSCRIPTIONS -> "FEsubscriptions"
    AccountFeed.CHANNELS -> "FEchannels"
    AccountFeed.HISTORY -> "FEhistory"
    AccountFeed.LATER -> "VLWL"
    AccountFeed.LIKED -> "VLLL"
    AccountFeed.PLAYLISTS -> "FEplaylist_aggregation"
    AccountFeed.SHORTS -> "FEshorts"
}

private fun String.validPageKey() = length in 1..65536 && none { it.isWhitespace() || it.isISOControl() }

/** The caller owns identity, client context and transport. One read per page, no state across users. */
internal suspend fun accountBrowse(
    feed: AccountFeed, next: String? = null, request: suspend (JSONObject) -> JSONObject
): AccountPage {
    val context = currentCoroutineContext()
    context.ensureActive()
    val body = JSONObject()
    if (next == null) body.put("browseId", feed.destination) else {
        require(next.validPageKey()) { "Некорректная страница" }
        body.put("continuation", next)
    }
    val response = request(body)
    context.ensureActive()
    return AccountReader(feed, context).read(response, next)
}

private fun JSONObject?.part(vararg path: String): JSONObject? {
    var node = this
    for (name in path) node = node?.optJSONObject(name) ?: return null
    return node
}

private fun JSONObject?.children(key: String): Sequence<JSONObject> {
    val array = this?.optJSONArray(key) ?: return emptySequence()
    return (0 until minOf(array.length(), 8192)).asSequence().mapNotNull { array.optJSONObject(it) }
}

private fun JSONObject?.string(key: String) = (this?.opt(key) as? String).orEmpty().trim()

private fun JSONObject?.label(): String = string("simpleText").ifEmpty { string("content") }.ifEmpty {
    children("runs").take(64).joinToString("") { (it.opt("text") as? String).orEmpty() }.trim()
}

private fun JSONObject?.label(field: String) = string(field).ifEmpty { part(field).label() }

private fun JSONObject?.command(): JSONObject? =
    part("onSelectCommand") ?: part("navigationEndpoint") ?: part("onTap","innertubeCommand") ?:
    part("rendererContext","commandContext","onTap","innertubeCommand")

private fun JSONObject?.browseId() = part("browseEndpoint").string("browseId")
private fun String.valid(kind: Kind) = Resource(kind, this).valid

private fun JSONObject?.art(): String {
    val image = children("thumbnails") + children("sources")
    return image.take(20).mapNotNull { candidate ->
        val raw = candidate.string("url").let { if (it.startsWith("//")) "https:$it" else it }
        if (raw.length !in 1..8192) return@mapNotNull null
        val link = runCatching { URI(raw) }.getOrNull() ?: return@mapNotNull null
        val host = link.host ?: return@mapNotNull null
        if (link.scheme != "https" || link.userInfo != null || link.port !in setOf(-1,443) ||
            !listOf("ytimg.com","ggpht.com","googleusercontent.com").any { host == it || host.endsWith(".$it") })
            return@mapNotNull null
        candidate.optInt("width") to raw
    }.maxByOrNull { it.first }?.second.orEmpty()
}

private fun JSONObject.cover(): String {
    val sources = sequenceOf(
        part("thumbnail"), part("header","tileHeaderRenderer","thumbnail"),
        part("contentImage","thumbnailViewModel"),
        part("contentImage","collectionThumbnailViewModel","primaryThumbnail","thumbnailViewModel"),
        part("contentImage","avatarViewModel","image"),
        part("contentImage","decoratedAvatarViewModel","avatar","avatarViewModel","image"),
        part("thumbnailRenderer","playlistVideoThumbnailRenderer","thumbnail"),
        children("thumbnails").firstOrNull()
    )
    return sources.map { it.art() }.firstOrNull { it.isNotEmpty() }.orEmpty()
}

private fun JSONObject.metadata() = part("metadata","tileMetadataRenderer")
    ?: part("metadata","lockupMetadataViewModel")

private fun JSONObject.title(): String = label("title").ifEmpty { label("headline") }
    .ifEmpty { metadata().label("title") }.ifEmpty { part("overlayMetadata").label("primaryText") }.take(500)

private fun JSONObject.author(): Pair<String, String> {
    val metadata = metadata()
    val bylines = sequenceOf("ownerText","longBylineText","shortBylineText","byline","channelName")
        .mapNotNull { part(it) }.toList()
    val web = metadata.part("metadata","contentMetadataViewModel").children("metadataRows")
        .take(6).flatMap { it.children("metadataParts").take(8) }.mapNotNull { it.part("text") }
    val tv = metadata.children("lines").take(6).flatMap { it.part("lineRenderer").children("items").take(8) }
        .mapNotNull { it.part("lineItemRenderer","text") }
    for (field in bylines.asSequence() + web + tv) {
        val runs = field.children("runs") + field.children("commandRuns") + sequenceOf(field)
        val id = runs.take(32).map { it.command().browseId() }.firstOrNull { it.valid(Kind.CHANNEL) }
        if (id != null) return field.label().take(200) to id
    }
    // On a TV playlist the uploader is the first line item, before the views/date separators.
    val playlistName = if (string("style") == "TILE_STYLE_YTLR_VERTICAL_LIST")
        metadata.children("lines").firstOrNull().part("lineRenderer").children("items").firstOrNull()
            .part("lineItemRenderer","text").label() else ""
    val name = bylines.map { it.label() }.firstOrNull { it.isNotBlank() } ?: playlistName
    val id = string("channelId").takeIf { it.valid(Kind.CHANNEL) }.orEmpty()
    return name.take(200) to id
}

private fun JSONObject.video(renderer: String, shortsShelf: Boolean): Film? {
    if (!optBoolean("isPlayable", true) || has("unplayableText") || has("upcomingEventData")) return null
    val command = command()
    val reel = command.part("reelWatchEndpoint")
    val id = string("videoId").ifEmpty { string("contentId") }
        .ifEmpty { command.part("watchEndpoint").string("videoId") }.ifEmpty { reel.string("videoId") }
    if (!id.valid(Kind.VIDEO)) return null
    val title = title()
    if (title.isBlank()) return null
    val contentType = string("contentType")
    if (contentType.isNotEmpty() && listOf("VIDEO","SHORT","REEL","LIVE").none { it in contentType }) return null
    val header = part("header","tileHeaderRenderer")
    val overlays = (children("thumbnailOverlays") + header.children("thumbnailOverlays"))
        .take(20).mapNotNull { it.part("thumbnailOverlayTimeStatusRenderer") }.toList()
    val badges = (children("badges") + metadata().children("badges"))
        .take(15).mapNotNull { it.part("metadataBadgeRenderer") }.toList()
    val flags = part("contentImage","thumbnailViewModel").children("overlays").take(12)
        .flatMap { it.part("thumbnailOverlayBadgeViewModel").children("thumbnailBadges").take(8) }
        .mapNotNull { it.part("thumbnailBadgeViewModel") }.toList()
    val live = overlays.any { it.string("style") == "LIVE" } ||
        badges.any { it.string("style") == "BADGE_STYLE_TYPE_LIVE_NOW" } ||
        flags.any { it.string("badgeStyle") == "THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE" || it.part("icon").string("iconType") == "LIVE" } ||
        contentType == "TILE_CONTENT_TYPE_LIVE"
    val short = !live && (shortsShelf || reel != null || renderer == "reelItemRenderer" ||
        renderer == "shortsLockupViewModel" || "SHORT" in contentType || "REEL" in contentType ||
        overlays.any { it.string("style") == "SHORTS" } ||
        command.part("commandMetadata","webCommandMetadata").string("url").startsWith("/shorts/"))
    val seconds = optLong("lengthSeconds", 0).takeIf { it in 1..36000000L }
    val length = if (live) 0L else seconds?.times(1000L) ?: (
        sequenceOf(label("lengthText"), metadata().label("lengthText")) +
            overlays.asSequence().map { it.label("text") } + flags.asSequence().map { it.label("text") }
        ).map(::publicDuration).firstOrNull { it > 0 } ?: 0L
    val (name, authorId) = author()
    return Film(id, title, name, live = live, length = length, channelId = authorId, short = short,
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg", info = label("descriptionSnippet").take(1500))
}

private fun JSONObject.playlist(): Film? {
    val id = string("playlistId").ifEmpty { string("contentId") }.ifEmpty { command().browseId() }.removePrefix("VL")
    if (!id.valid(Kind.PLAYLIST)) return null
    val name = title().takeIf { it.isNotEmpty() } ?: return null
    val (creator, owner) = author()
    return Film(id, name, creator, kind = Kind.PLAYLIST, channelId = owner, thumb = cover())
}

private fun JSONObject.subscription(proven: Boolean): Film? {
    val id = string("channelId").ifEmpty { string("contentId") }.ifEmpty { command().browseId() }
    if (!id.valid(Kind.CHANNEL)) return null
    val target = command().browseId()
    if (target.isNotEmpty() && id != target) return null
    val name = title().takeIf { it.isNotBlank() } ?: return null
    val states = listOf(this, part("subscribeButton","subscribeButtonRenderer"),
        part("subscriptionButton","subscribeButtonRenderer"), part("subscribeButtonRenderer"))
        .mapNotNull { it?.opt("subscribed") as? Boolean ?: it?.opt("isSubscribed") as? Boolean }
    if (false in states || !proven && true !in states) return null
    return Film(id, name, name, kind = Kind.CHANNEL, channelId = id, thumb = cover())
}

private val videoCards = setOf("videoRenderer","gridVideoRenderer","compactVideoRenderer",
    "playlistVideoRenderer","videoWithContextRenderer","reelItemRenderer","shortsLockupViewModel")
private val channelCards = setOf("channelRenderer","gridChannelRenderer","compactChannelRenderer")
private val playlistCards = setOf("playlistRenderer","gridPlaylistRenderer","compactPlaylistRenderer")
private val mixedCards = setOf("tileRenderer","lockupViewModel")
private val containers = setOf(
    "sectionListRenderer","itemSectionRenderer","gridRenderer","richGridRenderer","playlistVideoListRenderer",
    "horizontalListRenderer","verticalListRenderer","expandedShelfContentsRenderer","richShelfRenderer",
    "reelShelfRenderer","gridShelfViewModel","horizontalCardListRenderer","tvSurfaceContentRenderer",
    "tvBrowseRenderer","tvSecondaryNavRenderer","richItemRenderer","richSectionRenderer","shelfRenderer",
    "sectionListContinuation","itemSectionContinuation","gridContinuation","richGridContinuation",
    "playlistVideoListContinuation","horizontalListContinuation","verticalListContinuation",
    "appendContinuationItemsAction","reloadContinuationItemsCommand"
)

// Inspect only explicit prompt actions. Buttons on unrelated cards are never treated as a login gate.
private fun JSONObject.requiresSignIn(depth: Int = 0): Boolean {
    if (depth >= 6) return false
    if (has("signInEndpoint") || has("signInCommand") || has("signInDialogRenderer") ||
        has("signInPromptRenderer") || has("signInPromoRenderer")) return true
    return listOf("button","buttonRenderer","actionButton","primaryButton","command","navigationEndpoint",
        "onTap","innertubeCommand","serviceEndpoint").any { part(it)?.requiresSignIn(depth + 1) == true }
}

private class AccountReader(private val feed: AccountFeed?, private val context: CoroutineContext) {
    private val found = linkedMapOf<String,Film>()
    private var known = false
    private var nudge = false
    private var queueOnly = false
    private val singleRow = feed == null || feed == AccountFeed.HISTORY || feed == AccountFeed.SUBSCRIPTIONS ||
        feed == AccountFeed.LATER || feed == AccountFeed.LIKED || feed == AccountFeed.PLAYLISTS
    private var channelContinuation = false
    private var carouselCount = 0
    private var carouselNext: String? = null
    private var remaining = 24000
    private var cursor: String? = null
    private var cursorDepth = Int.MAX_VALUE

    fun read(root: JSONObject, previous: String?): AccountPage {
        val error = root.part("error")
        if (root.part("responseContext","mainAppWebResponseContext")?.optBoolean("loggedOut") == true ||
            error?.optInt("code") == 401 || error.string("status") == "UNAUTHENTICATED")
            throw AccountSignInRequired()
        if (root.has("error") || root.children("alerts").any { it.part("alertRenderer").string("type") == "ERROR" })
            throw IOException("YouTube не открыл этот раздел")
        channelContinuation = previous != null && feed == AccountFeed.CHANNELS
        root.part("contents")?.let { scan(it) }
        root.part("continuationContents")?.let { scan(it) }
        if (!queueOnly) for (field in listOf("onResponseReceivedActions","onResponseReceivedEndpoints","onResponseReceivedCommands")) {
            root.children(field).take(32).forEach { if (!queueOnly) scan(it) }
        }
        context.ensureActive()
        // A single standalone TV row has its own cursor. Multiple shelves have unrelated cursors.
        if (singleRow && !queueOnly && cursor == null && carouselCount == 1) cursor = carouselNext
        if (found.isEmpty() && nudge && cursor == null) throw AccountFeedNudge()
        if (!known && cursor == null) throw IOException("Не удалось распознать раздел YouTube")
        return AccountPage(found.values.toList(), cursor?.takeUnless { it == previous })
    }

    private fun continuation(value: String, depth: Int) {
        if (depth < cursorDepth && value.validPageKey()) {
            cursor = value
            cursorDepth = depth
        }
    }

    // Only descend into known content containers. Do not follow menus, promo cards, ad payloads,
    // unrelated tabs, tracking data, channel links on video cards or subscription mutation commands.
    private fun scan(wrapper: JSONObject, depth: Int = 0, shorts: Boolean = false, channelList: Boolean = true) {
        if (depth > 24 || --remaining < 0) throw IOException("Слишком большой раздел YouTube")
        if (remaining % 128 == 0) context.ensureActive()
        val keys = wrapper.keys()
        val insideQueue = queueOnly
        while (keys.hasNext()) {
            if (queueOnly && !insideQueue) return
            val key = keys.next()
            val node = wrapper.optJSONObject(key) ?: continue
            when (key) {
                "signInEndpoint", "signInCommand", "signInDialogRenderer", "signInPromoRenderer",
                "signInPromptRenderer" -> throw AccountSignInRequired()
                "messageRenderer", "backgroundPromoRenderer", "tvMessageRenderer", "feedNudgeRenderer" -> {
                    if (node.requiresSignIn()) throw AccountSignInRequired()
                    if (key == "feedNudgeRenderer") nudge = true else known = true
                }
                "twoColumnRenderer" -> {
                    // TV playlists put the decorative summary on the left and the actual queue on the right.
                    node.part("rightColumn")?.let { scan(it, depth + 1, shorts, channelList) }
                }
                "twoColumnBrowseResultsRenderer", "singleColumnBrowseResultsRenderer" -> {
                    val tabs = node.children("tabs").take(40).mapNotNull { it.part("tabRenderer") }.toList()
                    val chosen = tabs.firstOrNull { it.optBoolean("selected") }
                        ?: tabs.singleOrNull { it.has("content") && !it.has("selected") }
                    val destination = chosen.part("endpoint").browseId()
                    if (feed == AccountFeed.CHANNELS && destination.isNotEmpty() && destination != feed.destination) continue
                    chosen.part("content")?.let { scan(it, depth + 1, shorts, channelList) }
                }
                "continuationItemRenderer" -> {
                    val endpoint = node.part("continuationEndpoint") ?: node.part("button","buttonRenderer","command")
                    if (feed != AccountFeed.CHANNELS || channelList)
                        continuation(endpoint.part("continuationCommand").string("token"), depth)
                }
                in videoCards, in channelCards, in playlistCards, in mixedCards -> {
                    if (feed != AccountFeed.CHANNELS) known = true
                    val film = when (feed) {
                        AccountFeed.CHANNELS -> if (key in channelCards || key in mixedCards)
                            node.subscription(channelList) else null
                        AccountFeed.PLAYLISTS -> if (key in playlistCards || key in mixedCards) node.playlist() else null
                        else -> if (key in videoCards || key in mixedCards)
                            node.video(key, shorts)?.takeIf { feed != AccountFeed.SHORTS || it.short } else null
                    }
                    if (film != null) {
                        known = true
                        found.putIfAbsent(film.key, film)
                    }
                }
                in containers -> {
                    if ((feed == null || feed == AccountFeed.LATER || feed == AccountFeed.LIKED) &&
                        (key == "playlistVideoListRenderer" || key == "playlistVideoListContinuation")) {
                        // A WEB playlist can have unrelated recommendations alongside the actual queue.
                        if (queueOnly) continue
                        queueOnly = true
                        found.clear()
                        cursor = null
                        cursorDepth = Int.MAX_VALUE
                    }
                    val shelf = key == "shelfRenderer" || key == "richShelfRenderer"
                    val horizontal = key == "horizontalListRenderer" || key == "horizontalListContinuation"
                    var trusted = channelList
                    val shelfHeader = node.part("headerRenderer","shelfHeaderRenderer")
                    if (feed == AccountFeed.CHANNELS) {
                        if (key == "richSectionRenderer" || key == "reelShelfRenderer") continue
                        if (shelf) {
                            val target = node.part("endpoint").browseId()
                            val title = node.label("title").ifEmpty { shelfHeader.label("title") }.lowercase()
                            if (target.isNotEmpty() && target != feed.destination ||
                                "recommend" in title || "suggest" in title || "рекоменд" in title || "похож" in title) continue
                            val carousel = node.part("content","horizontalListRenderer") != null
                            trusted = trusted && (title.isEmpty() && !carousel || target == feed.destination ||
                                title in setOf("subscriptions","all subscriptions","your subscriptions",
                                    "подписки","все подписки","ваши подписки"))
                        }
                        if (key == "horizontalListContinuation") trusted = channelContinuation
                    }
                    val short = shorts || key == "reelShelfRenderer" ||
                        key == "richShelfRenderer" && node.string("iconType") == "SHORTS"
                    // A shelf can have its own carousel continuation. Prefer the outer page cursor.
                    if (horizontal && singleRow) {
                        carouselCount++
                        carouselNext = node.children("continuations").take(8)
                            .map { it.part("nextContinuationData").string("continuation") }
                            .firstOrNull { it.validPageKey() }
                    } else if ((feed != AccountFeed.CHANNELS || trusted) && (!horizontal || feed == AccountFeed.CHANNELS)) {
                        node.children("continuations").take(8).forEach { token ->
                            continuation(token.part("nextContinuationData").string("continuation"), depth)
                        }
                    }
                    node.part("content")?.let { scan(it, depth + 1, short, trusted) }
                    for (field in listOf("contents","items","continuationItems")) {
                        val list = node.optJSONArray(field) ?: continue
                        if (list.length() > 8192) throw IOException("Слишком большой раздел YouTube")
                        if (list.length() == 0 && (feed != AccountFeed.CHANNELS || trusted)) known = true
                        val scanningQueue = queueOnly
                        for (i in 0 until list.length()) {
                            if (queueOnly && !scanningQueue) break
                            val item = list.optJSONObject(i) ?: continue
                            scan(item, depth + 1, short, trusted)
                        }
                    }
                }
            }
        }
    }
}
