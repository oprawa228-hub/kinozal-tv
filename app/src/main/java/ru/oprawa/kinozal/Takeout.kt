package ru.oprawa.kinozal

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

private const val CSV_LIMIT = 2 * 1024 * 1024
private const val ZIP_LIMIT = 64 * 1024 * 1024
private const val ENTRY_LIMIT = 2048
private const val ROW_LIMIT = 10000
private const val FORMAT = "Нужен список подписок YouTube из Google Takeout в формате CSV или ZIP."
private const val INVALID = "Не удалось прочитать список подписок. Проверьте формат CSV и кодировку UTF-8."
private const val EMPTY = "В файле нет подписок."
private const val LARGE = "Слишком большой файл. Выберите отдельный CSV подписок размером до 2 МБ."
private const val ARCHIVE = "Архив повреждён или имеет неподдерживаемый формат. Выберите отдельный CSV подписок."

private class TakeoutError(message: String) : IllegalArgumentException(message)
internal fun errorForImport(error: IllegalArgumentException): String =
    if(error is TakeoutError) error.message ?: INVALID else INVALID

private fun reject(message: String = INVALID): Nothing = throw TakeoutError(message)
private fun checkImport() {
    if (Thread.currentThread().isInterrupted) throw CancellationException()
}

/** Blocking, local-only import. The caller owns the input stream and commits the complete result. */
internal fun readTakeout(input: InputStream): List<Film> {
    var zipped = false
    try {
        val source = BufferedInputStream(input)
        source.mark(2)
        zipped = source.read() == 'P'.code && source.read() == 'K'.code
        source.reset()
        val csv = if (zipped) subscriptionsFile(source) else {
            val bytes = ByteArrayOutputStream()
            transfer(source, ByteArray(8192), CSV_LIMIT, bytes)
            bytes.toByteArray()
        }
        return parseSubscriptions(csv.decodeToString(throwOnInvalidSequence = true))
    } catch (e: TakeoutError) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Provider and ZIP exceptions may contain a private path, text or URI.
        checkImport()
        reject(if (zipped) ARCHIVE else INVALID)
    }
}

// Read even unrelated entries ourselves. ZipInputStream.closeEntry() would inflate them
// without charging their uncompressed size against the archive budget.
private fun transfer(source: InputStream, buffer: ByteArray, limit: Int, out: ByteArrayOutputStream?): Int {
    var total = 0
    while (true) {
        checkImport()
        val count = source.read(buffer, 0, buffer.size)
        if (count < 0) return total
        if (count == 0) reject()
        total += count
        if (total > limit) reject(LARGE)
        out?.write(buffer, 0, count)
    }
}

private val subscriptionNames = setOf("subscriptions.csv", "подписки.csv", "список подписок.csv")

private fun subscriptionsFile(source: InputStream): ByteArray {
    val archive = ArchiveInput(source)
    val buffer = ByteArray(8192)
    var result: ByteArrayOutputStream? = null
    var entries = 0
    var remaining = ZIP_LIMIT
    ZipInputStream(archive).use { zip ->
        while (true) {
            checkImport()
            val entry = zip.nextEntry ?: break
            if (++entries > ENTRY_LIMIT || entry.size > remaining || entry.name.length > 1024) reject(LARGE)
            val path = entry.name.replace('\\', '/')
            if (path.startsWith('/') || ':' in path || path.any { it.isISOControl() } ||
                path.split('/').any { it == ".." || it == "." }) reject(ARCHIVE)
            val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
            val target = !entry.isDirectory && name in subscriptionNames
            if (target && result != null) reject("В архиве несколько списков подписок. Выберите нужный CSV.")
            val out = if (target) ByteArrayOutputStream().also { result = it } else null
            val limit = if (target) minOf(remaining, CSV_LIMIT) else remaining
            remaining -= transfer(zip, buffer, limit, out)
            zip.closeEntry()
        }
        transfer(archive, buffer, ZIP_LIMIT, null)
        archive.checkDirectory(entries)
    }
    return result?.toByteArray() ?: reject("В архиве нет файла subscriptions.csv или «Подписки.csv».")
}

// ZipInputStream otherwise accepts a truncated ZIP ending after the last local entry.
// Keep only the maximum possible end-of-central-directory record including its comment.
private class ArchiveInput(source: InputStream) : FilterInputStream(source) {
    private val tail = ByteArray(22 + 65535)
    private var total = 0
    private val single = ByteArray(1)

