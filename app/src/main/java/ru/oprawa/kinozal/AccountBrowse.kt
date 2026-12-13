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

internal data class AccountPage(
    val items: List<Film>, val next: String? = null,
    // On FEsubscriptions a prompt to subscribe also describes the missing side menu.
    // An ordinary empty video grid alone says nothing about subscribed channels.
    val subscriptionInvite: Boolean = false,
    // Keep headings in the current account's Home only, never on a saved Film.
    val homeHeadings: Map<String,String> = emptyMap()
) {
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

private fun JSONObject?.pageToken(allowReload: Boolean = false): String {
    val value = part("nextContinuationData")?.opt("continuation") as? String
        ?: if (allowReload) part("reloadContinuationData")?.opt("continuation") as? String else null
    return value?.takeIf { it.validPageKey() }.orEmpty()
}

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

private fun JSONObject?.browseId(): String {
    val command = part("innertubeCommand") ?: this
    val direct = command.part("browseEndpoint").string("browseId")
    if (direct.isNotEmpty()) return direct
    // TV wraps some navigations alongside non-navigation commands. Never pick an
    // arbitrary channel if the command group targets multiple destinations.
    return command.part("commandExecutorCommand").children("commands").take(16)
        .map { (it.part("innertubeCommand") ?: it).part("browseEndpoint").string("browseId") }
        .filter { it.isNotBlank() }.distinct().singleOrNull().orEmpty()
}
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
        .ifBlank { lines.firstOrNull { subscriptionDateLabel(it) }.orEmpty() }.take(100)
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
        subscriptionDateLabel(it) || it == published.normalized() }.orEmpty()
    val name = bylines.map { it.label() }.firstOrNull { it.isNotBlank() } ?: first
    val id = sequenceOf(string("channelId"), channel.command().browseId())
        .firstOrNull { it.valid(Kind.CHANNEL) }.orEmpty()
    // A joint upload can put both authors in a sheet attached to the byline.
    // Accept only its leading named collaborator, never traverse card menus.
    val collaborator = tv.firstOrNull().children("runs").firstOrNull()?.command()
        .part("showSheetCommand","panelLoadingStrategy","inlineContent","sheetViewModel","content","listViewModel")
        .children("listItems").firstOrNull().part("listItemViewModel")
    if (collaborator != null) {
        val owner = collaborator.command().browseId()
        val label = collaborator.label("title").normalized()
        if (owner.valid(Kind.CHANNEL) && (id.isEmpty() || id == owner) && label.isNotEmpty() &&
            (name == label || name.startsWith("$label ") || name.startsWith("$label,"))) {
            val photo = collaborator.part("leadingAccessory","avatarViewModel","image").art()
            return Attribution(name.take(200), owner, avatar.ifEmpty { photo }, published)
        }
    }
    return Attribution(name.take(200), id, avatar, published)
}

internal fun accountResume(length: Long, seconds: Long?, percent: Int?): Long {
    if(length <= 0 || percent == 100) return 0
    val position = when {
        seconds != null && seconds in 0..36000000 -> seconds * 1000L
        percent != null && percent in 1..99 -> length * percent / 100
        else -> return 0
    }
    return resumePoint(position,length,false)
}

