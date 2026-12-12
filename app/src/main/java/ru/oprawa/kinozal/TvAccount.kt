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
private const val BROWSE = "https://www.youtube.com/youtubei/v1/browse"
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
private fun exchange(target: String, json: String, bearer: String? = null): String {
    if (bearer == null) check(tvLoginAddress(target,json.isNotEmpty()))
    else check(target == BROWSE && json.isNotEmpty())
    val url = URI(target).toURL()
    val connection = url.openConnection() as HttpsURLConnection
    try {
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 9000
        connection.readTimeout = 14000
        connection.setRequestProperty("User-Agent",TV_AGENT)
        connection.setRequestProperty("Accept-Language", if(bearer == null) "en-US" else "ru")
        connection.setRequestProperty("Referer", "https://www.youtube.com/tv")
        if(bearer != null) {
            connection.setRequestProperty("Authorization","Bearer $bearer")
            connection.setRequestProperty("X-YouTube-Client-Name","7")
            connection.setRequestProperty("X-YouTube-Client-Version",TV_VERSION)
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
        if(BuildConfig.DEBUG && bearer==null) report("Activation method=${if(json.isEmpty()) "GET" else "POST"} status=$status")
        if(status in 300..399 || status !in 100..599) throw IOException()
        val limit = if(json.isNotEmpty() && bearer == null) 65536 else 12 * 1024 * 1024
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

internal fun accountBody(body: JSONObject) = body.put("context",JSONObject().put("client",
    JSONObject().put("clientName","TVHTML5").put("clientVersion",TV_VERSION)
        .put("hl","ru").put("clientScreen","WATCH").put("platform","TV")))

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

    private suspend fun browse(query: JSONObject): JSONObject {
        val payload = accountBody(query).toString()
        var token = activeToken()
        repeat(2) { attempt ->
            val raw = runInterruptible(Dispatchers.IO) { exchange(BROWSE,payload,token.token) }
            val status = raw.take(3).toInt()
            val response = if(status == 200) JSONObject(raw.substring(3)) else null
            val signedOut = response?.optJSONObject("responseContext")
                ?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut",false)==true
            if (response != null && !signedOut) return response
            if (status != 401 && !signedOut) throw IOException()
            if (attempt == 0) token = activeToken(token)
        }
        throw LoginFailure(LoginIssue.REVOKED)
    }

    suspend fun fetch(feed: AccountFeed, next: String? = null): AccountPage =
        withContext(Dispatchers.Default) { accountBrowse(feed,next,::browse) }

    suspend fun collection(film: Film, next: String? = null): AccountPage = withContext(Dispatchers.Default) {
        require(film.kind == Kind.CHANNEL || film.kind == Kind.PLAYLIST)
        val id = if(film.kind == Kind.PLAYLIST) "VL" + film.id.removePrefix("VL") else film.id
        val request = if(next == null) JSONObject().put("browseId",id) else JSONObject().put("continuation",next)
        parseAccountCollection(browse(request))
    }
}
