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
    part("rendererContext","commandContext","onTap","innertubeCommand") ?: part("endpoint") ?:
    part("onSelect") ?: part("command")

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

private val relativeDate = Regex("""(?:^|\s)(?:сегодня|вчера|только что|now|today|yesterday|just now|(?:\d+\s+)?(?:секунд\p{L}*|минут\p{L}*|час\p{L}*|день|дня|дней|недел\p{L}*|месяц\p{L}*|год\p{L}*|лет) назад|(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?) ago)$""", RegexOption.IGNORE_CASE)
private val statistics = Regex("""(?:^|\s)(?:просмотр\p{L}*|смотрят|зрител\p{L}*|подписчик\p{L}*|views?|watching|subscribers?|videos?)(?:$|\s)|^(?:[\d.,: ]+|в эфире|live|трансляция|shorts)$""", RegexOption.IGNORE_CASE)
private fun String.normalized() = replace('\u00a0',' ').replace('\u202f',' ').trim()

private data class Attribution(val name: String, val id: String, val avatar: String, val published: String)

private fun JSONObject.author(): Attribution {
    val metadata = metadata()
    val bylines = sequenceOf("ownerText","longBylineText","shortBylineText","byline","channelName","authorText")
        .mapNotNull { part(it) }.toList()
    val web = metadata.part("metadata","contentMetadataViewModel").children("metadataRows")
        .take(6).flatMap { it.children("metadataParts").take(8) }.mapNotNull { it.part("text") }.toList()
    val tv = metadata.children("lines").take(6).flatMap { it.part("lineRenderer").children("items").take(8) }
        .mapNotNull { it.part("lineItemRenderer","text") }.toList()
    val lines = (tv + web).flatMap { it.label().take(500).split('•','·') }
        .map { it.normalized() }.filter { it.isNotBlank() }
    val published = label("publishedTimeText").ifBlank { metadata.label("publishedTimeText") }
        .ifBlank { lines.firstOrNull { relativeDate.containsMatchIn(it) }.orEmpty() }.take(100)
    val channel = part("channelThumbnailSupportedRenderers","channelThumbnailWithLinkRenderer")
    val avatar = sequenceOf(part("channelThumbnail"), channel.part("thumbnail"), metadata.part("avatar"),
        metadata.part("avatar","avatarViewModel","image"), metadata.part("avatar","thumbnail"),
        metadata.part("image","decoratedAvatarViewModel","avatar","avatarViewModel","image"),
        metadata.part("image","avatarViewModel","image"), metadata.part("channelThumbnail"),
        part("header","tileHeaderRenderer","channelThumbnail"))
        .map { it.art() }.firstOrNull { it.isNotEmpty() }.orEmpty()
    for (field in bylines + web + tv) {
        val runs = field.children("runs") + field.children("commandRuns") + sequenceOf(field)
        val id = runs.take(32).map { it.command().browseId() }.firstOrNull { it.valid(Kind.CHANNEL) }
        if (id != null) return Attribution(field.label().take(200), id, avatar, published)
    }
    // TV video cards often have no browse link. Only consider the leading label, never a later stat.
    val first = lines.firstOrNull()?.takeUnless { statistics.containsMatchIn(it) ||
        relativeDate.containsMatchIn(it) || it == published.normalized() }.orEmpty()
    val name = bylines.map { it.label() }.firstOrNull { it.isNotBlank() } ?: first
    val id = sequenceOf(string("channelId"), channel.command().browseId())
        .firstOrNull { it.valid(Kind.CHANNEL) }.orEmpty()
    return Attribution(name.take(200), id, avatar, published)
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
    val (name, authorId, avatar, published) = author()
    return Film(id, title, name, live = live, length = length, channelId = authorId, short = short,
        thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg", info = label("descriptionSnippet").take(1500),
        authorThumb = avatar, publishedText = published)
}

private fun JSONObject.playlist(): Film? {
    if (string("contentType").let { it.isNotEmpty() && "PLAYLIST" !in it }) return null
    val id = string("playlistId").ifEmpty { string("contentId") }.ifEmpty { command().browseId() }.removePrefix("VL")
    if (!id.valid(Kind.PLAYLIST)) return null
    val name = title().takeIf { it.isNotEmpty() } ?: return null
    val (creator, owner, avatar, published) = author()
    return Film(id, name, creator, kind = Kind.PLAYLIST, channelId = owner, thumb = cover(),
        authorThumb = avatar, publishedText = published)
}

