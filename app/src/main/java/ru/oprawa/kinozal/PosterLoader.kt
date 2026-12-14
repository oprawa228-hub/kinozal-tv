package ru.oprawa.kinozal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit

private val posterId = Regex("[a-zA-Z0-9_-]{11}")
private val thumbnailPath = Regex("/vi(?:_webp)?/([a-zA-Z0-9_-]{11})/[^/]+")
private val imageHosts = listOf("ytimg.com", "ggpht.com", "googleusercontent.com", "tilvids.com")
private const val MAX_POSTER_BYTES = 2 * 1024 * 1024

internal data class PosterRequest(
    val primary: String, val fallback: String? = null, val video: Boolean = false, val avatar: Boolean = false
) {
    // A channel may supply the same URL for its small portrait and the full-width banner.
    val cacheKey = if (avatar) "avatar:$primary" else primary
}

internal fun posterRequest(film: Film): PosterRequest? = posterRequest(film, large = false)

internal fun posterRequest(film: Film, large: Boolean): PosterRequest? {
    val supplied = film.thumb.takeIf { it.length in 1..8192 }?.let {
        runCatching { URI(it) }.getOrNull()
    }?.takeIf { uri ->
        uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1,443) &&
            imageHosts.any { uri.host == it || uri.host?.endsWith(".$it") == true }
    }
    val pathId = supplied?.takeIf { it.host.endsWith(".ytimg.com") }?.let {
        thumbnailPath.matchEntire(it.rawPath)?.groupValues?.get(1)
    }
    val id = when {
        !film.youtube -> null
        film.kind == Kind.VIDEO -> film.id.takeIf(posterId::matches)
        film.kind == Kind.PLAYLIST -> pathId
        else -> null
    }
    if (id == null) return supplied?.let {
        PosterRequest(it.toString(), avatar = film.kind == Kind.CHANNEL && !large)
    }
    val base = "https://i.ytimg.com/vi/$id/"
    val fallback = if (film.short && pathId == id && supplied.rawPath?.substringAfterLast('/')?.startsWith("oar") == true)
        supplied.toString() else base + "hqdefault.jpg"
    return PosterRequest(base + "maxresdefault.jpg", fallback, video = true)
}

internal fun posterSample(width: Int, height: Int, video: Boolean, large: Boolean, avatar: Boolean = false): Int? {
    if (width !in 1..8192 || height !in 1..8192 || width.toLong() * height > 24000000L) return null
    // A missing YouTube thumbnail may still be a successful HTTP response with a 120 x 90 tile.
    if (video && (maxOf(width, height) < 300 || minOf(width, height) < 160)) return null
    // Even the largest round channel portrait is only 86 dp. Prefetch and display
    // share this decode on high-density screens, without promoting it to a banner.
    val target = if (avatar) 256 else if (large) 1280 else 640
    val budget = if (large) 2100000 else 800000
    var sample = 1
    while (maxOf(width, height) / sample >= target * 2 ||
        ((width + sample - 1) / sample) * ((height + sample - 1) / sample) > budget) sample *= 2
    return sample
}

// A fast high-resolution response costs one request. Start one backup immediately on failure,
// or after a short head start on a slow connection. A late backup can never replace a better image.
internal suspend fun <T : Any> posterChoice(
    request: PosterRequest, load: suspend (String) -> T?, present: (T) -> Unit, waitMs: Long = 550
): T? = coroutineScope {
    val backup = request.fallback ?: return@coroutineScope load(request.primary)
    val best = async { load(request.primary) }
    withTimeoutOrNull(waitMs) { best.await() }?.let { return@coroutineScope it }
    if (best.isCompleted) return@coroutineScope best.await() ?: load(backup)
    val other = async { load(backup) }
    select {
        best.onAwait { result ->
            if (result == null) other.await() else {
                present(result)
                other.cancel()
                result
            }
        }
        other.onAwait { result ->
            if (result != null) present(result)
            best.await() ?: result
        }
    }
}

