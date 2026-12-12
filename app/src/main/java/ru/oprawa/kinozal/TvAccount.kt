package ru.oprawa.kinozal

import android.content.Context
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.evaluate
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

private const val TV_AGENT = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
internal val LocalTvAccount = androidx.compose.runtime.staticCompositionLocalOf<TvAccount> { error("Missing account") }
private const val ROOT = "https://www.youtube.com/youtubei/v1/"
private val accountReads = setOf("browse", "account/accounts_list", "account/account_menu", "guide", PLAYLIST_CHOOSER)
internal fun accountTarget(path: String): String {
    require(path in accountReads)
    return ROOT + path
}
private const val PUBLIC_CHANNEL = ROOT + "browse"
private const val ACCOUNT_SEARCH = ROOT + "search"
private const val HISTORY_PLAYER = ROOT + "player?fields=videoDetails(videoId,lengthSeconds),playbackTracking,playabilityStatus.status,responseContext.mainAppWebResponseContext.loggedOut"
private const val NEXT = ROOT + "next"
private const val BYLINE = NEXT + "?fields=contents.singleColumnWatchNextResults.results.results.contents.itemSectionRenderer.contents.videoMetadataRenderer(owner.videoOwnerRenderer(thumbnail,title,navigationEndpoint.browseEndpoint.browseId),dateText,title,videoId)"
internal const val WEB_VERSION = "2.20260623.01.00"
internal const val TV_VERSION = "7.20260311.12.00"
private const val DEVICE = "/o/oauth2/device/code"
private const val TOKEN = "/o/oauth2/token"

private fun trustedUrl(value: String): URI? {
    if (value.length > 4096) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    return uri.takeIf { it.scheme == "https" && it.rawUserInfo == null &&
        it.port == -1 && it.rawFragment == null && it.normalize() == it && it.rawPath == it.path }
}

internal fun tvLoginAddress(value: String, post: Boolean): Boolean {
    val uri = trustedUrl(value) ?: return false
    if (uri.host != "www.youtube.com") return false
    val path = uri.path
    return if (post) uri.rawQuery == null && (path == DEVICE || path == TOKEN)
        else path == "/tv" || path.startsWith("/tv/") || path.startsWith("/s/")
}

internal fun checkedCode(data: JSONObject, now: Long): TvCode {
    val address = data.optString("address")
    val code = data.optString("code")
    val uri = trustedUrl(address)
    val seconds = data.optLong("seconds")
    val allowed = when (uri?.host) {
        "google.com", "www.google.com", "accounts.google.com" -> uri.path in listOf("/device", "/device/","/o/oauth2/device/usercode")
        "youtube.com", "www.youtube.com" -> uri.path in listOf("/activate","/tv/activate")
        "yt.be" -> uri.path == "/activate"
        else -> false
    }
    if (!allowed || uri?.rawQuery != null || seconds !in 15..3600 || !code.matches(Regex("[A-Za-z0-9 -]{4,32}"))) {
        throw LoginFailure(LoginIssue.UNAVAILABLE)
    }
    return TvCode(address,code,now + seconds * 1000)
}