private fun JSONObject.video(renderer: String, shortsShelf: Boolean): Film? {
    if (!optBoolean("isPlayable", true) || has("unplayableText")) return null
    val command = command()
    val reel = command.part("reelWatchEndpoint")
    // The card owns its identity and progress. A stale watch command can refer to
    // a different video. In that case ignore its start time, not the history row.
    val video = string("videoId")
    val content = string("contentId")
    if (video.isNotEmpty() && content.isNotEmpty() && video != content) return null
    val id = video.ifEmpty { content }.ifEmpty {
        sequenceOf(command.part("watchEndpoint").string("videoId"), reel.string("videoId"))
            .filter { it.isNotEmpty() }.distinct().singleOrNull().orEmpty()
    }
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
    val broadcast = cardBroadcast(overlays.any { it.string("style") == "UPCOMING" }, metadata()) ?: return null
    val upcoming = broadcast.upcoming
    val replay = broadcast.replay
    val live = !upcoming && !replay && (overlays.any { it.string("style") == "LIVE" } ||
        badges.any { it.string("style") == "BADGE_STYLE_TYPE_LIVE_NOW" } ||
        flags.any { it.string("badgeStyle") == "THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE" || it.part("icon").string("iconType") == "LIVE" } ||
        contentType == "TILE_CONTENT_TYPE_LIVE")
    if (shortsShelf && (upcoming || replay)) return null
    val short = !live && !upcoming && !replay && (shortsShelf || reel != null || renderer == "reelItemRenderer" ||
        renderer == "shortsLockupViewModel" || "SHORT" in contentType || "REEL" in contentType ||
        overlays.any { it.string("style") == "SHORTS" } ||
        command.part("commandMetadata","webCommandMetadata").string("url").startsWith("/shorts/"))
    val seconds = optLong("lengthSeconds", 0).takeIf { it in 1..36000000L }
    val length = if (live || upcoming) 0L else seconds?.times(1000L) ?: (
        sequenceOf(label("lengthText"), metadata().label("lengthText")) +
            overlays.asSequence().map { it.label("text") } + flags.asSequence().map { it.label("text") }
        ).map(::publicDuration).firstOrNull { it > 0 } ?: 0L
    val endpoint = command.part("watchEndpoint")
    val start = endpoint?.takeIf { it.string("videoId") == id }?.opt("startTimeSeconds")?.toString()?.toLongOrNull()
    val percent = (children("thumbnailOverlays") + header.children("thumbnailOverlays") +
        part("contentImage","thumbnailViewModel").children("overlays")).take(32)
        .mapNotNull { (it.part("thumbnailOverlayResumePlaybackRenderer") ?: it.part("thumbnailOverlayProgressBarViewModel"))
            ?.optInt("percentDurationWatched",-1) }
        .firstOrNull { it in 0..100 }
    val position = if (short || live || upcoming) 0L else accountResume(length,start,percent)
    val (name, authorId, avatar, published) = author()
    return Film(id, title, name, live = live, length = length, channelId = authorId, short = short,
        thumb = (if (short) cover() else "").ifEmpty { "https://i.ytimg.com/vi/$id/hqdefault.jpg" },
        info = label("descriptionSnippet").take(1500),
        authorThumb = avatar, publishedText = if (upcoming) "" else published, remotePosition = position,
        scheduledAt = broadcast.scheduledAt, replay = replay)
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
    "tvBrowseRenderer","tvSurfaceRenderer","tvSurfaceContentContinuation","richItemRenderer","richSectionRenderer","shelfRenderer",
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
    val title = listOf(label("title"),part("headerRenderer","shelfHeaderRenderer").label("title"),
        label("showMoreText"),label("showFewerText")).joinToString(" ").lowercase().trim()
    return listOf("recommend","suggest","рекоменд","похож","вам может понравиться","most relevant",
        "самое актуальное","самые интересные","самое интересное","релевантн","top picks",
        "самое важное","выбор для вас").any { it in title } || title in setOf("для вас","for you","shorts")
}

private fun JSONObject.subscriptionSection(): JSONObject? {
    // A second section can advertise channels outside the subscription directory.
    val sections = children("sections").mapNotNull { it.part("tvSecondaryNavSectionRenderer") }
        .filter { it.has("tabs") && !it.suggested() }.toList()
    return sections.firstOrNull { section ->
        section.children("tabs").any { wrapper ->
            tabKinds.any { wrapper.part(it)?.destinationId() == "FEsubscriptions" }
        }
    } ?: sections.firstOrNull()
}

private fun JSONObject?.continuationCommand(): String {
    val command = part("innertubeCommand") ?: this
    val direct = command.part("continuationCommand")?.opt("token") as? String
    if (direct != null && direct.validPageKey()) return direct
    return command.part("commandExecutorCommand").children("commands").take(16)
        .mapNotNull { (it.part("innertubeCommand") ?: it).part("continuationCommand")?.opt("token") as? String }
        .filter { it.validPageKey() }.distinct().singleOrNull().orEmpty()
}

