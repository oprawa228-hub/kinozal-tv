package ru.oprawa.kinozal

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.schabi.newpipe.extractor.stream.Frameset
import java.net.URI

private const val SHEETS = 4
// Four RGB_565 sheets of 320 x 180 tiles (5 x 5) take about 11 MiB in total.
private const val MAX_PIXELS = 1500000
private const val MAX_BYTES = 1500000

internal data class TubeCell(val page: Int, val x: Int, val y: Int)

internal fun storyboardUrl(url: String, videoId: String): Boolean {
    if (url.length > 8192 || !videoId.matches(Regex("[0-9A-Za-z_-]{11}"))) return false
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    return uri.scheme == "https" && uri.host?.endsWith(".ytimg.com") == true &&
        uri.userInfo == null && uri.port in setOf(-1,443) && uri.fragment == null &&
        uri.rawPath.startsWith("/sb/$videoId/") && '%' !in uri.rawPath && uri.normalize().rawPath == uri.rawPath
}

internal class TubeFrameGrid(private val set: Frameset, private val videoId: String) {
    val width = set.frameWidth
    val height = set.frameHeight
    private val columns = set.framesPerPageX
    private val rows = set.framesPerPageY
    private val count = set.totalCount
    private val step = set.durationPerFrame.toLong()
    private val perPage = columns * rows

    fun usable(): Boolean = width in 48..480 && height in 24..480 &&
        columns in 1..32 && rows in 1..32 && step in 1..600000 &&
        width * columns <= 2048 && height * rows <= 2048 && width * height * perPage <= MAX_PIXELS &&
        set.urls.size in 1..2048 && count in 1..(set.urls.size * perPage) && url(0) != null

    fun url(page: Int) = set.urls.getOrNull(page)?.takeIf { storyboardUrl(it, videoId) }

    fun cell(time: Long, chapterEnd: Long? = null): TubeCell? {
        val at = time.coerceAtLeast(0)
        // Seek uses the sample at or before the cursor. Chapters need the first sample
        // inside their interval to avoid showing the previous chapter at the boundary.
        val index = (if (chapterEnd == null) (at / step).coerceAtMost(count - 1L) else {
            val first = at / step + if (at % step == 0L) 0 else 1
            if (first >= count || first * step >= chapterEnd) return null
            first
        }).toInt()
        val local = index % perPage
        return TubeCell(index / perPage, (local % columns) * width, (local / columns) * height)
    }

    fun accepts(page: Int, w: Int, h: Int): Boolean {
        if (page !in set.urls.indices) return false
        val remaining = (count - page * perPage).coerceAtMost(perPage)
        if (remaining <= 0) return false
        // YouTube crops unused rows on the last sheet, sometimes padding its final row.
        val requiredRows = (remaining + columns - 1) / columns
        return w in (minOf(remaining,columns) * width)..(columns * width) &&
            h in (requiredRows * height)..(rows * height) && w % width == 0 && h % height == 0
    }

    fun chapterPages(chapters: List<NativeChapter>, selected: Int, duration: Long): List<Int> =
        (listOf(selected) + visibleChapters(selected,chapters.size)).mapNotNull { i ->
            val start = chapters.getOrNull(i)?.start ?: return@mapNotNull null
            cell(start, chapters.getOrNull(i + 1)?.start ?: duration)?.page
        }.distinct().take(SHEETS)
}

internal fun tubeFrameLevels(frames: List<Frameset>, videoId: String): List<TubeFrameGrid> =
    frames.asSequence().take(12).map { TubeFrameGrid(it, videoId) }
        .filter { it.usable() }.sortedWith(
            compareByDescending<TubeFrameGrid> { minOf(it.width * 9, it.height * 16) }
                .thenByDescending { it.width * it.height }
        ).distinctBy { it.width to it.height }.take(2).toList()

internal fun tubeFrameGrid(frames: List<Frameset>, videoId: String): TubeFrameGrid? =
    tubeFrameLevels(frames, videoId).firstOrNull()

@Composable
internal fun BindTubeFrames(session: NativeSession, frames: List<Frameset>) {
    if (!session.wantPreviews || session.live || frames.isEmpty()) return
    val levels = remember(session, frames) { tubeFrameLevels(frames,session.film.id) }
    var level by remember(levels) { mutableIntStateOf(0) }
    val grid = levels.getOrNull(level) ?: return
    val cache = remember(session, grid) { mutableStateMapOf<Int, ImageBitmap>() }
    DisposableEffect(session, grid) {
        val board = ChapterBoard { time, end ->
            grid.cell(time,end)?.let { cell ->
                cache[cell.page]?.let { image ->
                    ChapterFrame(image,IntOffset(cell.x,cell.y),IntSize(grid.width,grid.height))
                }
            }
        }
        session.board = board
        onDispose {
            if (session.board === board) session.board = null
            cache.clear()
        }
    }

    LaunchedEffect(session, grid) {
        val retryAt = mutableMapOf<Int, Long>()
        snapshotFlow {
            when (session.panel) {
                NativePanel.SEEK -> listOfNotNull(grid.cell(session.cursor)?.page)
                NativePanel.CHAPTERS -> grid.chapterPages(session.chapters,session.chapter,session.duration)
                else -> emptyList()
            }
        }.collectLatest { pages ->
            if (pages.isEmpty() || pages.all { cache.containsKey(it) }) return@collectLatest
            // Do not fetch intermediate pages while a remote button is held.
            delay(100)
            for (page in pages) {
                if (page in cache || SystemClock.elapsedRealtime() < (retryAt[page] ?: 0L)) continue
                val image = grid.url(page)?.let { url ->
                    chapterSheet(url, MAX_BYTES) { w, h -> grid.accepts(page,w,h) }
                }
                if (image == null) {
                    // A listed sheet can be absent or too large. Try one smaller level, with
                    // fresh page indices and timestamps, before giving up on the first frame.
                    if (cache.isEmpty() && level == 0 && levels.size > 1) {
                        level = 1
                        return@collectLatest
                    }
                    retryAt[page] = SystemClock.elapsedRealtime() + 30000
                    continue
                }
                if (cache.size >= SHEETS) cache.keys.firstOrNull { it !in pages }?.let { cache.remove(it) }
                cache[page] = image
            }
        }
    }
}