private fun JSONObject.channelCard(proven: Boolean, recommendation: Boolean = false): Film? {
    if (string("contentType").let { it.isNotEmpty() && "CHANNEL" !in it }) return null
    if (has("videoId") || has("playlistId") || command().part("watchEndpoint") != null) return null
    val id = string("contentId").ifEmpty { string("channelId") }.ifEmpty { command().browseId() }
    if (!id.valid(Kind.CHANNEL)) return null
    val target = command().browseId()
    if (target.isNotEmpty() && id != target) return null
    val name = title().takeIf { it.isNotBlank() } ?: return null
    val states = listOf(this, part("subscribeButton","subscribeButtonRenderer"),
        part("subscriptionButton","subscribeButtonRenderer"), part("subscribeButtonRenderer"))
        .mapNotNull { it?.opt("subscribed") as? Boolean ?: it?.opt("isSubscribed") as? Boolean }
    if (!recommendation && (false in states || !proven && true !in states)) return null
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
    "tvBrowseRenderer","tvSurfaceRenderer","richItemRenderer","richSectionRenderer","shelfRenderer",
    "sectionListContinuation","itemSectionContinuation","gridContinuation","richGridContinuation",
    "playlistVideoListContinuation","horizontalListContinuation","verticalListContinuation",
    "appendContinuationItemsAction","reloadContinuationItemsCommand"
)

private val tabHosts = setOf("tvSecondaryNavRenderer","tvSecondaryNavSectionRenderer","tvTabbedRenderer",
    "twoColumnBrowseResultsRenderer","singleColumnBrowseResultsRenderer")
private val tabKinds = listOf("tabRenderer","expandableTabRenderer","tvTabRenderer",
    "tvSecondaryNavTabRenderer","tvSecondaryNavItemRenderer")
private val menuEntries = tabKinds + listOf("guideEntryRenderer","tvNavigationItemRenderer",
    "navigationItemRenderer","menuNavigationItemRenderer","compactLinkRenderer","channelRenderer",
    "tvSecondaryNavMenuItemRenderer","gridChannelRenderer")
private val menuSections = setOf("tvSecondaryNavRenderer","tvSecondaryNavSectionRenderer",
    "tvSecondaryNavMenuRenderer","tvNavigationRenderer","guideSectionRenderer","menuRenderer",
    "guideCollapsibleSectionEntryRenderer","guideCollapsibleEntryRenderer","sectionListRenderer",
    "itemSectionRenderer","verticalListRenderer","gridRenderer","expandedShelfContentsRenderer",
    "guideSubscriptionsSectionRenderer")
private val navLists = setOf("tabs","sections","items","contents","entries","navigationItems","expandableItems")
private val navLinks = setOf("secondaryNav","secondaryNavigation","navigation","menu")

private fun JSONObject.destinationId(): String = command().browseId().ifEmpty { browseId() }
    .ifEmpty { string("browseId") }.ifEmpty { string("tabIdentifier").takeIf { it.startsWith("FE") }.orEmpty() }

private fun JSONObject.suggested(): Boolean {
    val title = label("title").ifEmpty { part("headerRenderer","shelfHeaderRenderer").label("title") }.lowercase()
    return listOf("recommend","suggest","рекоменд","похож","вам может понравиться").any { it in title }
}

private fun JSONObject.validateBrowse() {
    val error = part("error")
    if (part("responseContext","mainAppWebResponseContext")?.optBoolean("loggedOut") == true ||
        error?.optInt("code") == 401 || error.string("status") == "UNAUTHENTICATED")
        throw AccountSignInRequired()
    if (has("error") || children("alerts").any { it.part("alertRenderer").string("type") == "ERROR" })
        throw IOException("YouTube не открыл этот раздел")
}

/** Call only on FEsubscriptions. Its TV side menu is separate from the recommendations and videos. */
internal suspend fun extractSubscriptionChannels(response: JSONObject): List<Film> {
    val context = currentCoroutineContext()
    context.ensureActive()
    response.validateBrowse()
    return SubscriptionMenu(context).read(response)
}

private class SubscriptionMenu(private val context: CoroutineContext) {
    private val found = linkedMapOf<String,Film>()
    private var remaining = 24000

    fun read(response: JSONObject): List<Film> {
        response.part("contents")?.let { visit(it, false, 0) }
        response.part("continuationContents")?.let { visit(it, false, 0) }
        context.ensureActive()
        return found.values.toList()
    }

    private fun entry(item: JSONObject) {
        val target = item.destinationId()
        if (target.isNotEmpty() && !target.valid(Kind.CHANNEL) && target != "FEsubscriptions") return
        val id = sequenceOf(item.string("channelId"), item.string("tabIdentifier"),
            item.string("contentId"), item.string("guideEntryId"), target).firstOrNull { it.valid(Kind.CHANNEL) } ?: return
        if (target.valid(Kind.CHANNEL) && target != id) return
        if (item.has("videoId") || item.command().part("watchEndpoint") != null ||
            listOf(item,item.part("subscribeButton","subscribeButtonRenderer")).any {
                it?.opt("subscribed") == false || it?.opt("isSubscribed") == false
            }) return
        val title = item.title().ifBlank { item.label("formattedTitle") }.ifBlank { item.label("text") }
        if (title.isBlank()) return
        val image = item.cover().ifEmpty { item.part("avatar").art() }
        found.putIfAbsent(id, Film(id,title.take(500),title.take(200),kind = Kind.CHANNEL,channelId = id,thumb = image))
    }