// Some TV pages combine a long, unlabelled preview strip and several compact
// rows of recent uploads. Only discard an oversized leading strip when the
// following rows actually form a compact shelf grid. Keep partial final rows.
private fun JSONObject.subscriptionGridStart(): Int {
    val rows = optJSONArray("contents") ?: return 0
    if (rows.length() !in 2..8192) return 0
    var pendingStrip = false
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: continue
        val shelf = row.part("shelfRenderer")
        val content = shelf.part("content")
        val grid = row.part("gridRenderer") ?: content.part("gridRenderer")
        val items = grid?.optJSONArray("items") ?: content.part("horizontalListRenderer")?.optJSONArray("items")
            ?: return 0
        if (shelf?.suggested() == true || grid?.suggested() == true ||
            "SHORTS" in shelf.string("tvhtml5ShelfRendererType")) continue
        val labelled = shelf.label("title").isNotBlank() ||
            shelf.part("headerRenderer","shelfHeaderRenderer").label("title").isNotBlank() ||
            grid.label("title").isNotBlank()
        if (labelled) return 0
        if (items.length() > 4) pendingStrip = true
        else if (items.length() > 0) return if (pendingStrip && shelf != null) index else 0
    }
    return 0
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
internal suspend fun extractSubscriptionChannels(
    response: JSONObject,
    localTab: ((title: String, image: String, reload: String) -> Film)? = null
): List<Film> {
    val context = currentCoroutineContext()
    context.ensureActive()
    response.validateBrowse()
    return SubscriptionMenu(context,localTab).read(response)
}

