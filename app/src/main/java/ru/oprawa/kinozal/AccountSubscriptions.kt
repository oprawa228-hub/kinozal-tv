package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Owned by one TvAccount. Only the local, session-scoped handle ever reaches a Film. */
internal class SubscriptionTabs {
    private var session = UUID.randomUUID()
    private var refresh = 0L
    private var tokens = emptyMap<String,String>()
    private var pending: CompletableDeferred<JSONObject?>? = null

    @Synchronized fun clear() {
        session = UUID.randomUUID()
        refresh++
        tokens = emptyMap()
        pending?.cancel()
        pending = null
    }

    @Synchronized internal fun beginDirectory() = ++refresh
    @Synchronized internal fun generation(): UUID = session
    @Synchronized internal fun ensureCurrent(scope: UUID) {
        if(session != scope) throw CancellationException()
    }

    // Both sides of the subscriptions screen can ask for the same TV page at once.
    // Join only an in-flight call. Never cache the whole account response.
    internal suspend fun initial(send: suspend () -> JSONObject): JSONObject {
        val scope = generation()
        while(true) {
            currentCoroutineContext().ensureActive()
            val own = CompletableDeferred<JSONObject?>()
            val job = synchronized(this) {
                if(scope != session) throw CancellationException()
                pending ?: own.also { pending = it }
            }
            if(job !== own) {
                val value = job.await() ?: continue
                ensureCurrent(scope)
                return value
            }
            try {
                val response = send()
                currentCoroutineContext().ensureActive()
                ensureCurrent(scope)
                job.complete(response)
                return response
            } catch(e: CancellationException) {
                synchronized(this) { if(pending === job) pending = null }
                job.complete(null)
                throw e
            } catch(e: Throwable) {
                job.completeExceptionally(e)
                throw e
            } finally {
                synchronized(this) { if(pending === job) pending = null }
            }
        }
    }

    internal suspend fun directory(response: JSONObject, ticket: Long): List<Film> {
        val scope = generation()
        val staged = linkedMapOf<String,String>()
        val occurrences = mutableMapOf<String,Int>()
        val byToken = mutableMapOf<String,Film>()
        val entries = extractSubscriptionChannels(response) { title, image, token ->
            byToken.getOrPut(token) {
                // Same menu item retains focus when its opaque reload command rotates.
                val identity = "$scope\u0000$title\u0000" + image.substringBefore('?').substringBefore('=')
                val index = occurrences[identity] ?: 0
                occurrences[identity] = index + 1
                val id = "tvtab:" + UUID.nameUUIDFromBytes("$identity\u0000$index".toByteArray(Charsets.UTF_8))
                staged[id] = token
                Film(id,title,title,kind = Kind.CHANNEL,thumb = image)
            }
        }
        synchronized(this) {
            if(session != scope || refresh != ticket) throw CancellationException()
            if(entries.isNotEmpty()) tokens = staged
        }
        return entries
    }

    suspend fun open(owner: Film, next: String?, send: suspend (JSONObject) -> JSONObject): AccountPage {
        require(owner.kind == Kind.CHANNEL && owner.id.startsWith("tvtab:"))
        val (scope,initial) = synchronized(this) { session to (tokens[owner.id] ?: throw IOException()) }
        return firstAvailable(next ?: initial) { cursor ->
            ensureCurrent(scope)
            val page = accountBrowse(AccountFeed.SUBSCRIPTIONS,cursor,send)
            ensureCurrent(scope)
            page
        }
    }
}

private suspend fun firstAvailable(start: String?, load: suspend (String?) -> AccountPage): AccountPage {
    var cursor = start
    val visited = hashSetOf<String?>()
    repeat(4) {
        currentCoroutineContext().ensureActive()
        if(!visited.add(cursor)) throw IOException("Повтор страницы подписок")
        val result = load(cursor)
        if(result.items.isNotEmpty() || result.next == null) return result
        cursor = result.next
    }
    throw IOException("Не удалось открыть список подписок")
}

// Bind an opaque continuation to the format that returned it. Cursors stay in memory.
private suspend fun subscriptionsVia(
    feed: AccountFeed, cursor: String?, web: Boolean, tabs: SubscriptionTabs?,
    send: suspend (String,JSONObject,Boolean) -> JSONObject
): AccountPage {
    val result = firstAvailable(cursor) { key ->
        accountBrowse(feed,key) { body ->
            if(tabs != null && !web && feed == AccountFeed.SUBSCRIPTIONS && key == null)
                tabs.initial { send("browse",body,false) }
            else send("browse",body,web)
        }
    }
    return result.copy(next = result.next?.let { (if(web) "w/" else "t/") + it })
}

internal suspend fun subscriptionPage(
    feed: AccountFeed, next: String?,
    send: suspend (String,JSONObject,Boolean) -> JSONObject
): AccountPage = subscriptionPage(feed,next,null,send)

internal suspend fun subscriptionPage(
    feed: AccountFeed, next: String?, tabs: SubscriptionTabs?,
    send: suspend (String,JSONObject,Boolean) -> JSONObject
): AccountPage {
    val generation = tabs?.generation()
    fun checkSession() {
        if(tabs != null && generation != null) tabs.ensureCurrent(generation)
    }
    val page = loadSubscriptions(feed,next,tabs) { path,body,web ->
        checkSession()
        try { send(path,body,web) } finally { checkSession() }
    }
    checkSession()
    return page
}

private suspend fun loadSubscriptions(
    feed: AccountFeed, next: String?, tabs: SubscriptionTabs?,
    send: suspend (String,JSONObject,Boolean) -> JSONObject
): AccountPage {
    require(feed == AccountFeed.SUBSCRIPTIONS || feed == AccountFeed.CHANNELS)
    if(next != null) {
        require(next.startsWith("t/") || next.startsWith("w/"))
        return subscriptionsVia(feed,next.drop(2),next.startsWith("w/"),tabs,send)
    }
    var empty: AccountPage? = null
    var failure: Exception? = null
    // TV returns the subscribed channels beside the actual videos. Without a per-account
    // store only the addressable directory entries can be used, never a reload-only tab.
    suspend fun menu(): AccountPage? {
        val ticket = tabs?.beginDirectory()
        val query = JSONObject().put("browseId","FEsubscriptions")
        val result = tabs?.initial { send("browse",query,false) } ?: send("browse",query,false)
        val entries = if(tabs != null && ticket != null) tabs.directory(result,ticket)
            else extractSubscriptionChannels(result)
        return if(entries.isNotEmpty()) AccountPage(entries) else null
    }
    if(feed == AccountFeed.CHANNELS && tabs != null) {
        try { menu()?.let { return it } }
        catch(e: CancellationException) { throw e }
        catch(e: LoginFailure) { throw e }
        catch(e: Exception) { failure = e }
    }
    val webFirst = feed == AccountFeed.CHANNELS
    for(web in listOf(webFirst,!webFirst)) {
        currentCoroutineContext().ensureActive()
        try {
            val result = subscriptionsVia(feed,null,web,tabs,send)
            if(result.items.isNotEmpty()) return result
            if(result.next == null) empty = result
        } catch(e: CancellationException) { throw e }
        catch(e: LoginFailure) { throw e }
        catch(e: Exception) { if(!web || failure == null) failure = e }
    }
    if(feed == AccountFeed.CHANNELS) {
        currentCoroutineContext().ensureActive()
        try {
            if(tabs == null) menu()?.let { return it }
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
