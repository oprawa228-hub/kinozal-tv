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
private val accountReads = setOf("browse", "account/accounts_list", "account/account_menu", "guide")
internal fun accountTarget(path: String): String {
    require(path in accountReads)
    return ROOT + path
}
private const val PUBLIC_CHANNEL = ROOT + "browse"
private const val NEXT = ROOT + "next"
private const val BYLINE = NEXT + "?fields=contents.singleColumnWatchNextResults.results.results.contents.itemSectionRenderer.contents.videoMetadataRenderer(owner.videoOwnerRenderer(thumbnail,title,navigationEndpoint.browseEndpoint.browseId),dateText)"
private const val WEB_VERSION = "2.20260623.01.00"
private const val TV_VERSION = "7.20260311.12.00"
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
private fun exchange(target: String, json: String, bearer: String? = null, web: Boolean = false): String {
    val publicVideo = bearer == null && (target == NEXT || target == BYLINE || target == PUBLIC_CHANNEL)
    if (bearer == null) check(publicVideo || tvLoginAddress(target,json.isNotEmpty()))
    else check(accountReads.any { target == ROOT + it } && json.isNotEmpty())
    val url = URI(target).toURL()
    val connection = url.openConnection() as HttpsURLConnection
    try {
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 9000
        connection.readTimeout = 14000
        connection.setRequestProperty("User-Agent",if (web) "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/133.0.0.0 Safari/537.36" else TV_AGENT)
        connection.setRequestProperty("Accept-Language", if(bearer == null && !publicVideo) "en-US" else "ru")
        connection.setRequestProperty("Referer", if (web) "https://www.youtube.com/" else "https://www.youtube.com/tv")
        if(bearer != null) connection.setRequestProperty("Authorization","Bearer $bearer")
        if(bearer != null || publicVideo) {
            connection.setRequestProperty("X-YouTube-Client-Name",if(web) "1" else "7")
            connection.setRequestProperty("X-YouTube-Client-Version",if(web) WEB_VERSION else TV_VERSION)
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

internal fun accountBody(body: JSONObject, web: Boolean = false): JSONObject {
    val client = JSONObject().put("hl","ru")
    if(web) client.put("clientName","WEB").put("clientVersion",WEB_VERSION).put("platform","DESKTOP")
    else client.put("clientName","TVHTML5").put("clientVersion",TV_VERSION).put("clientScreen","WATCH").put("platform","TV")
    if(body.optString("browseId")=="FEsubscriptions")
        body.put("subscriptionSettingsState","MY_SUBS_SETTINGS_STATE_LAYOUT_FORMAT_LIST")
    return body.put("context",JSONObject().put("client",client))
}

private class SessionAccess(val token: String, val until: Long)
private fun JSONObject.validToken(name: String): String = optString(name)
    .takeIf { it.length in 12..8192 && it.all { c -> c.code in 33..126 } }
    ?: throw LoginFailure(LoginIssue.UNAVAILABLE)

private fun JSONObject.access(): SessionAccess {
    val expiry = optLong("until")
    if(expiry < System.currentTimeMillis() + 30000) throw LoginFailure(LoginIssue.UNAVAILABLE)
    return SessionAccess(validToken("access"),expiry)
}

private suspend fun <T> storage(block: () -> T): T = withContext(Dispatchers.IO) {
    try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { throw LoginFailure(LoginIssue.STORAGE) }
}

internal class TvAccount(context: Context) {
    private val app = context.applicationContext
    private val vault = SessionVault(app)
    private val lock = Mutex()
    private var access: SessionAccess? = null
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

    suspend fun login(display: (TvCode) -> Unit) = lock.withLock {
        val result = authorize(null,display)
        val active = result.access()
        val token = result.validToken("refresh")
        currentCoroutineContext().ensureActive()
        try {
            storage { vault.store(token) }
            currentCoroutineContext().ensureActive()
            access = active
        } catch(e: CancellationException) {
            withContext(NonCancellable) { storage { vault.clear() } }
            throw e
        }
    }

    suspend fun logout() = lock.withLock {
        access = null
        storage { vault.clear() }
    }

    private suspend fun activeToken(rejected: SessionAccess? = null): SessionAccess = lock.withLock {
        val current = access
        if(current != null && current !== rejected && current.until > System.currentTimeMillis()+60000) return current
        val saved = storage { vault.read() } ?: throw LoginFailure(LoginIssue.REVOKED)
        val result = authorize(saved) {}
        val active = result.access()
        if(result.has("refresh") && result.optString("refresh") != saved) {
            storage { vault.store(result.validToken("refresh")) }
        }
        access = active
        active
    }

    internal suspend fun readAccount(path: String, body: JSONObject): JSONObject =
        withContext(Dispatchers.Default) { request(path,body,false) }

    internal suspend fun readWebAccount(path: String, body: JSONObject): JSONObject =
        withContext(Dispatchers.Default) { request(path,body,true) }

    private suspend fun request(path: String, query: JSONObject, web: Boolean): JSONObject {
        val url = accountTarget(path)
        val payload = accountBody(query,web).toString()
        var token = activeToken()
        repeat(2) { attempt ->
            val raw = runInterruptible(Dispatchers.IO) { exchange(url,payload,token.token,web) }
            val status = raw.take(3).toInt()
            val response = if(status == 200) JSONObject(raw.substring(3)) else null
            val signedOut = response?.optJSONObject("responseContext")
                ?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut",false)==true
            if (response != null && !signedOut) return response
            if (web || path != "browse" || (status != 401 && !signedOut)) throw IOException()
            if(query.optString("browseId")=="FEchannels") throw AccountSignInRequired()
            if (attempt == 0) token = activeToken(token)
        }
        // A single endpoint may reject a perfectly valid TV session. Only an explicit
        // rejection at the token endpoint is grounds for stopping all other sources.
        throw AccountSignInRequired()
    }

    suspend fun fetch(feed: AccountFeed, next: String? = null): AccountPage =
        withContext(Dispatchers.Default) {
            when(feed) {
                AccountFeed.SUBSCRIPTIONS, AccountFeed.CHANNELS -> subscriptionPage(feed,next) { path, body, web ->
                    request(path,body,web)
                }
                else -> accountBrowse(feed,next) { request("browse",it,false) }
            }
        }

    suspend fun collection(film: Film, next: String? = null): AccountPage = withContext(Dispatchers.Default) {
        require(film.kind == Kind.CHANNEL || film.kind == Kind.PLAYLIST)
        val id = if(film.kind == Kind.PLAYLIST) "VL" + film.id.removePrefix("VL") else film.id
        val request = if(next == null) JSONObject().put("browseId",id) else JSONObject().put("continuation",next)
        parseAccountCollection(readAccount("browse",request))
    }
}
