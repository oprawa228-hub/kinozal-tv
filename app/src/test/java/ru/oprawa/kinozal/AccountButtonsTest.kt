package ru.oprawa.kinozal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountButtonsTest {
    private val channel = nasa.channelId
    private val video = beast.id
    private fun obj(name: String, value: Any) = JSONObject().put(name,value)
    private fun list(name: String, vararg items: JSONObject) = obj(name,JSONArray(items.toList()))
    private fun auth(action: JSONObject) = obj("authDeterminedCommand",obj("authenticatedCommand",action)
        .put("unauthenticatedCommand",obj("authRequiredCommand",JSONObject())))
    private fun logout() = obj("mainAppWebResponseContext",obj("loggedOut",true))
    private fun target(id: String) = obj("videoId",id)
    private fun channels(id: String) = obj("channelIds",JSONArray().put(id))
    private fun subscription(active: Boolean, id: String = channel): JSONObject {
        val add = channels(id).put("params","Z29vZA%3D%3D").put("other","unused")
        val remove = channels(id).put("params","ZGVs")
        return list("serviceEndpoints",auth(obj("subscribeEndpoint",add)),obj("unsubscribeEndpoint",remove))
            .put("enabled",true).put("subscribed",active).put("channelId",channel)
    }
    private fun header(button: JSONObject): JSONObject {
        val buttons = list("buttons",obj("otherButton",JSONObject()),obj("subscribeButtonRenderer",button))
        val surface = obj("header",obj("channelHeaderRenderer",buttons))
        return obj("contents",obj("tvBrowseRenderer",obj("content",obj("tvSurfaceContentRenderer",surface))))
    }
    private fun rating(status: String = "INDIFFERENT", desired: String = "LIKE", id: String = video): JSONObject {
        val endpoint = obj("target",target(id).put("other","ignored")).put("status",desired)
            .put("likeParams","aA%3D%3D").put("trackingParams","unused")
        return obj("target",target(video)).put("likeStatus",status).put("likesAllowed",true)
            .put("likeCommand",auth(obj("likeEndpoint",endpoint)))
            .put("dislikeNavigationEndpoint",obj("likeEndpoint",endpoint))
    }
    private fun controls(button: JSONObject): JSONObject {
        val buttons = list("buttons",obj("button",obj("likeButtonRenderer",button)))
        return obj("currentVideoEndpoint",obj("watchEndpoint",target(video)))
            .put("transportControls",obj("transportControlsRenderer",buttons))
    }

    @Test fun tvHeaderOffersOnlyTheActionMatchingItsState() {
        for (active in listOf(false,true)) {
            val parsed = subscriptionButton(header(subscription(active)),channel)!!
            assertEquals(if (active) AccountAction.UNSUBSCRIBE else AccountAction.SUBSCRIBE,parsed.action)
            assertEquals(channel,parsed.target)
            assertEquals(2,parsed.payload.length())
            assertEquals(1,parsed.payload.getJSONArray("channelIds").length())
            assertEquals(channel,parsed.payload.getJSONArray("channelIds").getString(0))
            assertEquals(if (active) "ZGVs" else "Z29vZA%3D%3D",parsed.payload.getString("params"))
        }
    }

    @Test fun rejectAmbiguousSubscriptionAndMismatchedChannel() {
        val batch = channels(channel)
        batch.getJSONArray("channelIds").put(google.channelId)
        val command = obj("subscribeEndpoint",channels(channel))
        val ambiguous = listOf(
            subscription(false,google.channelId),
            subscription(false).put("channelId",google.channelId),
            subscription(false).put("enabled",false),
            subscription(false).put("subscribed","false"),
            subscription(false).put("serviceEndpoints",JSONArray().put(obj("subscribeEndpoint",batch))),
            subscription(false).put("serviceEndpoints",JSONArray().put(command).put(command)),
            subscription(false).put("serviceEndpoints",JSONArray().put(obj("authDeterminedCommand",
                obj("unauthenticatedCommand",command)))),
            subscription(true).put("serviceEndpoints",JSONArray().put(command))
        )
        for (button in ambiguous) assertNull(subscriptionButton(header(button),channel))
        assertNull(subscriptionButton(header(subscription(false)).put("responseContext",logout()),channel))
        assertNull(subscriptionButton(obj("recommendations",header(subscription(false))),channel))
        assertNull(subscriptionButton(header(subscription(false)),"invalid"))
    }

    @Test fun likeAndRemoveLikeUseCurrentTransportControlAndCanonicalTarget() {
        for (status in listOf("INDIFFERENT","LIKE","DISLIKE")) {
            val active = status == "LIKE"
            val parsed = likeButton(controls(rating(status,if (active) "INDIFFERENT" else "LIKE")),video)!!
            assertEquals(if(active) AccountAction.REMOVE_LIKE else AccountAction.LIKE,parsed.action)
            assertEquals(video,parsed.target)
            assertEquals(2,parsed.payload.length())
            assertEquals(1,parsed.payload.getJSONObject("target").length())
            assertEquals(video,parsed.payload.getJSONObject("target").getString("videoId"))
            assertEquals("aA%3D%3D",parsed.payload.getString("likeParams"))
        }
    }

    @Test fun rejectOtherVideosInactiveButtonsAndUnsupportedCommands() {
        val invalid = listOf(
            rating(id=google.id),
            rating().put("target",target(google.id)),
            rating().put("likesAllowed",false),
            rating().put("isDisabled",true),
            rating().put("likeCommand",JSONObject()),
            rating(status="UNKNOWN"),
            rating(desired="DISLIKE"),
            rating(status="LIKE",desired="LIKE")
        )
        for (button in invalid) assertNull(likeButton(controls(button),video))
        assertNull(likeButton(controls(rating()).put("currentVideoEndpoint",obj("watchEndpoint",target(lofi.id))),video))
        assertNull(likeButton(controls(rating()).put("responseContext",logout()),video))
        assertNull(likeButton(controls(rating()).put("error",JSONObject()),video))
        assertNull(likeButton(obj("engagementPanels",controls(rating())),video))
    }

    @Test fun optionalParamsAreBoundedOpaqueStringsAndDoNotCreateCommands() {
        val add = channels(channel)
        val button = subscription(false).put("serviceEndpoints",JSONArray().put(obj("subscribeEndpoint",add)))
        val like = rating()
        val command = like.getJSONObject("likeCommand").getJSONObject("authDeterminedCommand")
            .getJSONObject("authenticatedCommand").getJSONObject("likeEndpoint")
        command.remove("likeParams")
        assertEquals(1,subscriptionButton(header(button),channel)!!.payload.length())
        assertEquals(1,likeButton(controls(like),video)!!.payload.length())
        for (bad in listOf("","a b","a%0Ab","https://example.org","a".repeat(4097),JSONObject(),42)) {
            add.put("params",bad)
            command.put("likeParams",bad)
            assertNull(subscriptionButton(header(button),channel))
            assertNull(likeButton(controls(like),video))
        }
    }
}
