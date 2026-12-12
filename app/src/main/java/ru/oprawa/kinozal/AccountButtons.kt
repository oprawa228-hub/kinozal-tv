package ru.oprawa.kinozal

import org.json.JSONArray
import org.json.JSONObject

internal enum class AccountAction { SUBSCRIBE, UNSUBSCRIBE, LIKE, REMOVE_LIKE, ADD_LATER, REMOVE_LATER }
internal class AccountButton(val action: AccountAction, val target: String, val payload: JSONObject)

private fun JSONObject?.field(vararg path: String): JSONObject? {
    var node = this
    for (name in path) node = node?.optJSONObject(name) ?: return null
    return node
}


private fun JSONObject?.entriesOf(name: String): List<JSONObject> {
    val items = this?.optJSONArray(name) ?: return emptyList()
    if (items.length() > 64) return emptyList()
    return (0 until items.length()).mapNotNull { items.optJSONObject(it) }
}

internal fun JSONObject.unavailable(): Boolean {
    val context = field("responseContext","mainAppWebResponseContext")
    return has("error") || (context?.has("loggedOut") == true && context.opt("loggedOut") != false) ||
        has("alerts") && (optJSONArray("alerts")?.length() ?: 65) > 64 ||
        entriesOf("alerts").any { it.field("alertRenderer")?.opt("type") == "ERROR" ||
            it.field("alertWithButtonRenderer")?.opt("type") == "ERROR" }
}

// Extract only the expected action, never an auth prompt, nextEndpoint, menu,
// or arbitrary command sequence. No URL, headers or context come from a button.
private fun JSONObject.actionEndpoint(name: String): JSONObject? {
    val selected = if (has("authDeterminedCommand"))
        field("authDeterminedCommand","authenticatedCommand") else this
    return selected.field(name)
}

private val opaqueParam = Regex("[A-Za-z0-9_+/\\-]+={0,2}")

private fun JSONObject.copyParam(name: String, payload: JSONObject): Boolean {
    if (!has(name)) return true
    val token = opt(name) as? String ?: return false
    if (token.length !in 1..4096) return false
    val base64 = token.replace("%3D", "=", true).replace("%2B", "+", true).replace("%2F", "/", true)
    if (!opaqueParam.matches(base64)) return false
    payload.put(name,token)
    return true
}

internal fun subscriptionButton(response: JSONObject, channelId: String): AccountButton? {
    if (!Resource(Kind.CHANNEL,channelId).valid || response.unavailable()) return null
    val external = response.field("metadata","channelMetadataRenderer")?.opt("externalId")
    if (external != null && external != channelId) return null
    val header = response.field("contents","tvBrowseRenderer","content","tvSurfaceContentRenderer",
        "header","channelHeaderRenderer") ?: response.field("header","channelHeaderRenderer")
        ?: response.field("header","c4TabbedHeaderRenderer") ?: return null
    if (header.has("channelId") && header.opt("channelId") != channelId) return null
    val button = (header.entriesOf("buttons").mapNotNull { it.field("subscribeButtonRenderer")
        ?: it.field("button","subscribeButtonRenderer") } +
        listOfNotNull(header.field("subscribeButton","subscribeButtonRenderer"))).singleOrNull() ?: return null
    if (button.opt("channelId") != channelId || button.opt("enabled") != true ||
        button.has("isDisabled") && button.opt("isDisabled") != false) return null
    val subscribed = button.opt("subscribed") as? Boolean ?: return null
    val name = if (subscribed) "unsubscribeEndpoint" else "subscribeEndpoint"
    val commands = if (button.has("serviceEndpoints")) button.entriesOf("serviceEndpoints")
        else listOfNotNull(button.field("serviceEndpoint"))
    val command = commands.mapNotNull { it.actionEndpoint(name) }.singleOrNull() ?: return null
    val ids = command.optJSONArray("channelIds") ?: return null
    if (ids.length() != 1 || ids.opt(0) != channelId) return null
    val payload = JSONObject().put("channelIds",JSONArray().put(channelId))
    if (!command.copyParam("params",payload)) return null
    val action = if (subscribed) AccountAction.UNSUBSCRIBE else AccountAction.SUBSCRIBE
    return AccountButton(action,channelId,payload)
}

internal fun likeButton(response: JSONObject, videoId: String): AccountButton? {
    if (!Resource(Kind.VIDEO,videoId).valid || response.unavailable()) return null
    val current = response.field("currentVideoEndpoint","watchEndpoint")?.opt("videoId")
    if (response.has("currentVideoEndpoint") && current != videoId) return null
    val metadata = response.field("contents","singleColumnWatchNextResults","results","results")
        .entriesOf("contents").flatMap { listOf(it) + it.field("itemSectionRenderer").entriesOf("contents") }
        .mapNotNull { it.field("videoMetadataRenderer") ?: it.field("musicWatchMetadataRenderer") }
    if (metadata.any { it.has("videoId") && it.opt("videoId") != videoId }) return null
    val controls = response.field("transportControls","transportControlsRenderer")
        .entriesOf("buttons").mapNotNull { it.field("button","likeButtonRenderer") ?: it.field("likeButtonRenderer") }
    val button = if (controls.isNotEmpty()) controls.singleOrNull()
        else metadata.mapNotNull { it.field("likeButton","likeButtonRenderer") }.singleOrNull()
    if (button == null || button.opt("likesAllowed") != true ||
        button.has("isDisabled") && button.opt("isDisabled") != false ||
        button.has("enabled") && button.opt("enabled") != true ||
        button.field("target")?.opt("videoId") != videoId) return null
    val status = button.opt("likeStatus")
    val remove = when (status) {
        "LIKE" -> true
        "INDIFFERENT","DISLIKE" -> false
        else -> return null
    }
    if (metadata.any { it.has("likeStatus") && it.opt("likeStatus") != status }) return null
    val fields = if (remove) listOf("removeLikeCommand","removeLikeNavigationEndpoint","likeCommand","likeNavigationEndpoint")
        else listOf("likeCommand","likeNavigationEndpoint")
    val expected = if (remove) "INDIFFERENT" else "LIKE"
    val command = fields.mapNotNull { button.field(it)?.actionEndpoint("likeEndpoint") }
        .filter { it.opt("status") == expected }.singleOrNull() ?: return null
    if (command.field("target")?.opt("videoId") != videoId) return null
    val payload = JSONObject().put("target",JSONObject().put("videoId",videoId))
    if (!command.copyParam("likeParams",payload) || remove && !command.copyParam("removeLikeParams",payload)) return null
    return AccountButton(if (remove) AccountAction.REMOVE_LIKE else AccountAction.LIKE,videoId,payload)
}