// A queued background request must not hold up an unrelated visible poster
// just because the two URLs have the same hash. Only active keys are retained.
internal class PosterLocks {
    private class Gate(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val gates = mutableMapOf<String, Gate>()
    internal val size get() = synchronized(gates) { gates.size }

    suspend fun <T> withKey(key: String, action: suspend () -> T): T {
        val gate = synchronized(gates) { gates.getOrPut(key) { Gate() }.also { it.users++ } }
        try {
            return gate.mutex.withLock { action() }
        } finally {
            synchronized(gates) {
                if (--gate.users == 0) gates.remove(key)
            }
        }
    }
}

internal object PosterStore {
    // When a small card is sampled, retain its compressed source for a later full-size cover.
    // The full-size entry replaces it under the same key. Both parts count toward the budget.
    private class Entry(val image: Bitmap, val original: ByteArray? = null)
    internal val budget = (Runtime.getRuntime().maxMemory() / 6).coerceIn(8L shl 20, 28L shl 20).toInt()
    private val cache = object : LruCache<String, Entry>(budget) {
        override fun sizeOf(key: String, value: Entry) = value.image.allocationByteCount + (value.original?.size ?: 0)
    }
    private val missing = LruCache<String, Long>(128)
    private val locks = PosterLocks()
    // Reserve capacity for small fallback covers when every main transfer is slow.
    private val transfers = Semaphore(4)
    private val backups = Semaphore(2)
    private val decoders = Semaphore(2)

    fun cached(request: PosterRequest, large: Boolean = false): Bitmap? =
        cache.get(request.cacheKey)?.takeUnless { large && it.original != null }?.image

    suspend fun load(request: PosterRequest, large: Boolean, local: (() -> Bitmap?)? = null,
                     present: (Bitmap) -> Unit = {}): Bitmap? {
        val key = request.cacheKey
        return locks.withKey(key) {
            val old = cache.get(key)
            val result = when {
                old != null && (!large || old.original == null) -> old
                old != null -> decode(old.original!!, request, true) ?: old
                local != null -> runInterruptible(Dispatchers.IO) {
                    try { local()?.let { Entry(it) } } catch (_: Exception) { null }
                }
                else -> posterChoice(request, { link -> fetch(link, request, large, link == request.fallback) }, { present(it.image) })
            }
            currentCoroutineContext().ensureActive()
            if (result != null && result !== old) cache.put(key, result)
            result?.image
        }
    }

    private suspend fun fetch(link: String, poster: PosterRequest, large: Boolean, backup: Boolean): Entry? {
        val context = currentCoroutineContext()
        missing.get(link)?.let { if (it > System.nanoTime()) return null }
        return try {
            val bytes = (if (backup) backups else transfers).withPermit {
                runInterruptible(Dispatchers.IO) {
                    val started = System.nanoTime()
                    val request = URL(link).openConnection() as HttpURLConnection
                    try {
                        request.connectTimeout = 3500
                        request.readTimeout = 4000
                        request.instanceFollowRedirects = false
                        val status = request.responseCode
                        if (status == 404 || status == 410) missing.put(link, System.nanoTime() + TimeUnit.MINUTES.toNanos(10))
                        if (status != 200 || request.contentLengthLong > MAX_POSTER_BYTES) return@runInterruptible null
                        request.inputStream.use { input ->
                            val buffer = ByteArray(16384)
                            val output = ByteArrayOutputStream(65536)
                            while (true) {
                                context.ensureActive()
                                if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(8)) return@runInterruptible null
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0 || output.size() + count > MAX_POSTER_BYTES) return@runInterruptible null
                                output.write(buffer,0,count)
                            }
                            output.toByteArray()
                        }
                    } finally { request.disconnect() }
                }
            } ?: return null
            decode(bytes, poster, large).also {
                if (it == null) missing.put(link, System.nanoTime() + TimeUnit.SECONDS.toNanos(30))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { context.ensureActive(); null }
    }

    private suspend fun decode(bytes: ByteArray, poster: PosterRequest, large: Boolean): Entry? = decoders.withPermit {
        runInterruptible(Dispatchers.Default) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            val sample = posterSample(options.outWidth, options.outHeight, poster.video, large, poster.avatar)
                ?: return@runInterruptible null
            options.inSampleSize = sample
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@runInterruptible null
            // Schedule texture preparation before a prefetched card enters the viewport.
            bitmap.prepareToDraw()
            Entry(bitmap, bytes.takeIf { sample > 1 && !large && !poster.avatar })
        }
    }
}