    override fun close() = Unit
    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        checkImport()
        val count = super.read(b, off, len)
        if (count <= 0) return count
        if (total + count > ZIP_LIMIT) reject(LARGE)
        var copied = 0
        while (copied < count) {
            val start = total % tail.size
            val n = minOf(count - copied, tail.size - start)
            b.copyInto(tail, start, off + copied, off + copied + n)
            copied += n
            total += n
        }
        return count
    }

    private fun byte(at: Int) = tail[at % tail.size].toInt() and 255
    private fun word(at: Int) = byte(at) + (byte(at + 1) shl 8)
    private fun unsigned(at: Int) = word(at).toLong() + (word(at + 2).toLong() shl 16)

    fun checkDirectory(entries: Int) {
        for (at in total - 22 downTo maxOf(0, total - tail.size)) {
            if (byte(at) != 0x50 || unsigned(at) != 0x06054b50L || at + 22 + word(at + 20) != total) continue
            if (unsigned(at + 4) == 0L && word(at + 8) == entries && word(at + 10) == entries &&
                unsigned(at + 12) >= 46L * entries && unsigned(at + 12) + unsigned(at + 16) == at.toLong()) return
        }
        reject(ARCHIVE)
    }
}

private val channelCode = Regex("UC[A-Za-z0-9_-]{22}")
private val channelLink = Regex("https://(?:(?:www|m|music)\\.)?youtube\\.com/channel/(UC[A-Za-z0-9_-]{22})/?")
private val whiteSpace = Regex("\\s+")

private class SubscriptionColumns(header: List<String>) {
    private val columns = header.map { field -> field.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) }
    private fun column(vararg names: String): Int {
        val matches = columns.indices.filter { columns[it] in names }
        if (matches.size > 1) reject(FORMAT)
        return matches.singleOrNull() ?: -1
    }
    private val code = column("channelid", "idканала", "идентификаторканала", "идканала")
    private val url = column("channelurl", "urlканала", "urlадресканала", "адресканала", "ссылканаканал")
    private val title = column("channeltitle", "channelname", "названиеканала", "имяканала", "наименованиеканала")

    init {
        if (title < 0 || (code < 0 && url < 0)) reject(FORMAT)
    }

    fun channel(row: List<String>): Film {
        if (row.size != columns.size) reject()
        val id = row.getOrNull(code).orEmpty()
        if (id.isNotEmpty() && !channelCode.matches(id)) reject()
        val link = row.getOrNull(url).orEmpty()
        val linked = if (link.isEmpty()) "" else channelLink.matchEntire(link)?.groupValues?.get(1) ?: reject()
        if (id.isNotEmpty() && linked.isNotEmpty() && id != linked) reject()
        val key = id.ifEmpty { linked }.ifEmpty { reject() }
        val name = row[title].replace(whiteSpace, " ").ifBlank { key }
        if (name.length > 256) reject()
        return Film(key, name, name, kind = Kind.CHANNEL)
    }
}

private fun parseSubscriptions(csv: String): List<Film> {
    val channels = linkedMapOf<String, Film>()
    var header: SubscriptionColumns? = null
    val row = ArrayList<String>(3)
    val field = StringBuilder()
    var separator: Char? = null
    var quoted = false
    var closed = false
    var rows = 0
    var i = if (csv.startsWith('\uFEFF')) 1 else 0
    while (i <= csv.length) {
        if (i % 4096 == 0) checkImport()
        val c = if (i == csv.length) '\n' else csv[i]
        i++
        if ((c.isISOControl() && c !in "\r\n\t") || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069') reject()
        if (field.length > 4096) reject(LARGE)
        if (quoted) {
            if (c != '"') field.append(c)
            else if (csv.getOrNull(i) == '"') { field.append('"'); i++ }
            else { quoted = false; closed = true }
            continue
        }
        if (separator == null && c in ",;\t") separator = c
        when {
            c == separator || c == '\n' || c == '\r' -> {
                if (row.size >= 16) reject()
                row.add(field.toString().trim())
                field.clear()
                closed = false
                if (c == separator) continue
                if (c == '\r' && csv.getOrNull(i) == '\n') i++
                if (row.size > 1 || row.first().isNotEmpty()) {
                    val schema = header
                    if (schema == null) header = SubscriptionColumns(row)
                    else {
                        if (++rows > ROW_LIMIT) reject(LARGE)
                        val channel = schema.channel(row)
                        channels.putIfAbsent(channel.id, channel)
                    }
                }
                row.clear()
            }
            closed -> if (!c.isWhitespace()) reject()
            c == '"' -> {
                if (field.isNotBlank()) reject()
                field.clear()
                quoted = true
            }
            else -> field.append(c)
        }
    }
    if (quoted) reject()
    if (channels.isEmpty()) reject(EMPTY)
    return channels.values.toList()
}
