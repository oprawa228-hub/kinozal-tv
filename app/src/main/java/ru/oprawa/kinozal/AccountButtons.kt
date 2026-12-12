package ru.oprawa.kinozal

import org.json.JSONArray
import org.json.JSONObject

internal enum class AccountAction { SUBSCRIBE, UNSUBSCRIBE, LIKE, REMOVE_LIKE }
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

private fun JSONObject.unavailable(): Boolean {
    val context = field("responseContext","mainAppWebResponseContext")
    return has("error") || (context?.has("loggedOut") == true && context.opt("loggedOut") != false) ||
        entriesOf("alerts").any { it.field("alertRenderer")?.opt("type") == "ERROR" }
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
        "header","channelHeaderRenderer") ?: response.field("header","channelHeaderRenderer") ?: return null
    if (header.has("channelId") && header.opt("channelId") != channelId) return null
    val button = header.entriesOf("buttons").mapNotNull { it.field("subscribeButtonRenderer")
        ?: it.field("button","subscribeButtonRenderer") }.singleOrNull() ?: return null
    if (button.opt("channelId") != channelId || button.opt("enabled") != true ||
        button.has("isDisabled") && button.opt("isDisabled") != false) return null
    val subscribed = button.opt("subscribed") as? Boolean ?: return null
    val name = if (subscribed) "unsubscribeEndpoint" else "subscribeEndpoint"
    val command = button.entriesOf("serviceEndpoints").mapNotNull { it.actionEndpoint(name) }
        .singleOrNull() ?: return null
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
        .entriesOf("contents").flatMap { it.field("itemSectionRenderer").entriesOf("contents") }
        .mapNotNull { it.field("videoMetadataRenderer") ?: it.field("musicWatchMetadataRenderer") }
    if (metadata.any { it.has("videoId") && it.opt("videoId") != videoId }) return null
    val controls = response.field("transportControls","transportControlsRenderer")
        .entriesOf("buttons").mapNotNull { it.field("button","likeButtonRenderer") }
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
    val fields = if (remove) listOf("removeLikeCommand","likeCommand","likeNavigationEndpoint")
        else listOf("likeCommand","likeNavigationEndpoint")
    val expected = if (remove) "INDIFFERENT" else "LIKE"
    val command = fields.mapNotNull { button.field(it)?.actionEndpoint("likeEndpoint") }
        .filter { it.opt("status") == expected }.singleOrNull() ?: return null
    if (command.field("target")?.opt("videoId") != videoId) return null
    val payload = JSONObject().put("target",JSONObject().put("videoId",videoId))
    if (!command.copyParam("likeParams",payload)) return null
    return AccountButton(if (remove) AccountAction.REMOVE_LIKE else AccountAction.LIKE,videoId,payload)
}
