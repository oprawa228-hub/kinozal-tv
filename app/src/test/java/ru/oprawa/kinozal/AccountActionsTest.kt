package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.oprawa.kinozal.AccountAction.*

class AccountActionsTest {
    private val id = beast.id
    private fun obj(name: String, value: Any) = JSONObject().put(name,value)
    private fun list(name: String, vararg items: JSONObject) = obj(name,JSONArray(items.toList()))
    private fun auth(action: JSONObject) = obj("authDeterminedCommand",obj("authenticatedCommand",action))
    private fun target(video: String = id) = obj("videoId",video)
    private fun controls(vararg renderers: JSONObject) =
        obj("currentVideoEndpoint",obj("watchEndpoint",target()))
            .put("transportControls",obj("transportControlsRenderer",list("buttons",*renderers)))
    private fun chooser(context: String = id, enabled: Boolean = true, type: String = "CLIENT_OVERLAY_TYPE_ADD_TO_PLAYLIST") =
        obj("button",obj("buttonRenderer",obj("isDisabled",!enabled).put("command",
            auth(obj("openClientOverlayAction",obj("type",type).put("context",context))))))
    private fun edit(remove: Boolean, video: String = id, playlist: String = "WL") =
        obj("playlistEditEndpoint",obj("playlistId",playlist).put("trackingParams","unused")
            .put("actions",JSONArray().put(if(remove) obj("action","ACTION_REMOVE_VIDEO_BY_VIDEO_ID")
                .put("removedVideoId",video) else obj("action","ACTION_ADD_VIDEO").put("addedVideoId",video))))
    private fun option(remove: Boolean) = obj("playlistId","WL")
        .put("containsSelectedVideos",if(remove) "ALL" else "NONE")
        .put("addToPlaylistServiceEndpoint",edit(false))
        .put("removeFromPlaylistServiceEndpoint",edit(true))
    private fun options(vararg rows: JSONObject) =
        list("contents",obj("addToPlaylistRenderer",obj("playlists",JSONArray(
            rows.map { obj("playlistAddToOptionRenderer",it) }))))
    private fun like() = obj("likeButtonRenderer",obj("target",target())
        .put("likeStatus","INDIFFERENT").put("likesAllowed",true)
        .put("likeCommand",obj("likeEndpoint",obj("target",target()).put("status","LIKE"))))

    @Test fun chooserIsBoundToOneVideoAndOneBuiltInPlaylist() = runBlocking {
        for (remove in listOf(false,true)) {
            var reads = 0
            val result = watchLaterButton(controls(chooser()),id) { path,body ->
                reads++
                assertEquals("playlist/get_add_to_playlist",path)
                assertEquals("https://www.youtube.com/youtubei/v1/$path",accountTarget(path))
                assertEquals(1,body.getJSONArray("videoIds").length())
                assertEquals(id,body.getJSONArray("videoIds").getString(0))
                assertFalse(body.getBoolean("excludeWatchLater"))
                options(option(remove),option(!remove).put("playlistId","LL"))
            }!!
            assertEquals(1,reads)
            assertEquals(if(remove) REMOVE_LATER else ADD_LATER,result.action)
            assertEquals(id,result.target)
            assertEquals("browse/edit_playlist",result.action.resourcePath)
            assertThrows(IllegalArgumentException::class.java) { accountTarget(result.action.resourcePath) }
            assertEquals("WL",result.payload.getString("playlistId"))
            assertEquals(2,result.payload.length())
            val rows = result.payload.getJSONArray("actions")
            assertEquals(1,rows.length())
            val row = rows.getJSONObject(0)
            assertEquals(id,row.getString(if(remove) "removedVideoId" else "addedVideoId"))
            assertEquals(2,row.length())
        }
    }

    @Test fun wrongOrDisabledCommandCannotEvenReadTheChooser() = runBlocking {
        val invalid = listOf(controls(chooser(nasa.id)),controls(chooser(enabled=false)),
            controls(chooser(type="CLIENT_OVERLAY_TYPE_VIDEO_REPORTING")),controls(chooser(),chooser()),
            controls(chooser()).put("currentVideoEndpoint",obj("watchEndpoint",target(nasa.id))),
            controls(chooser()).put("error",JSONObject()),obj("sidebar",controls(chooser())))
        for (source in invalid) assertNull(watchLaterButton(source,id) { _,_ -> error("unexpected read") })
    }

    @Test fun neverApplyMultipleCommandsOrCommandsForAnotherTarget() {
        val batch = edit(false)
        batch.getJSONObject("playlistEditEndpoint").getJSONArray("actions").put(JSONObject())
        val invalid = listOf(options(option(false),option(true)),
            options(option(false).put("containsSelectedVideos","SOME")),
            options(option(false).put("isDisabled",true)),
            options(option(false).put("addToPlaylistServiceEndpoint",edit(false,playlist="LL"))),
            options(option(false).put("addToPlaylistServiceEndpoint",edit(false,nasa.id))),
            options(option(true).put("removeFromPlaylistServiceEndpoint",edit(false))),
            options(option(false).put("addToPlaylistServiceEndpoint",batch)),
            options(option(false)).put("alerts",JSONArray().put(obj("alertWithButtonRenderer",obj("type","ERROR")))),
            options(option(false)).put("responseContext",obj("mainAppWebResponseContext",obj("loggedOut",true))))
        for (source in invalid) assertNull(watchLaterOption(source,id))
    }

