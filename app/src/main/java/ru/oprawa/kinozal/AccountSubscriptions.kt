package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.IOException

// Bind an opaque continuation to the format that returned it. Cursors stay in memory.
private suspend fun subscriptionsVia(
    feed: AccountFeed, cursor: String?, web: Boolean,
    send: suspend (String,JSONObject,Boolean) -> JSONObject
): AccountPage {
    val result = accountBrowse(feed,cursor) { body -> send("browse",body,web) }
    return result.copy(next = result.next?.let { (if(web) "w/" else "t/") + it })
}

internal suspend fun subscriptionPage(
    feed: AccountFeed, next: String?,
    send: suspend (String,JSONObject,Boolean) -> JSONObject
): AccountPage {
    require(feed == AccountFeed.SUBSCRIPTIONS || feed == AccountFeed.CHANNELS)
    if(next != null) {
        require(next.startsWith("t/") || next.startsWith("w/"))
        return subscriptionsVia(feed,next.drop(2),next.startsWith("w/"),send)
    }
    var empty: AccountPage? = null
    var failure: Exception? = null
    // TV devices can serve the channel selector inside the subscriptions feed instead
    // of exposing a separate channel directory. WEB has a separate FEchannels view.
    val webFirst = feed == AccountFeed.CHANNELS
    for(web in listOf(webFirst,!webFirst)) {
        currentCoroutineContext().ensureActive()
        try {
            var result = subscriptionsVia(feed,null,web,send)
            val visited = hashSetOf<String>()
            while(result.items.isEmpty() && visited.size < 3) {
                val more = result.next ?: break
                if(!visited.add(more)) break
                currentCoroutineContext().ensureActive()
                result = subscriptionsVia(feed,more.drop(2),web,send)
            }
            if(result.items.isNotEmpty()) return result
            if(result.next == null) empty = result
        } catch(e: CancellationException) { throw e }
        catch(e: LoginFailure) { throw e }
        catch(e: Exception) { if(!web || failure == null) failure = e }
    }
    if(feed == AccountFeed.CHANNELS) {
        currentCoroutineContext().ensureActive()
        try {
            val menu = send("browse",JSONObject().put("browseId","FEsubscriptions"),false)
            val channels = extractSubscriptionChannels(menu)
            if(channels.isNotEmpty()) return AccountPage(channels)
        } catch(e: CancellationException) { throw e }
        catch(e: LoginFailure) { throw e }
        catch(e: Exception) { if(failure == null) failure = e }
        try {
            val channels = guideSubscriptions(send("guide",JSONObject(),true))
            if(channels.isNotEmpty()) return AccountPage(channels)
        } catch(e: CancellationException) { throw e }
        catch(e: LoginFailure) { throw e }
        catch(e: Exception) { if(failure == null) failure = e }
    }
    return empty ?: throw (failure ?: IOException())
}

// In the web sidebar, accept only the dedicated subscriptions section. In particular,
// general navigation entries and the "Explore" section do not imply a subscription.
internal fun guideSubscriptions(root: JSONObject): List<Film> {
    val result = linkedMapOf<String,Film>()
    if(root.has("error") || root.optJSONObject("responseContext")
            ?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut")==true) return emptyList()
    fun readList(section: JSONObject, depth: Int) {
        if(depth > 2) return
        val entries = section.optJSONArray("items") ?: section.optJSONArray("expandableItems") ?: return
        for(i in 0 until minOf(entries.length(),2000)) {
            val entry = entries.optJSONObject(i) ?: continue
            entry.optJSONObject("guideCollapsibleEntryRenderer")?.let { readList(it,depth+1) }
            entry.optJSONObject("guideCollapsibleSectionEntryRenderer")?.let { readList(it,depth+1) }
            val row = entry.optJSONObject("guideEntryRenderer") ?: continue
            val id = row.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                ?: continue
            if(!Resource(Kind.CHANNEL,id).valid) continue
            val title = row.optJSONObject("formattedTitle") ?: row.optJSONObject("title")
            val name = (row.opt("formattedTitle") as? String).orEmpty().ifBlank {
                title?.optString("simpleText").orEmpty().ifBlank {
                    title?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
                }
            }.trim().take(200)
            if(name.isBlank()) continue
            val images = row.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val avatar = images?.optJSONObject(images.length()-1)?.optString("url").orEmpty()
            result.putIfAbsent(id,Film(id,name,name,kind=Kind.CHANNEL,channelId=id,thumb=posterRequest(Film(id,name,name,kind=Kind.CHANNEL,thumb=avatar))?.primary.orEmpty()))
        }
    }
    val sections = root.optJSONArray("items") ?: return emptyList()
    for(i in 0 until minOf(100,sections.length())) sections.optJSONObject(i)
        ?.optJSONObject("guideSubscriptionsSectionRenderer")?.let { readList(it,0) }
    return result.values.toList()
}