/** The OAuth bridge and the authenticated API never follow redirects, forward cookies or log bodies. */
private fun exchange(target: String, json: String, bearer: String? = null, web: Boolean = false, page: String? = null,
                     tvConfig: TvPlaybackConfig? = null, visitor: String? = null): String {
    if(tvConfig != null || visitor != null) check(bearer != null && web == tvConfig?.web &&
        (!web || visitor == null) && (target == HISTORY_PLAYER || isHistoryTarget(target)))
    val publicVideo = bearer == null && (target == NEXT || target == BYLINE || target == PUBLIC_CHANNEL)
    if (bearer == null) check(publicVideo || tvLoginAddress(target,json.isNotEmpty()) ||
        (web && target == "https://www.youtube.com/" && json.isEmpty()))
    else if(json.isEmpty()) check(isHistoryTarget(target))
    else check(target == HISTORY_PLAYER || target == NEXT || target == ACCOUNT_SEARCH ||
        accountReads.any { target == ROOT + it } || AccountAction.entries.any { target == ROOT + it.resourcePath })
    if(page != null) check(bearer != null && validAccountPageId(page))
    val url = URI(target).toURL()
    val connection = url.openConnection() as HttpsURLConnection
    try {
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 9000
        connection.readTimeout = 14000
        connection.setRequestProperty("User-Agent",if (tvConfig?.version == HISTORY_TV_VERSION) HISTORY_TV_AGENT else if (web) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/133.0.0.0 Safari/537.36" else TV_AGENT)
        connection.setRequestProperty("Accept-Language", if(bearer == null && !publicVideo) "en-US" else "ru-RU,ru;q=0.9")
        connection.setRequestProperty("Referer", if (web) "https://www.youtube.com/" else "https://www.youtube.com/tv")
        if(bearer != null) connection.setRequestProperty("Authorization","Bearer $bearer")
        if(page != null) connection.setRequestProperty("X-Goog-PageId",page)
        if(visitor != null) connection.setRequestProperty("X-Goog-Visitor-Id",visitor)
        if(bearer != null || publicVideo) {
            connection.setRequestProperty("X-YouTube-Client-Name",if(web) "1" else "7")
            connection.setRequestProperty("X-YouTube-Client-Version",tvConfig?.version ?: if(web) WEB_VERSION else TV_VERSION)
            connection.setRequestProperty("Origin","https://www.youtube.com")
        }
        if(json.isNotEmpty()) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type","application/json")
            val payload = json.toByteArray()
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
        }
        val status = connection.responseCode
        if(BuildConfig.DEBUG && bearer==null && !publicVideo) report("Activation method=${if(json.isEmpty()) "GET" else "POST"} status=$status")
        if(status in 300..399 || status !in 100..599) throw IOException()
        val limit = if(json.isNotEmpty() && bearer == null && target != NEXT && target != PUBLIC_CHANNEL) 65536 else 12 * 1024 * 1024
        val input = if(status >= 400) connection.errorStream else connection.inputStream
        val out = ByteArrayOutputStream()
        input?.use {
            val chunk = ByteArray(16384)
            while(true) {
                if(Thread.currentThread().isInterrupted) throw InterruptedException()
                val n = it.read(chunk)
                if(n < 0) break
                if(out.size() + n > limit) throw IOException()
                out.write(chunk,0,n)
            }
        }
        return status.toString() + out.toString("UTF-8")
    } finally { connection.disconnect() }
}

internal suspend fun featuredPlaylist(id: String): Film? = runInterruptible(Dispatchers.IO) {
    require(Resource(Kind.CHANNEL,id).valid)
    val raw = exchange(PUBLIC_CHANNEL,accountBody(JSONObject().put("browseId",id)).toString())
    if(raw.startsWith("200")) JSONObject(raw.substring(3)) else null
}?.let { data ->
    withContext(Dispatchers.Default) {
        accountBrowse(AccountFeed.PLAYLISTS,null) { data }.items.firstOrNull {
            it.kind == Kind.PLAYLIST && it.thumb.isNotBlank() && it.id.startsWith("PL")
        }
    }
}

internal suspend fun publicVideoData(id: String, byline: Boolean): JSONObject = runInterruptible(Dispatchers.IO) {
    require(Resource(Kind.VIDEO,id).valid)
    val raw = exchange(if(byline) BYLINE else NEXT,accountBody(JSONObject().put("videoId",id)).toString())
    if(!raw.startsWith("200")) throw IOException()
    JSONObject(raw.substring(3)).getJSONObject("contents").getJSONObject("singleColumnWatchNextResults")
}

