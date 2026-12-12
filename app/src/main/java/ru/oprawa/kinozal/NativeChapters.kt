package ru.oprawa.kinozal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt
import kotlin.math.min

internal data class NativeChapter(val start: Long, val title: String)

private val chapterLine = Regex("""(?:(\d{1,2}):)?(\d{1,3}):([0-5]\d)\s+[-–—]?\s*(.+)""")

internal fun parseChapters(description: String, duration: Long): List<NativeChapter> {
    if (duration <= 0) return emptyList()
    val result = mutableListOf<NativeChapter>()
    for (line in description.lineSequence()) {
        val (h, m, s, title) = chapterLine.matchEntire(line.trim())?.destructured ?: continue
        if (h.isNotEmpty() && m.toInt() >= 60) continue
        val time = ((h.toLongOrNull() ?: 0L) * 3600 + m.toLong() * 60 + s.toLong()) * 1000
        if (time >= duration || time <= (result.lastOrNull()?.start ?: -1L)) continue
        result += NativeChapter(time, title.take(250))
        if (result.size >= 256) break
    }
    return result.takeIf { it.size > 1 && it.first().start == 0L } ?: emptyList()
}

internal fun descriptionForReading(title: String, description: String, chapters: List<NativeChapter>): String {
    val body = description.trim().lineSequence().dropWhile { it.trim().equals(title.trim(),ignoreCase = true) }
        .joinToString("\n").trim()
    if (chapters.isEmpty() || parseChapters(body,Long.MAX_VALUE).isNotEmpty()) return body
    val list = chapters.joinToString("\n") { "${stamp(it.start)}   ${it.title}" }
    return listOf(body,list).filter(String::isNotEmpty).joinToString("\n\n")
}

internal suspend fun peerDescription(id: String): String = withContext(Dispatchers.IO) {
    try {
        val json = getTILvids("/api/v1/videos/$id")?.let(::JSONObject)
        if (json?.optString("uuid") == id) json.optString("description").take(15000) else ""
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { "" }
}

internal data class SpriteLayout(val width: Int, val height: Int, val stepMs: Long,
                                 val tileWidth: Int, val tileHeight: Int) {
    fun valid() = width in 1..4096 && height in 1..4096 && width * height <= 4000000 &&
        tileWidth in 1..width && tileHeight in 1..height &&
        width % tileWidth == 0 && height % tileHeight == 0 && stepMs > 0

    fun offset(position: Long): IntOffset {
        val columns = width / tileWidth
        val last = columns * (height / tileHeight) - 1
        val index = (position / stepMs).coerceIn(0L,last.toLong()).toInt()
        return IntOffset(index % columns * tileWidth, index / columns * tileHeight)
    }
}

internal data class ChapterFrame(val image: ImageBitmap, val offset: IntOffset, val size: IntSize)

internal class ChapterBoard(private val frame: (Long, Long?) -> ChapterFrame?) {
    fun at(position: Long, chapterEnd: Long? = null) = frame(position, chapterEnd)
}

internal fun visibleChapters(selected: Int, count: Int): IntRange {
    val first = (selected - 1).coerceIn(0, (count - 4).coerceAtLeast(0))
    return first until minOf(first + 4, count)
}

/** Optional preview sprites are requested only after the viewer opens chapters or seeking. */
internal suspend fun peerBoard(id: String): ChapterBoard? = withContext(Dispatchers.IO) {
    try {
        val data = getTILvids("/api/v1/videos/$id/storyboards")?.let(::JSONObject)
            ?.optJSONArray("storyboards")?.optJSONObject(0) ?: return@withContext null
        val url = data.optString("fileUrl")
        if (!url.matches(Regex("https://tilvids[.]com/lazy-static/storyboards/[a-f0-9-]+[.]jpg"))) return@withContext null
        val layout = SpriteLayout(data.getInt("totalWidth"), data.getInt("totalHeight"),
            data.getInt("spriteDuration") * 1000L, data.getInt("spriteWidth"), data.getInt("spriteHeight"))
        if (!layout.valid()) return@withContext null
        val image = chapterSheet(url, 3000000) { w, h ->
            w == layout.width && h == layout.height
        } ?: return@withContext null
        val tile = IntSize(layout.tileWidth, layout.tileHeight)
        ChapterBoard { time, _ -> ChapterFrame(image, layout.offset(time), tile) }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}

// Callers validate the provider's host and expected path before requesting a sheet.
internal suspend fun chapterSheet(
    url: String, maxBytes: Int, accepts: (Int, Int) -> Boolean
): ImageBitmap? {
    val context = currentCoroutineContext()
    return try {
        runInterruptible(Dispatchers.IO) {
            val request = URL(url).openConnection() as HttpURLConnection
            val bytes = try {
                request.instanceFollowRedirects = false
                request.useCaches = false
                request.connectTimeout = 3500
                request.readTimeout = 4000
                request.setRequestProperty("User-Agent","OprawaTube/0.4")
                if (request.responseCode != 200 || request.contentLengthLong > maxBytes) return@runInterruptible null
                request.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val block = ByteArray(8192)
                    while (true) {
                        context.ensureActive()
                        val count = input.read(block)
                        if (count < 0) break
                        if (output.size() + count > maxBytes) return@runInterruptible null
                        output.write(block,0,count)
                    }
                    output.toByteArray()
                }
            } finally { request.disconnect() }
            context.ensureActive()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            if (!accepts(options.outWidth, options.outHeight)) return@runInterruptible null
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.RGB_565
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)?.asImageBitmap()
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}

/** Keep aspect ratio without drawing pixels from an adjacent tile. */
internal fun chapterCrop(tile: IntSize, destination: IntSize): IntSize {
    if (destination.width <= 0 || destination.height <= 0) return tile
    val scale = min(tile.width.toFloat() / destination.width, tile.height.toFloat() / destination.height)
    return IntSize((destination.width * scale).roundToInt().coerceIn(1, tile.width),
        (destination.height * scale).roundToInt().coerceIn(1, tile.height))
}

@Composable
internal fun ChapterPreview(frame: ChapterFrame, modifier: Modifier) {
    Canvas(modifier) {
        val dst = IntSize(size.width.roundToInt(),size.height.roundToInt())
        val crop = chapterCrop(frame.size, dst)
        val start = frame.offset + IntOffset((frame.size.width - crop.width) / 2, (frame.size.height - crop.height) / 2)
        drawImage(frame.image, srcOffset = start, srcSize = crop, dstSize = dst, filterQuality = FilterQuality.High)
    }
}
