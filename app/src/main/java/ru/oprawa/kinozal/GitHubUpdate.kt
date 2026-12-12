package ru.oprawa.kinozal

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit

private const val INDEX = "https://raw.githubusercontent.com/oprawa228-hub/kinozal-tv/main/update.json"
private const val RELEASES = "https://github.com/oprawa228-hub/kinozal-tv/releases/download"
private const val MAX_INDEX = 16 * 1024
private val previewName = Regex("""[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}-preview\.[1-9][0-9]{0,8}""")
private val sha256 = Regex("[0-9a-fA-F]{64}")

private fun invalidIndex(): Nothing = throw UpdateRejected("Некорректные сведения об обновлении на GitHub")

// Keep the former filename for older updaters. Both asset paths are built locally.
internal class GitHubUpdate private constructor(val code: Long, val name: String, val size: Long, val digest: String,
                                          val url: String) {

    companion object {
        fun parse(text: String): GitHubUpdate {
            val json = try { JSONObject(text.removePrefix("\uFEFF")) } catch (_: JSONException) { invalidIndex() }
            fun integer(key: String) = when (val value = json.opt(key)) {
                is Int -> value.toLong()
                is Long -> value
                else -> invalidIndex()
            }
            val code = integer("versionCode")
            val name = json.opt("versionName") as? String ?: invalidIndex()
            val size = integer("size")
            val digest = json.opt("sha256") as? String ?: invalidIndex()
            if (code !in 1L..Int.MAX_VALUE.toLong() || size !in 1L..MAX_APK ||
                !previewName.matches(name) || !sha256.matches(digest)) invalidIndex()
            val url = listOf("OprawaTube","KinozalTV").map { "$RELEASES/v$name/$it-$name.apk" }
                .firstOrNull { it == json.opt("url") } ?: throw UpdateRejected("Неверная ссылка на APK в GitHub Releases")
            return GitHubUpdate(code,name,size,digest.lowercase(),url)
        }
    }

    fun verifyBytes(count: Long, hash: String) {
        if (count != size) throw UpdateRejected("Размер APK не совпадает с опубликованным")
        if (hash != digest) throw UpdateRejected("SHA-256 не совпадает. APK отклонён")
    }

    fun verifyPackage(checked: CheckedUpdate) {
        verifyBytes(checked.size, checked.digest)
        if (checked.code != code || checked.name != name)
            throw UpdateRejected("Версия APK не совпадает с опубликованной")
    }
}

private val assetHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com",
    "github-releases.githubusercontent.com")
private val assetPath = Regex("/github-production-release-asset/[0-9]{1,20}/[a-zA-Z0-9_-]{1,160}")

internal fun validAssetRedirect(location: String): Boolean {
    if (location.length > 16384) return false
    val uri = try { URI(location) } catch (_: Exception) { return false }
    return uri.scheme == "https" && uri.rawAuthority in assetHosts && uri.userInfo == null &&
        uri.port == -1 && uri.rawFragment == null && assetPath.matches(uri.rawPath.orEmpty())
}

// No redirects for the index. A release may point to a short-lived signed GitHub asset URL.
// Validate each hop separately, never persist or report the signed Location header.
internal suspend fun <T> readGitHub(
    release: GitHubUpdate?,
    open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
    read: suspend (InputStream) -> T
): T {
    var address = release?.url ?: INDEX
    for (hop in 0..3) {
        currentCoroutineContext().ensureActive()
        val request = open(address)
        try {
            request.instanceFollowRedirects = false
            request.useCaches = false
            request.connectTimeout = 6500
            request.readTimeout = 10000
            request.setRequestProperty("Accept-Encoding", "identity")
            request.setRequestProperty("Cache-Control", "no-cache")
            request.setRequestProperty("User-Agent", "OprawaTube")
            val code = request.responseCode
            currentCoroutineContext().ensureActive()
            if (code in listOf(301, 302, 303, 307, 308)) {
                val next = request.getHeaderField("Location").orEmpty()
                if (release == null || hop == 3 || !validAssetRedirect(next))
                    throw UpdateRejected("Недопустимое перенаправление при проверке обновления")
                address = next
                continue
            }
            if (code == 404) throw UpdateRejected(if (release == null)
                "На GitHub пока нет сведений об обновлении" else "APK недоступен. Проверьте обновления заново")
            if (code != 200) throw UpdateRejected("GitHub недоступен. Повторите позже")
            val length = request.contentLengthLong
            if (release == null && length > MAX_INDEX) invalidIndex()
            if (release != null && length >= 0L && length != release.size)
                throw UpdateRejected("Размер APK не совпадает с опубликованным")
            currentCoroutineContext().ensureActive()
            val result = request.inputStream.use { read(it) }
            currentCoroutineContext().ensureActive()
            return result
        } finally {
            request.disconnect()
        }
    }
    throw UpdateRejected("Слишком много перенаправлений")
}

internal suspend fun findGitHubUpdate(
    installed: Long, open: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection }
): GitHubUpdate? = readGitHub(null, open) { input ->
    val start = System.nanoTime()
    val data = ByteArrayOutputStream()
    val buf = ByteArray(4096)
    while (true) {
        currentCoroutineContext().ensureActive()
        if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(25)) throw UpdateRejected("GitHub не ответил вовремя")
        val n = input.read(buf)
        if (n < 0) break
        if (n == 0 || data.size() + n > MAX_INDEX) invalidIndex()
        data.write(buf, 0, n)
    }
    GitHubUpdate.parse(data.toString("UTF-8")).takeIf { it.code > installed }
}

internal suspend fun downloadGitHubUpdate(
    context: Context, release: GitHubUpdate, target: File, progress: (Long, Long) -> Unit
): CheckedUpdate {
    if (release.code <= BuildConfig.VERSION_CODE.toLong()) throw UpdateRejected("Новая версия не требуется")
    val free = context.cacheDir.usableSpace
    verifySpace(release.size, free, 2)
    val (size, digest) = readGitHub(release) { input ->
        val start = System.nanoTime()
        target.outputStream().use { output ->
            copyUpdate(input, output, release.size, free / 2) { bytes ->
                if (System.nanoTime() - start > TimeUnit.MINUTES.toNanos(15)) throw UpdateRejected("Истекло время загрузки APK")
                progress(bytes, release.size)
            }.also { output.fd.sync() }
        }
    }
    currentCoroutineContext().ensureActive()
    release.verifyBytes(size, digest)
    if (target.length() != size) throw UpdateRejected("APK записан не полностью")
    progress(size, 0)
    return inspectUpdate(context, target, size, digest).also(release::verifyPackage)
}