// Dedicated read path: a caller cannot supply a URL or an account-changing action.
internal fun nextQuery(query: JSONObject): JSONObject {
    val video = query.opt("videoId") as? String
    val token = query.opt("continuation") as? String
    require(video != null || token != null)
    val result = JSONObject()
    if(video != null) {
        require(Resource(Kind.VIDEO,video).valid)
        result.put("videoId",video)
    }
    if(token != null) {
        require(token.length in 1..65536 && token.none { it.isWhitespace() || it.isISOControl() })
        result.put("continuation",token)
    }
    return result
}

internal suspend fun publicNext(query: JSONObject): JSONObject = runInterruptible(Dispatchers.IO) {
    val raw = exchange(NEXT,accountBody(nextQuery(query)).toString())
    if(!raw.startsWith("200")) throw IOException()
    JSONObject(raw.substring(3))
}

internal fun accountBody(body: JSONObject, web: Boolean = false): JSONObject {
    val client = JSONObject().put("hl","ru").put("gl","RU")
    if(web) client.put("clientName","WEB").put("clientVersion",WEB_VERSION).put("platform","DESKTOP")
    else client.put("clientName","TVHTML5").put("clientVersion",TV_VERSION).put("clientScreen","WATCH").put("platform","TV")
    if(web && body.optString("browseId")=="FEsubscriptions")
        body.put("subscriptionSettingsState","MY_SUBS_SETTINGS_STATE_LAYOUT_FORMAT_LIST")
    return body.put("context",JSONObject().put("client",client))
}

// Keep the P4/P5 refresh-only record readable. The delimiter is forbidden in OAuth tokens.
internal class SavedSession(val refresh: String, val page: String? = null) {
    init {
        require(refresh.length in 12..8192 && refresh.all { it.code in 33..126 })
        require(page == null || validAccountPageId(page))
    }
    fun encode(): String = if(page == null) refresh else "KZ2 $page $refresh"
    companion object {
        fun decode(record: String): SavedSession {
            if(!record.startsWith("KZ2 ")) return SavedSession(record)
            val fields = record.split(' ',limit=3)
            require(fields.size == 3)
            return SavedSession(fields[2],fields[1])
        }
    }
}

private class SessionAccess(val token: String, val until: Long, val page: String? = null)
private fun JSONObject.validToken(name: String): String = optString(name)
    .takeIf { it.length in 12..8192 && it.all { c -> c.code in 33..126 } }
    ?: throw LoginFailure(LoginIssue.UNAVAILABLE)

private fun JSONObject.access(page: String? = null): SessionAccess {
    val expiry = optLong("until")
    if(expiry < System.currentTimeMillis() + 30000) throw LoginFailure(LoginIssue.UNAVAILABLE)
    return SessionAccess(validToken("access"),expiry,page)
}

private suspend fun <T> storage(block: () -> T): T = withContext(Dispatchers.IO) {
    try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { throw LoginFailure(LoginIssue.STORAGE) }
}

internal class TvAccount(context: Context) {
    private val app = context.applicationContext
    private val vault = SessionVault(app)
    private val lock = channelLifetime.lock
    private var access: SessionAccess? = null
    private val tabs = SubscriptionTabs()
    private val webCheck = Mutex()
    private var matchedVersion = -1L
    private var matchedAt = 0L
    // Publish the commit even when the initiating QR screen was dismissed during the
    // atomic file write. A prior home, consent or queue must never outlive a session.
    val version: kotlinx.coroutines.flow.StateFlow<Long> get() = channelLifetime.version
    private val generation get() = channelLifetime.current
    private var accessRevision = generation
    @Volatile var watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private set
    private val status = kotlinx.coroutines.flow.MutableStateFlow(HistoryState.READY)
    val historyStatus: kotlinx.coroutines.flow.StateFlow<HistoryState> get() = status
    private val configLock = Mutex()
    private val configs = mutableMapOf<Boolean,Pair<Long,TvPlaybackConfig>>()
    @Volatile private var viewer: String? = null
    @Volatile private var latest: Any? = null
    @Volatile private var lastVideo: String? = null
    @Volatile private var historyWorker: Job? = null