    @Test fun directToggleDoesNotRequireChooser() = runBlocking {
        val button = obj("isToggled",false).put("defaultServiceEndpoint",edit(false))
            .put("toggledServiceEndpoint",edit(true))
        val response = controls(obj("toggleButtonRenderer",button))
        val forbidden: DetailsRequest = { _,_ -> error("unexpected read") }
        assertEquals(ADD_LATER,watchLaterButton(response,id,forbidden)?.action)
        button.put("isToggled",true)
        assertEquals(REMOVE_LATER,watchLaterButton(response,id,forbidden)?.action)
        button.put("toggledServiceEndpoint",edit(true,nasa.id))
        assertNull(watchLaterButton(response,id,forbidden))
    }

    @Test fun checkBackOnSameTargetAndControlBeforeShowingSuccess() = runBlocking {
        val add = watchLaterOption(options(option(false)),id)!!
        val remove = watchLaterOption(options(option(true)),id)!!
        val other = likeButton(controls(like()),id)
        var sends = 0
        suspend fun apply(first: AccountButton?,second: AccountButton?): Boolean {
            var n = 0
            return confirmAction(beast,ADD_LATER,{ if(++n == 1) first else second }) { sends++ }
        }
        assertFalse(apply(other,remove))
        assertFalse(apply(remove,remove))
        assertEquals(0,sends)
        assertFalse(apply(add,other))
        assertFalse(apply(add,add))
        assertTrue(apply(add,remove))
        assertEquals(3,sends)
    }

    @Test fun delayedChannelHeaderIsReadAgainWithoutRepeatingTheWrite() = runBlocking {
        val owner = checkNotNull(nasa.channel())
        val add = AccountButton(SUBSCRIBE,owner.id,JSONObject())
        val remove = AccountButton(UNSUBSCRIBE,owner.id,JSONObject())
        val replies = listOf(add,add,null,remove)
        var reads = 0
        var writes = 0
        assertTrue(confirmAction(owner,SUBSCRIBE,{ replies[reads++] }) {
            assertSame(add,it)
            writes++
        })
        assertEquals(4,reads)
        assertEquals(1,writes)
    }

    @Test fun staleUnsubscribeStopsAfterThreeChecksAndWrongTargetStopsImmediately() = runBlocking {
        val owner = checkNotNull(nasa.channel())
        val remove = AccountButton(UNSUBSCRIBE,owner.id,JSONObject())
        for(reply in listOf(remove, AccountButton(SUBSCRIBE,google.channelId,JSONObject()))) {
            var reads = 0
            var writes = 0
            assertFalse(confirmAction(owner,UNSUBSCRIBE,{ if(++reads == 1) remove else reply }) { writes++ })
            assertEquals(if(reply === remove) 4 else 2,reads)
            assertEquals(1,writes)
        }
    }

    @Test fun leavingWhileWaitingForChannelRefreshCancelsTheNextRead() = runBlocking {
        val owner = checkNotNull(nasa.channel())
        val add = AccountButton(SUBSCRIBE,owner.id,JSONObject())
        var reads = 0
        var writes = 0
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            confirmAction(owner,SUBSCRIBE,{ reads++; add }) { writes++ }
        }
        assertTrue(pending.isActive)
        pending.cancelAndJoin()
        assertEquals(2,reads)
        assertEquals(1,writes)
    }

    @Test fun ratingComesFromTheFirstTvResponseAndNeverSurvivesAChannelSwitch() = runBlocking {
        var version = 1L
        var calls = 0
        val ratings = PlayerRatings()
        val load = ratings.reader(id, { version }) { _,_ ->
            calls++
            if (calls == 1) controls(like()) else JSONObject()
        }
        load(target(),false)
        assertEquals(1,calls)
        assertEquals(LIKE,ratings.rating(id,1L))
        load(obj("continuation","opaque"),false)
        load(target(),true)
        assertEquals(LIKE,ratings.rating(id,1L))
        assertNull(ratings.rating(nasa.id,1L))
        val stale = ratings.reader(id, { version }) { _,_ -> version++; controls(like()) }
        assertTrue(runCatching { stale(target(),false) }.exceptionOrNull() is CancellationException)
        assertNull(ratings.rating(id,version))
    }

    @Test fun alternateChannelHeaderUsesVerifiedEndpointAndExactOwner() {
        val channel = nasa.channelId
        val button = obj("enabled",true).put("channelId",channel).put("subscribed",false)
            .put("serviceEndpoint",obj("subscribeEndpoint",obj("channelIds",JSONArray().put(channel))))
        val header = obj("channelId",channel).put("subscribeButton",obj("subscribeButtonRenderer",button))
        val response = obj("header",obj("c4TabbedHeaderRenderer",header))
        assertEquals(SUBSCRIBE,subscriptionButton(response,channel)?.action)
        button.put("channelId",google.channelId)
        assertNull(subscriptionButton(response,channel))
    }
}