    // Narrow allowlist: never descend into video rows, bylines, actions, ads or recommendation shelves.
    private fun visit(wrapper: JSONObject, inside: Boolean, depth: Int) {
        if (depth > 24 || --remaining < 0) throw IOException("Слишком большой список каналов")
        if (remaining % 128 == 0) context.ensureActive()
        for (key in wrapper.keys()) {
            if (inside && key in navLists && wrapper.optJSONArray(key) != null) {
                wrapper.children(key).forEach { visit(it, true, depth + 1) }
                continue
            }
            val node = wrapper.optJSONObject(key) ?: continue
            if (key in menuEntries) {
                if (inside) entry(node)
                if (key in tabKinds && node.destinationId() in setOf("FEsubscriptions","FEchannels","") &&
                    (node.optBoolean("selected") || node.destinationId() == "FEsubscriptions"))
                    node.part("content")?.let { visit(it, false, depth + 1) }
                continue
            }
            if (key in listOf("genericPromoRenderer","feedNudgeRenderer","backgroundPromoRenderer")) {
                if (node.requiresSignIn()) throw AccountSignInRequired()
                continue
            }
            val tv = key == "tvBrowseRenderer" || key == "tvSurfaceContentRenderer" || key == "tvSurfaceRenderer"
            val nav = key.startsWith("tvSecondaryNav") || key == "tvNavigationRenderer" ||
                key == "guideSubscriptionsSectionRenderer"
            if (!tv && key !in tabHosts && key !in menuSections) continue
            if (key in menuSections && node.suggested()) continue
            val menu = inside || nav
            if (tv || key in tabHosts || menu) {
                for (field in navLinks) {
                    node.part(field)?.let { visit(it, true, depth + 1) }
                    node.children(field).forEach { visit(it, true, depth + 1) }
                }
                for (field in listOf("content","contents")) {
                    node.part(field)?.let { visit(it, menu && (field != "content" || !nav), depth + 1) }
                }
                for (field in navLists) {
                    node.children(field).forEach { visit(it, menu || (tv && field == "tabs"), depth + 1) }
                }
            }
        }
    }
}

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
        feed == AccountFeed.LATER || feed == AccountFeed.LIKED || feed == AccountFeed.PLAYLISTS ||
        feed == AccountFeed.CHANNELS
    private var inCarousel = false
    private var channelContinuation = false
    private var carouselCount = 0
    private var carouselNext: String? = null
    private var remaining = 24000
    private var cursor: String? = null
    private var cursorDepth = Int.MAX_VALUE

    fun read(root: JSONObject, previous: String?): AccountPage {
        root.validateBrowse()
        channelContinuation = previous != null && feed == AccountFeed.CHANNELS
        root.part("contents")?.let { scan(it) }
        root.part("continuationContents")?.let { scan(it) }
        if (!queueOnly) for (field in listOf("onResponseReceivedActions","onResponseReceivedEndpoints","onResponseReceivedCommands")) {
            root.children(field).take(32).forEach { if (!queueOnly) scan(it) }
        }
        context.ensureActive()
        if (feed == AccountFeed.CHANNELS && found.isEmpty()) {
            SubscriptionMenu(context).read(root).forEach { found[it.key] = it }
            if (found.isNotEmpty()) known = true
        }
        // A single standalone TV row has its own cursor. Multiple shelves have unrelated cursors.
        if (singleRow && !queueOnly && cursor == null && carouselCount == 1) cursor = carouselNext
        if (found.isEmpty() && nudge && cursor == null) throw AccountFeedNudge()
        if (!known && cursor == null) throw IOException("Не удалось распознать раздел YouTube")
        return AccountPage(found.values.toList(), cursor?.takeUnless { it == previous })
    }

    private fun continuation(value: String, depth: Int) {
        if (!value.validPageKey()) return
        if (inCarousel) {
            if (carouselNext == null) carouselNext = value
        } else if (depth < cursorDepth) {
            cursor = value
            cursorDepth = depth
        }
    }

    private fun scanTabs(node: JSONObject, depth: Int, shorts: Boolean, trusted: Boolean) {
        val tabs = sequenceOf("tabs","items","contents").flatMap { node.children(it) }
            .mapNotNull { item -> tabKinds.firstNotNullOfOrNull { item.part(it) } }.toList()
        val restrict = feed == AccountFeed.SUBSCRIPTIONS || feed == AccountFeed.CHANNELS
        fun matches(tab: JSONObject): Boolean {
            val id = tab.destinationId()
            return !restrict || id.isEmpty() || id == feed.destination
        }
        val selected = tabs.firstOrNull { it.optBoolean("selected") || it.optBoolean("isSelected") }
        val chosen = selected?.takeIf(::matches)
            ?: tabs.firstOrNull { matches(it) && it.destinationId() == feed?.destination &&
                (it.has("content") || it.command().hasContinuation()) }
            ?: tabs.singleOrNull { matches(it) && it.has("content") && !it.has("selected") && !it.has("isSelected") }
        val body = chosen.part("content") ?: chosen.part("contents")
        if (body != null) {
            scan(body, depth + 1, shorts, trusted)
            return
        }
        if (selected != null && !matches(selected)) return
        // A TV host may keep the active surface beside its rail, outside the selected tab.
        val surface = node.part("content") ?: node.part("contents") ?: node.part("surface")
        if (surface != null) scan(surface, depth + 1, shorts, trusted)
        else if (chosen != null) continuation(chosen.command().part("continuationCommand").string("token"), depth)
        else if (tabs.isEmpty()) for (field in listOf("sections","contents","items")) {
            node.children(field).forEach { scan(it, depth + 1, shorts, trusted) }
        }
    }

    private fun JSONObject?.hasContinuation() = part("continuationCommand").string("token").validPageKey()

    private fun homeCard(key: String, node: JSONObject, shorts: Boolean): Film? = when (key) {
        in channelCards -> node.channelCard(true, recommendation = true)
        in playlistCards -> node.playlist()
        in mixedCards -> node.video(key, shorts) ?: node.channelCard(true, recommendation = true) ?: node.playlist()
        else -> node.video(key, shorts)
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
                "messageRenderer", "backgroundPromoRenderer", "genericPromoRenderer", "tvMessageRenderer", "feedNudgeRenderer" -> {
                    if (node.requiresSignIn()) throw AccountSignInRequired()
                    if (key == "feedNudgeRenderer" || key == "genericPromoRenderer") nudge = true else known = true
                }
                "twoColumnRenderer" -> {
                    // TV playlists put the decorative summary on the left and the actual queue on the right.
                    node.part("rightColumn")?.let { scan(it, depth + 1, shorts, channelList) }
                }
                in tabHosts -> scanTabs(node,depth,shorts,channelList)
                "continuationItemRenderer" -> {
                    val endpoint = node.part("continuationEndpoint") ?: node.part("button","buttonRenderer","command")
                    if (feed != AccountFeed.CHANNELS || channelList)
                        continuation(endpoint.part("continuationCommand").string("token"), depth)
                }
                in videoCards, in channelCards, in playlistCards, in mixedCards -> {
                    if (feed != AccountFeed.CHANNELS && feed != AccountFeed.SUBSCRIPTIONS) known = true
                    val film = when (feed) {
                        AccountFeed.HOME -> homeCard(key,node,shorts)
                        AccountFeed.CHANNELS -> if (key in channelCards || key in mixedCards)
                            node.channelCard(channelList) else null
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
                    if (node.has("tabs") && key.startsWith("tv")) {
                        scanTabs(node,depth,shorts,channelList)
                        continue
                    }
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
                    if (feed == AccountFeed.SUBSCRIPTIONS && shelf) {
                        val scope = node.destinationId()
                        if (node.suggested() || scope.startsWith("FE") && scope != feed.destination) continue
                    }
                    if (feed == AccountFeed.CHANNELS) {
                        if (key == "richSectionRenderer" || key == "reelShelfRenderer") continue
                        if (shelf) {
                            val target = node.part("endpoint").browseId()
                            val title = node.label("title").ifEmpty { shelfHeader.label("title") }.lowercase()
                            if (target.isNotEmpty() && target != feed.destination || node.suggested()) continue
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
                    val outerCarousel = inCarousel
                    if (horizontal) {
                        inCarousel = true
                        if (trusted) carouselCount++
                    }
                    if (feed != AccountFeed.CHANNELS || trusted) {
                        node.children("continuations").take(8).forEach { token ->
                            continuation(token.part("nextContinuationData").string("continuation"), depth)
                        }
                    }
                    node.part("content")?.let { scan(it, depth + 1, short, trusted) }
                    node.part("contents")?.let { scan(it, depth + 1, short, trusted) }
                    for (field in listOf("contents","items","continuationItems","sections")) {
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
                    inCarousel = outerCarousel
                }
            }
        }
    }
}