private class SubscriptionMenu(
    private val context: CoroutineContext,
    private val localTab: ((String,String,String) -> Film)? = null
) {
    private val found = linkedMapOf<String,Film>()
    private var remaining = 24000

    fun read(response: JSONObject): List<Film> {
        response.part("contents")?.let { visit(it, false, 0) }
        response.part("continuationContents")?.let { visit(it, false, 0) }
        context.ensureActive()
        return found.values.toList()
    }

    private fun entry(item: JSONObject, isTab: Boolean = false, channelList: Boolean = false) {
        val target = item.destinationId()
        if (target.isNotEmpty() && !target.valid(Kind.CHANNEL) && target != "FEsubscriptions") return
        val id = sequenceOf(item.string("channelId"), item.string("tabIdentifier"),
            item.string("contentId"), item.string("guideEntryId"), target).firstOrNull { it.valid(Kind.CHANNEL) }
        if (target.valid(Kind.CHANNEL) && target != id) return
        if (item.has("videoId") || item.command().part("watchEndpoint") != null ||
            listOf(item,item.part("subscribeButton","subscribeButtonRenderer")).any {
                it?.opt("subscribed") == false || it?.opt("isSubscribed") == false
            }) return
        val title = item.title().ifBlank { item.label("formattedTitle") }.ifBlank { item.label("text") }
        if (title.isBlank()) return
        val image = item.cover().ifEmpty { item.part("avatar").art() }
        if (id != null) {
            found.putIfAbsent(id, Film(id,title.take(500),title.take(200),kind = Kind.CHANNEL,channelId = id,thumb = image))
        } else if (isTab && localTab != null && (image.isNotEmpty() || channelList) && !item.suggested()) {
            // TV sometimes exposes no public UC id at all. The item's reload command
            // is valid only for opening this subscribed channel in the current account.
            val surface = item.part("content","tvSurfaceContentRenderer")
            val token = surface.part("continuation").pageToken(allowReload = true)
                .ifEmpty { item.command().continuationCommand() }
            if (token.isNotEmpty()) {
                val film = localTab(title.take(500),image,token)
                found.putIfAbsent(film.id,film)
            }
        }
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
            if (key == "tvSecondaryNavRenderer") {
                val section = node.subscriptionSection()
                if (section != null) {
                    visit(JSONObject().put("tvSecondaryNavSectionRenderer",section),true,depth + 1)
                    continue
                }
            }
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
                    if (field == "tabs" && (tv || nav)) {
                        val first = node.children(field).firstOrNull()
                        val lead = tabKinds.firstNotNullOfOrNull { first.part(it) }
                        val directory = key == "tvSecondaryNavSectionRenderer" && lead?.destinationId() == "FEsubscriptions"
                        node.children(field).forEachIndexed { index, wrapper ->
                            if (index % 128 == 0) context.ensureActive()
                            val tab = tabKinds.firstNotNullOfOrNull { wrapper.part(it) } ?: return@forEachIndexed
                            // Never turn the all-channels entry into an opaque channel.
                            entry(tab,isTab = index > 0 || tab.destinationId().isEmpty() && !tab.optBoolean("selected"),
                                channelList = directory && index > 0)
                        }
                    } else node.children(field).forEach { visit(it, menu, depth + 1) }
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
    return listOf("button","buttonRenderer","buttonViewModel","actionButton","primaryButton","command",
        "navigationEndpoint","onTap","innertubeCommand","serviceEndpoint").any {
        part(it)?.requiresSignIn(depth + 1) == true
    } || children("buttons").take(8).any { it.requiresSignIn(depth + 1) }
}

// A generic promo can also be an upsell or a service notice. Only use it as
// evidence of an empty personal shelf when the text addresses that shelf.
private fun JSONObject.emptyPrompt(key: String, feed: AccountFeed?): Boolean {
    val text = listOf("title","headline","subtitle","description","bodyText","text","message",
        "promoTitle","promoDescription","body","subtext")
        .joinToString(" ") { label(it) }.lowercase().trim()
    if (text.isBlank() || has("error") || string("type") == "ERROR" ||
        listOf("ошиб","не удалось","повторите","недоступ","войдите","error","try again","unavailable","went wrong","sign in")
            .any { it in text }) return false
    if (feed == AccountFeed.SUBSCRIPTIONS || feed == AccountFeed.CHANNELS)
        return listOf("подпиш","подписывай","нет подписок","не подписаны","подписаться","subscribe to",
            "no subscriptions","not subscribed","haven't subscribed","haven’t subscribed").any { it in text }
    // Both VLWL and VLLL can return the same unnamed, body-only playlist prompt.
    // Use the requested shelf, never the prompt, to choose which label to display.
    if (feed == AccountFeed.LATER || feed == AccountFeed.LIKED) {
        if ("плейлист" in text && ("нет видео" in text || "нет ни одного видео" in text ||
                "видео нет" in text || "плейлист пуст" in text)) return true
        if ("playlist" in text && ("no videos" in text || "playlist is empty" in text)) return true
    }
    if (key == "feedNudgeRenderer") return true
    return when(feed) {
        AccountFeed.HISTORY -> listOf("истори","просмотр","watch history","videos you watch")
        AccountFeed.LATER -> listOf("смотреть позже","watch later","сохрани","save video")
        AccountFeed.LIKED -> listOf("понрав","нравится","liked videos","videos you like")
        AccountFeed.PLAYLISTS -> listOf("плейлист","playlist")
        else -> return false
    }.any { it in text }
}

private class AccountReader(private val feed: AccountFeed?, private val context: CoroutineContext) {
    private val found = linkedMapOf<String,Film>()
    private val headings = mutableMapOf<String,String>()
    private var heading = ""
    private var known = false
    private var nudge = false
    private var emptyPrompt = false
    private var queueOnly = false
    private val singleRow = feed == null || feed == AccountFeed.HISTORY || feed == AccountFeed.SUBSCRIPTIONS ||
        feed == AccountFeed.LATER || feed == AccountFeed.LIKED || feed == AccountFeed.PLAYLISTS ||
        feed == AccountFeed.CHANNELS || feed == AccountFeed.SHORTS
    private var inCarousel = false
    private var channelContinuation = false
    private var carouselCount = 0
    private var carouselCursors = 0
    private var hasRowCursor = false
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
        val lastRowCursor = feed == AccountFeed.SUBSCRIPTIONS && carouselCursors == 1
        if (singleRow && !queueOnly && cursor == null && (carouselCount == 1 || lastRowCursor)) cursor = carouselNext
        if (found.isEmpty() && cursor == null) {
            if (previous == null && emptyPrompt) when(feed) {
                AccountFeed.SUBSCRIPTIONS -> return AccountPage(emptyList(), subscriptionInvite = true)
                AccountFeed.CHANNELS, AccountFeed.HISTORY, AccountFeed.LATER,
                AccountFeed.LIKED, AccountFeed.PLAYLISTS -> return AccountPage(emptyList())
                else -> Unit
            }
            if (nudge) throw AccountFeedNudge()
        }
        if (!known && cursor == null) throw IOException("Не удалось распознать раздел YouTube")
        return AccountPage(found.values.toList(), cursor?.takeUnless { it == previous }, homeHeadings = headings)
    }

    private fun continuation(value: String, depth: Int) {
        if (!value.validPageKey()) return
        if (inCarousel) {
            if (!hasRowCursor) {
                hasRowCursor = true
                carouselNext = value
                carouselCursors++
            }
        } else if (depth < cursorDepth) {
            cursor = value
            cursorDepth = depth
        }
    }

    private fun scanTabs(node: JSONObject, depth: Int, shorts: Boolean, trusted: Boolean) {
        val host = if (feed == AccountFeed.SUBSCRIPTIONS) node.subscriptionSection() ?: node else node
        val tabs = sequenceOf("tabs","items","contents").flatMap { host.children(it) }
            .mapNotNull { item -> tabKinds.firstNotNullOfOrNull { item.part(it) } }.toList()
        val restrict = feed == AccountFeed.SUBSCRIPTIONS || feed == AccountFeed.CHANNELS
        fun matches(tab: JSONObject): Boolean {
            val id = tab.destinationId()
            return !restrict || id.isEmpty() || id == feed.destination
        }
        val selected = tabs.firstOrNull { it.optBoolean("selected") || it.optBoolean("isSelected") }
        val all = if (feed == AccountFeed.SUBSCRIPTIONS) tabs.firstOrNull { tab ->
            tab.destinationId() == feed.destination && (tab.has("content") || tab.command().continuationCommand().isNotEmpty())
        } else null
        val anonymousAll = if (feed == AccountFeed.SUBSCRIPTIONS && host !== node) tabs.firstOrNull()?.takeIf {
            it.destinationId().isEmpty() && !it.has("thumbnail") && it.has("content")
        } else null
        val chosen = anonymousAll ?: all ?: selected?.takeIf(::matches)
            ?: tabs.firstOrNull { it.destinationId() == feed?.destination && it.has("content") }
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
        else if (chosen != null) continuation(chosen.command().continuationCommand(), depth)
        else if (tabs.isEmpty()) for (field in listOf("sections","contents","items")) {
            node.children(field).forEach { scan(it, depth + 1, shorts, trusted) }
        }
    }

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
                    if (node.emptyPrompt(key,feed)) emptyPrompt = true
                    if (key == "feedNudgeRenderer" || key == "genericPromoRenderer") nudge = true
                    else if (feed == null || feed == AccountFeed.HOME || feed == AccountFeed.SHORTS) known = true
                }
                "twoColumnRenderer" -> {
                    // TV playlists put the decorative summary on the left and the actual queue on the right.
                    node.part("rightColumn")?.let { scan(it, depth + 1, shorts, channelList) }
                }
                "twoColumnSearchResultsRenderer", "tvSearchRenderer", "tvSearchResultsRenderer" -> {
                    // Search responses reuse the home card types. Ignore secondary
                    // columns, refinements, suggestions and unrelated watch links.
                    if (feed == AccountFeed.HOME) {
                        val primary = node.part("primaryContents") ?: node.part("results") ?: node.part("contents")
                        primary?.let { scan(it, depth + 1, shorts, channelList) }
                    }
                }
                in tabHosts -> scanTabs(node,depth,shorts,channelList)
                "continuationItemRenderer" -> {
                    val endpoint = node.part("continuationEndpoint") ?: node.part("button","buttonRenderer","command")
                        ?: node.part("button","buttonViewModel","onTap","innertubeCommand")
                        ?: node.part("button","buttonViewModel","rendererContext","commandContext","onTap","innertubeCommand")
                    if (feed != AccountFeed.CHANNELS || channelList)
                        continuation(endpoint.continuationCommand(), depth)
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
                        if(found.putIfAbsent(film.key, film) == null && heading.isNotBlank())
                            headings[film.key] = heading
                    }
                }
                in containers -> {
                    if (key == "reloadContinuationItemsCommand" && node.string("slot") == "RELOAD_CONTINUATION_SLOT_HEADER")
                        continue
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
                    // A recommendation below an empty history is not proof of a watch.
                    if(feed == AccountFeed.HISTORY && (shelf || key == "gridRenderer")) {
                        val scope = node.destinationId()
                        if(node.suggested() || scope.startsWith("FE") && scope != feed.destination) continue
                    }
                    if (feed == AccountFeed.SUBSCRIPTIONS && (shelf || key == "gridRenderer" || key == "reelShelfRenderer")) {
                        val scope = node.destinationId()
                        val title = node.label("title").ifEmpty { shelfHeader.label("title") }.lowercase().trim()
                        if (node.suggested() || scope.startsWith("FE") && scope != feed.destination ||
                            key == "reelShelfRenderer" || "SHORTS" in node.string("tvhtml5ShelfRendererType") ||
                            node.string("iconType") == "SHORTS" || title in setOf("popular","популярное","популярные видео")) continue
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
                        shelf && (node.string("iconType") == "SHORTS" ||
                            "SHORTS" in node.string("tvhtml5ShelfRendererType"))
                    // A shelf can have its own carousel continuation. Prefer the outer page cursor.
                    val outerCarousel = inCarousel
                    val outerHasCursor = hasRowCursor
                    if (horizontal) {
                        inCarousel = true
                        hasRowCursor = false
                        if (trusted) carouselCount++
                    }
                    val surface = key == "tvSurfaceContentRenderer" || key == "tvSurfaceContentContinuation"
                    if (feed != AccountFeed.CHANNELS || trusted) {
                        node.children("continuations").take(8).forEach { token ->
                            continuation(token.pageToken(), depth)
                        }
                        if (surface) continuation(node.part("continuation").pageToken(),depth)
                    }
                    val parentHeading = heading
                    if(feed == AccountFeed.HOME && shelf) {
                        heading = node.label("title").ifEmpty { shelfHeader.label("title") }
                            .ifEmpty { node.part("header","shelfHeaderRenderer").label("title") }
                            .ifEmpty { node.part("header","richShelfHeaderRenderer").label("title") }
                            .take(120).trim()
                    }
                    node.part("content")?.let { scan(it, depth + 1, short, trusted) }
                    node.part("contents")?.let { scan(it, depth + 1, short, trusted) }
                    for (field in listOf("contents","items","continuationItems","sections")) {
                        val list = node.optJSONArray(field) ?: continue
                        if (list.length() > 8192) throw IOException("Слишком большой раздел YouTube")
                        if (list.length() == 0 && (feed != AccountFeed.CHANNELS || trusted)) known = true
                        val scanningQueue = queueOnly
                        val start = if (feed == AccountFeed.SUBSCRIPTIONS && field == "contents" &&
                            key in setOf("sectionListRenderer","sectionListContinuation")) node.subscriptionGridStart() else 0
                        for (i in start until list.length()) {
                            if (queueOnly && !scanningQueue) break
                            val item = list.optJSONObject(i) ?: continue
                            scan(item, depth + 1, short, trusted)
                        }
                    }
                    if (surface && feed == AccountFeed.SUBSCRIPTIONS && found.isEmpty() && !nudge &&
                        cursor == null && carouselNext == null) {
                        continuation(node.part("continuation").pageToken(allowReload = true),depth)
                    }
                    inCarousel = outerCarousel
                    heading = parentHeading
                    if (horizontal) hasRowCursor = outerHasCursor
                }
            }
        }
    }
}