internal const val PLAYLIST_CHOOSER = "playlist/get_add_to_playlist"

private fun JSONObject.usableControl() =
    (!has("enabled") || opt("enabled") == true) && (!has("isDisabled") || opt("isDisabled") == false)

// Only the built-in Watch Later list. Never forward a playlist, batch or command
// supplied by a response. Reconstruct one operation against the original video.
private fun laterCommand(endpoint: JSONObject?, id: String, remove: Boolean): AccountButton? {
    val edit = endpoint?.actionEndpoint("playlistEditEndpoint") ?: return null
    if (edit.opt("playlistId") != "WL") return null
    val rows = edit.optJSONArray("actions")?.takeIf { it.length() == 1 } ?: return null
    val row = rows.optJSONObject(0) ?: return null
    val name = if (remove) "ACTION_REMOVE_VIDEO_BY_VIDEO_ID" else "ACTION_ADD_VIDEO"
    val field = if (remove) "removedVideoId" else "addedVideoId"
    if (row.opt("action") != name || row.opt(field) != id || row.has("setVideoId") ||
        row.has(if (remove) "addedVideoId" else "removedVideoId")) return null
    val action = JSONObject().put("action",name).put(field,id)
    val payload = JSONObject().put("playlistId","WL").put("actions",JSONArray().put(action))
    if (!edit.copyParam("params",payload)) return null
    return AccountButton(if(remove) AccountAction.REMOVE_LATER else AccountAction.ADD_LATER,id,payload)
}

internal fun watchLaterOption(response: JSONObject, videoId: String): AccountButton? {
    if (!Resource(Kind.VIDEO,videoId).valid || response.unavailable()) return null
    val option = response.entriesOf("contents").flatMap {
        it.field("addToPlaylistRenderer").entriesOf("playlists")
    }.mapNotNull { it.field("playlistAddToOptionRenderer") }
        .singleOrNull { it.opt("playlistId") == "WL" } ?: return null
    if (!option.usableControl() || option.has("videoId") && option.opt("videoId") != videoId) return null
    val remove = when (option.opt("containsSelectedVideos")) {
        "ALL", "CONTAINS_SELECTED_VIDEOS_ALL" -> true
        "NONE", "CONTAINS_SELECTED_VIDEOS_NONE" -> false
        else -> return null
    }
    val field = if (remove) "removeFromPlaylistServiceEndpoint" else "addToPlaylistServiceEndpoint"
    return laterCommand(option.field(field),videoId,remove)
}

internal suspend fun watchLaterButton(response: JSONObject, videoId: String, read: DetailsRequest): AccountButton? {
    if (!Resource(Kind.VIDEO,videoId).valid || response.unavailable()) return null
    if (response.has("currentVideoEndpoint") &&
        response.field("currentVideoEndpoint","watchEndpoint")?.opt("videoId") != videoId) return null
    val controls = response.field("transportControls","transportControlsRenderer")
        .entriesOf("buttons").map { it.field("button") ?: it }
    val toggles = controls.mapNotNull { it.field("toggleButtonRenderer") }.filter { button ->
        listOf("defaultServiceEndpoint","toggledServiceEndpoint").any {
            button.field(it)?.actionEndpoint("playlistEditEndpoint")?.opt("playlistId") == "WL"
        }
    }
    if (toggles.isNotEmpty()) {
        val toggle = toggles.singleOrNull()?.takeIf { it.usableControl() } ?: return null
        val remove = toggle.opt("isToggled") as? Boolean ?: return null
        return laterCommand(toggle.field(if(remove) "toggledServiceEndpoint" else "defaultServiceEndpoint"),videoId,remove)
    }
    // On TV, the bookmark opens a chooser rather than toggling one playlist.
    // Even reading that chooser requires an explicit command for this video.
    val overlay = controls.mapNotNull { it.field("buttonRenderer")?.takeIf { button -> button.usableControl() }
        ?.field("command")?.actionEndpoint("openClientOverlayAction") }
        .singleOrNull { it.opt("type") == "CLIENT_OVERLAY_TYPE_ADD_TO_PLAYLIST" } ?: return null
    if (overlay.opt("context") != videoId) return null
    val body = JSONObject().put("videoIds",JSONArray().put(videoId)).put("excludeWatchLater",false)
    return watchLaterOption(read(PLAYLIST_CHOOSER,body),videoId)
}