    private suspend fun playerConfig(web: Boolean): TvPlaybackConfig = configLock.withLock {
        val existing = configs[web]
        if(existing != null && clockMs()-existing.first in 0 until 6*3600_000L) return existing.second
        val loaded = withTimeoutOrNull(7500) {
            runInterruptible(Dispatchers.IO) {
                fun text(address: String): String {
                    val raw = exchange(address,"",web=web)
                    if(!raw.startsWith("200")) throw IOException()
                    return raw.substring(3)
                }
                try {
                    if(web) webPlaybackConfig(text("https://www.youtube.com/"))
                    else playbackConfig(text("https://www.youtube.com/tv"),::text)
                }
                catch(_: IOException) { null }
            }
        }
        if(loaded != null) configs[web] = clockMs() to loaded
        loaded ?: TvPlaybackConfig(if(web) WEB_VERSION else TV_VERSION)
    }

    @Synchronized fun resetHistory() {
        latest = null
        lastVideo = null
        historyWorker = null
        watchScope.cancel()
        watchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        status.value = HistoryState.READY
    }
    @Synchronized private fun invalidateSession(revision: Long, active: SessionAccess?) {
        viewer = null
        tabs.clear()
        resetHistory()
        access = active
        accessRevision = revision
    }

    private suspend fun changeSession(revision: Long, active: SessionAccess?, write: () -> Unit) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            channelLifetime.replace(revision, forget = {
                // Old releases had two guest slots. Neither may supply consent
                // for a newly selected YouTube identity.
                val changes = mapOf("youtubeHistory" to null, "youtubeSearch" to null)
                profiles.indices.all { slot ->
                    val prefs = app.getSharedPreferences("profile-$slot", Context.MODE_PRIVATE)
                    changes.keys.none { prefs.contains(it) } || savePreferences(prefs,changes)
                }
            }, store = { storage(write) }, invalidate = {
                invalidateSession(revision+1,active)
            })
        }
    }
    fun close() {
        watchScope.cancel()
        tabs.clear()
    }
    val connected get() = vault.hasSession()

    // All JavaScript comes from the signed APK. JS values from the service are only data.
    private suspend fun authorize(refresh: String?, display: (TvCode) -> Unit): JSONObject = withContext(Dispatchers.IO) {
        try {
            QuickJs.create(Dispatchers.IO).use { engine ->
                engine.memoryLimit = 96L * 1024 * 1024
                engine.function("newDeviceId") { _: Array<Any?> -> UUID.randomUUID().toString() }
                engine.function("readSession") { _: Array<Any?> -> refresh.orEmpty() }
                var connectionFailed = false
                engine.function("send") { args: Array<Any?> ->
                    try { exchange(args[0] as String,args[1] as String) }
                    catch (_: IOException) { connectionFailed = true; "503{}" }
                    catch (e: Exception) { if(BuildConfig.DEBUG) report("Activation transport ${e.javaClass.simpleName}"); "400{}" }
                }
                val source = app.assets.open("tv-login.js").bufferedReader().use { it.readText() }
                engine.evaluate<Any?>(source)
                if(BuildConfig.DEBUG) report("Activation module ready")
                suspend fun step(command: String): JSONObject {
                    currentCoroutineContext().ensureActive()
                    connectionFailed = false
                    val raw = engine.evaluate<String>("await $command")
                    if(BuildConfig.DEBUG) report("Activation reply object=${raw.startsWith('{')}")
                    val data = JSONObject(raw)
                    currentCoroutineContext().ensureActive()
                    if(connectionFailed) throw LoginFailure(LoginIssue.NETWORK)
                    if(data.has("issue")) throw LoginFailure(LoginIssue.entries.find {
                        it.name == data.optString("issue")
                    } ?: LoginIssue.UNKNOWN)
                    return data
                }
                if(refresh != null) return@use step("step('refresh')")
                var state = step("step('start')")
                val challenge = checkedCode(state,clockMs())
                withContext(Dispatchers.Main) { display(challenge) }
                do {
                    val delayMs = state.optLong("wait",5000).coerceIn(5000,60000)
                    delay(minOf(delayMs,(challenge.expiresAtMs - clockMs()).coerceAtLeast(0)))
                    if (clockMs() >= challenge.expiresAtMs) throw LoginFailure(LoginIssue.EXPIRED)
                    state = step("step('poll')")
                } while (!state.has("access"))
                state
            }
        } catch(e: CancellationException) { throw e }
        catch(e: LoginFailure) { throw e }
        catch(_: LinkageError) { throw LoginFailure(LoginIssue.UNAVAILABLE) }
        catch(e: Exception) { if(BuildConfig.DEBUG) report("Activation bridge ${e.javaClass.simpleName}"); throw LoginFailure(LoginIssue.UNAVAILABLE) }
    }

    suspend fun login(display: (TvCode) -> Unit) {
        val session = generation
        val result = authorize(null,display)
        val active = result.access()
        val token = result.validToken("refresh")
        // A QR challenge can take minutes. Keep the existing session usable until commit.
        lock.withLock {
            currentCoroutineContext().ensureActive()
            if(generation != session) throw CancellationException()
            changeSession(session,active) { vault.store(token) }
        }
    }

    suspend fun logout() {
        val session = generation
        lock.withLock { changeSession(session,null) { vault.clear() } }
    }

    private suspend fun activeToken(rejected: SessionAccess? = null): SessionAccess = lock.withLock {
        if(accessRevision != generation) invalidateSession(generation,null)
        val current = access
        if(current != null && current !== rejected && current.until > System.currentTimeMillis()+60000) return current
        val saved = storage { vault.read()?.let(SavedSession::decode) } ?: throw LoginFailure(LoginIssue.REVOKED)
        val result = authorize(saved.refresh) {}
        val active = result.access(saved.page)
        if(result.has("refresh") && result.optString("refresh") != saved.refresh) {
            val renewed = SavedSession(result.validToken("refresh"),saved.page)
            storage { vault.store(renewed.encode()) }
        }
        access = active
        active
    }

    internal suspend fun readAccount(path: String, body: JSONObject): JSONObject =
        withContext(Dispatchers.Default) { request(path,body,false) }

    internal suspend fun readWebAccount(path: String, body: JSONObject): JSONObject =
        withContext(Dispatchers.Default) { request(path,body,true) }

    // Only cache successful read-only checks, never authorizations for writes.
    internal suspend fun sameWebChannel(): Boolean {
        val session = generation
        return webCheck.withLock {
            if(session != generation) throw CancellationException()
            if(matchedVersion == session && clockMs()-matchedAt in 0 until 60_000L) return@withLock true
            val matched = sameHistoryChannel(activeToken().page,::readAccount,::readWebAccount)
            if(session != generation) throw CancellationException()
            if(matched) {
                matchedVersion = session
                matchedAt = clockMs()
            }
            matched
        }
    }

    internal suspend fun watchNext(query: JSONObject, web: Boolean): JSONObject =
        withContext(Dispatchers.Default) {
            val session = generation
            if(web && !sameWebChannel())
                throw AccountSignInRequired()
            if(session != generation) throw CancellationException()
            authorizedRead(NEXT,nextQuery(query),web)
        }

    suspend fun button(item: Film, later: Boolean = false): AccountButton? = withContext(Dispatchers.Default) {
        require(item.youtube && Resource(item.kind,item.id).valid)
        val revision = generation
        when(item.kind) {
            Kind.CHANNEL -> subscriptionButton(readAccount("browse",JSONObject().put("browseId",item.id)),item.id)
            Kind.VIDEO -> {
                val next = watchNext(JSONObject().put("videoId",item.id),false)
                if (revision != generation) throw CancellationException()
                if (later) watchLaterButton(next,item.id,::readAccount) else likeButton(next,item.id)
            }
            Kind.PLAYLIST -> null
        }.also { if (revision != generation) throw CancellationException() }
    }

    // Called only after explicit confirmation. Re-read the button, reject a stale
    // action and serialize the one write with changes to the signed-in channel.
    suspend fun changeButton(item: Film, expected: AccountAction, revision: Long): Boolean =
        withContext(Dispatchers.Default) {
            if(generation != revision) throw CancellationException()
            confirmAction(item,expected,{ target ->
                if(generation != revision) throw CancellationException()
                button(target,expected.later)
            }) { fresh ->
                val active = activeToken()
                if(generation != revision) throw CancellationException()
                if(active.page != null && !confirmed(active,AccountProfile(AccountIdentity("","",""),active.page,false)))
                    throw AccountSignInRequired()
                lock.withLock {
                    if(generation != revision || active !== access) throw CancellationException()
                    currentCoroutineContext().ensureActive()
                    val url = ROOT + expected.resourcePath
                    val json = accountBody(fresh.payload).toString()
                    val raw = runInterruptible(Dispatchers.IO) {
                        exchange(url,json,active.token,false,active.page)
                    }
                    if(!raw.startsWith("200")) throw IOException()
                    val data = JSONObject(raw.substring(3))
                    if(data.unavailable() || expected.later && data.has("status") &&
                        data.opt("status") != "STATUS_SUCCEEDED") throw IOException()
                }
            }.also { changed ->
                if(generation != revision) throw CancellationException()
                if(changed && item.kind == Kind.CHANNEL) tabs.clear()
            }
        }

    private suspend fun request(path: String, query: JSONObject, web: Boolean): JSONObject =
        authorizedRead(accountTarget(path),query,web)

    private suspend fun authorizedRead(url: String, query: JSONObject, web: Boolean): JSONObject {
        val session = generation
        val payload = accountBody(query,web).toString()
        var token = activeToken()
        repeat(2) { attempt ->
            if(session != generation) throw CancellationException()
            val raw = runInterruptible(Dispatchers.IO) { exchange(url,payload,token.token,web,token.page) }
            if(session != generation) throw CancellationException()
            val status = raw.take(3).toInt()
            val response = if(status == 200) JSONObject(raw.substring(3)) else null
            val signedOut = response?.optJSONObject("responseContext")
                ?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut",false)==true
            if (response != null && !signedOut) {
                if(!web) visitorForTv(response)?.let { synchronized(this) {
                    if(session == generation) viewer = it
                } }
                return response
            }
            if (status != 401 && !signedOut) throw IOException()
            if (web || signedOut && url !in setOf(ROOT + "browse", NEXT)) throw AccountSignInRequired()
            if(query.optString("browseId")=="FEchannels") throw AccountSignInRequired()
            if (attempt == 0) token = activeToken(token)
        }
        // A single endpoint may reject a perfectly valid TV session. Only an explicit
        // rejection at the token endpoint is grounds for stopping all other sources.
        throw AccountSignInRequired()
    }

    // Only explicit global text/voice submissions after the separate search opt-in.
    // The general account reader cannot issue searches or send arbitrary commands.
    suspend fun search(query: String): List<Film> = withContext(Dispatchers.Default) {
        require(accountSearchAllowed(query,confirmed=true))
        val session = generation
        val active = activeToken()
        if(session != generation) throw CancellationException()
        if(active.page != null && !confirmed(active, AccountProfile(AccountIdentity("","",""),active.page,false)))
            throw AccountSignInRequired()
        val payload = accountBody(JSONObject().put("query",query)).toString()
        // A search can change remote history. Do not retry or cross a channel switch.
        val raw = lock.withLock {
            if(session != generation || active !== access) throw CancellationException()
            runInterruptible(Dispatchers.IO) { exchange(ACCOUNT_SEARCH,payload,active.token,false,active.page) }
        }
        if(session != generation) throw CancellationException()
        if(!raw.startsWith("200")) throw IOException()
        val data = JSONObject(raw.substring(3))
        if(data.unavailable()) throw AccountSignInRequired()
        parseSearchResponse(data)
    }

    private suspend fun confirmed(active: SessionAccess, target: AccountProfile): Boolean {
        val raw = runInterruptible(Dispatchers.IO) {
            exchange(accountTarget("account/accounts_list"),accountBody(accountListBody()).toString(),
                active.token,false,target.pageId)
        }
        if(!raw.startsWith("200")) return false
        val response = JSONObject(raw.substring(3))
        if(response.optJSONObject("responseContext")?.optJSONObject("mainAppWebResponseContext")
                ?.optBoolean("loggedOut") == true) return false
        return parseAccountProfiles(response).confirmsProfile(target)
    }

    suspend fun selectProfile(target: AccountProfile): Boolean = withContext(Dispatchers.Default) {
        val session = generation
        if(target.selected || profiles().none {
            !it.selected && it.pageId == target.pageId && it.identity.handle == target.identity.handle
        }) return@withContext false
        val current = activeToken()
        // The TV transport is authoritative for viewing and history. A WEB menu alone
        // is not proof of the identity used by the TV client.
        if(!confirmed(current,target)) return@withContext false
        lock.withLock {
            if(session != generation || access !== current) return@withLock false
            currentCoroutineContext().ensureActive()
            changeSession(session,SessionAccess(current.token,current.until,target.pageId)) {
                val previous = SavedSession.decode(checkNotNull(vault.read()))
                vault.store(SavedSession(previous.refresh,target.pageId).encode())
            }
            true
        }
    }

    internal fun watchReporter(videoId: String): suspend (WatchEvent) -> Unit {
        require(Resource(Kind.VIDEO,videoId).valid)
        val session = generation
        val scope = watchScope
        suspend fun credentials(): SessionAccess {
            currentCoroutineContext().ensureActive()
            val active = activeToken()
            if(generation != session || scope !== watchScope || !scope.isActive) throw CancellationException()
            return active
        }
        val owner = Any()
        val visitor = viewer
        var live = false
        var client = TvPlaybackConfig()
        fun update(value: HistoryState) = synchronized(this) {
            if(generation == session && scope === watchScope && scope.isActive && latest === owner) status.value = value
        }
        val sender = HistorySender(videoId,read = { nonce ->
            var active = credentials()
            if(active.page != null && !confirmed(active,AccountProfile(AccountIdentity("","",""),active.page,false)))
                throw HistoryIssue(HistoryState.ACCOUNT)
            suspend fun metadata(config: TvPlaybackConfig): JSONObject {
                client = config
                val web = config.web
                active = credentials()
                val requestVisitor = if(web) null else visitor
                val payload = historyBody(videoId,nonce,client,requestVisitor).toString()
                suspend fun load(): String = runInterruptible(Dispatchers.IO) {
                    exchange(HISTORY_PLAYER,payload,active.token,web,active.page,client,requestVisitor)
                }
                var raw = load()
                // Refresh only an explicitly rejected TV read. Never retry a write.
                if(!web && raw.startsWith("401")) {
                    credentials()
                    activeToken(active)
                    active = credentials()
                    raw = load()
                }
                val tracking = readHistoryPlayer(raw,videoId)
                return pairedTracking(tracking,videoId,allowLive = live)
            }
            historyMetadata({
                val tv = playerConfig(false)
                tvHistoryMetadata(tv,::metadata)
            },{
                val page = credentials().page
                sameHistoryChannel(page,::readAccount,::readWebAccount)
            },{ metadata(playerConfig(true)) })
        },send = { url ->
            val active = credentials()
            val result = runInterruptible(Dispatchers.IO) {
                exchange(watchRecord(url),"",active.token,client.web,active.page,client,if(client.web) null else visitor)
            }
            val code = result.take(3).toInt()
            if(code == 401 || code == 403) throw HistoryIssue(HistoryState.DENIED)
            if(!historyAccepted(code)) throw IOException()
        },version = { client.version })
        return { event ->
            try {
                val job = currentCoroutineContext()[Job]
                if(event.first) synchronized(this) {
                    if(generation != session || scope !== watchScope || !scope.isActive) throw CancellationException()
                    live = event.live
                    latest = owner
                    lastVideo = videoId
                    historyWorker = job
                }
                update(HistoryState.SENDING)
                sender.report(event)
                update(HistoryState.RECEIVED)
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                update(when(e) {
                    is HistoryIssue -> e.state
                    is LoginFailure -> HistoryState.ACCOUNT
                    is IllegalArgumentException, is org.json.JSONException -> HistoryState.UNAVAILABLE
                    else -> HistoryState.FAILED
                })
                throw e
            }
        }
    }

    // The Library and account settings observe the same remote feed. No optimistic
    // entry is inserted. Allow the last player to finish handing off its position.
    suspend fun historyPage(): AccountPage {
        val session = generation
        val owner = latest
        val job = historyWorker
        if(owner != null && job != null) withTimeoutOrNull(4500) { job.join() }
        val state = status.value
        val video = synchronized(this) {
            if(generation != session) throw CancellationException()
            if(owner != null && owner === latest && status.value == state &&
                state in setOf(HistoryState.RECEIVED,HistoryState.UNREADABLE,HistoryState.ABSENT,HistoryState.LISTED)) {
                status.value = HistoryState.CHECKING
                lastVideo
            } else null
        }
        var result = state
        try {
            val page = observedHistory(video) {
                nextAccountPage(null) { cursor ->
                    if(session != generation) throw CancellationException()
                    fetch(AccountFeed.HISTORY,cursor)
                }
            }
            if(session != generation) throw CancellationException()
            if(video != null) result = historyResult(page.items,video)
            return page
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { result = HistoryState.UNREADABLE; throw e }
        finally {
            synchronized(this) {
                if(video != null && latest === owner && status.value == HistoryState.CHECKING) status.value = result
            }
        }
    }

    suspend fun verifyHistory() {
        if(latest == null) return
        try { historyPage() }
        catch(e: CancellationException) { throw e }
        catch(_: Exception) { /* Already reflected in historyStatus. */ }
    }

    suspend fun fetch(feed: AccountFeed, next: String? = null): AccountPage =
        fetchPage(feed,next,tabs)

    internal suspend fun fetchPage(feed: AccountFeed, next: String?, directory: SubscriptionTabs): AccountPage {
        val session = generation
        suspend fun read(path: String, body: JSONObject, web: Boolean): JSONObject {
            if(session != generation) throw CancellationException()
            if(web && !sameWebChannel()) throw AccountSignInRequired()
            if(session != generation) throw CancellationException()
            val data = request(path,body,web)
            if(session != generation) throw CancellationException()
            return data
        }
        return withContext(Dispatchers.Default) {
            when(feed) {
                AccountFeed.SUBSCRIPTIONS, AccountFeed.CHANNELS -> subscriptionPage(feed,next,directory,::read)
                else -> accountBrowse(feed,next) { read("browse",it,false) }
            }.also { if(session != generation) throw CancellationException() }
        }
    }

    suspend fun collection(film: Film, next: String? = null): AccountPage = withContext(Dispatchers.Default) {
        val session = generation
        require(film.kind == Kind.CHANNEL || film.kind == Kind.PLAYLIST)
        if(film.id.startsWith("tvtab:")) {
            tabs.open(film,next) { body ->
                if(session != generation) throw CancellationException()
                request("browse",body,false)
            }
        } else {
            val id = if(film.kind == Kind.PLAYLIST) "VL" + film.id.removePrefix("VL") else film.id
            val request = if(next == null) JSONObject().put("browseId",id) else JSONObject().put("continuation",next)
            parseAccountCollection(readAccount("browse",request))
        }.also { if(session != generation) throw CancellationException() }
    }
}
