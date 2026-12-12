package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TakeoutTest {
    private val first = "UC" + "A".repeat(20) + "_-"
    private val second = "UC" + "b".repeat(22)
    private val header = "Channel Id,Channel Url,Channel Title"
    private val csv = "$header\r\n$first,https://www.youtube.com/channel/$first,Первый"
    private fun read(text: String) = readTakeout(text.byteInputStream())
    private fun invalid(bytes: ByteArray): String {
        val error = assertThrows(IllegalArgumentException::class.java) { readTakeout(bytes.inputStream()) }
        assertNull(error.cause)
        return error.message.orEmpty().also {
            assertTrue(it.isNotBlank())
            assertFalse(it.contains(first) || it.contains("private-data"))
        }
    }
    private fun invalid(text: String) = invalid(text.toByteArray())

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { archive ->
            archive.setComment("Пример")
            for ((path, text) in entries) {
                archive.putNextEntry(ZipEntry(path))
                archive.write(text.toByteArray())
                archive.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun bomQuotesLineBreaksAndDuplicatesKeepFirstTitleAndOrder() {
        val films = read("\uFEFF$header\r\n\r\n" +
            "\"$first\",\"https://www.youtube.com/channel/$first\",\"Канал, \"\"Лето\"\"\r\n📺\"\r\n" +
            "$second,,Второй\r\n$first,,Дубликат")
        assertEquals(listOf(first, second), films.map { it.id })
        val title = "Канал, \"Лето\" 📺"
        assertEquals(Film(first, title, title, kind = Kind.CHANNEL), films.first())
        assertEquals("Второй", films.last().title)
    }

    @Test fun russianColumnsCanBeReorderedAndSeparatedBySemicolons() {
        val rows = read("\"Название канала\";URL-адрес канала;Идентификатор канала\n" +
            "\"Тест; мультфильмы\";https://youtube.com/channel/$first/;$first\n")
        assertEquals(first, rows.single().id)
        assertEquals("Тест; мультфильмы", rows.single().title)
    }

    @Test fun tabSeparatedUrlCanSupplyMissingCodeButIsNeverStored() {
        val film = read("Channel URL\tChannel Title\nhttps://www.youtube.com/channel/$second\tКино").single()
        assertEquals(Film(second, "Кино", "Кино", kind = Kind.CHANNEL), film)
    }

    @Test fun rawChannelIdAndEmptyTitleRemainUsable() {
        val channel = read("ID канала,Название канала\n$first,").single()
        assertEquals(first, channel.title)
        assertEquals(first, channel.id)
    }

    @Test fun russianArchivePathSkipsHistoryDirectoriesAndNonSubscriptions() {
        val path = "Takeout/YouTube и YouTube Music/подписки/"
        val archive = zip(
            "Takeout/" to "",
            "Takeout/история.csv" to "private-data",
            path to "",
            (path + "Подписки.CSV") to csv,
            "Takeout/other/subscriptions.csv.txt" to csv
        )
        assertEquals(read(csv), readTakeout(archive.inputStream()))
    }

    @Test fun englishExportWorksWithShortNonSeekableReadsAndLongArchive() {
        val noise = ByteArray(100000).also { java.util.Random(23).nextBytes(it) }.decodeToString()
        val archive = zip(
            "Takeout/notes.txt" to noise,
            "Takeout/YouTube and YouTube Music/subscriptions/subscriptions.csv" to csv
        )
        assertTrue(archive.size > 65557)
        val stream = object : ByteArrayInputStream(archive) {
            override fun markSupported() = false
            override fun reset(): Unit = error("Not seekable")
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(37, len))
            override fun close(): Unit = error("Stream belongs to caller")
        }
        assertEquals(read(csv), readTakeout(stream))
    }

    @Test fun rejectsOtherFilesEmptyListsAndBrokenUtf8() {
        assertTrue(invalid(" \r\n").contains("нет подписок"))
        assertTrue(invalid("$header\n").contains("нет подписок"))
        assertTrue(invalid("Name,Info\nprivate-data,anything").contains("Takeout"))
        invalid("Channel Id,Channel Id,Channel Title\n$first,$first,private-data")
        invalid(csv.toByteArray() + byteArrayOf(0xc3.toByte(), 0x28))
        invalid(zip("Takeout/watch-history.csv" to csv))
    }

    @Test fun malformedRowsAbortTheWholeImport() {
        for (row in listOf(
            "private-data,,Ошибка", "$second,Пропущен столбец", "$second,,Канал,Лишнее",
            "$second,,\"Незакрытые кавычки", "$second,,\"Канал\"текст", "$second,,Ка\"нал",
            "$second,,Канал\u0000", "$second,,Канал\u202e", ",,Без ID"
        )) invalid("$csv\n$row")
    }

    @Test fun rejectsUntrustedAndMismatchedLinks() {
        for (link in listOf(
            "https://youtube.com/channel/$second", "https://www.youtube.com.evil.invalid/channel/$first",
            "https://private-data@www.youtube.com/channel/$first", "file:///channel/$first",
            "https://www.youtube.com/channel/$first/../$second", "https://youtube.com/watch?v=private-data"
        )) invalid("$header\n$first,$link,Кино")
    }

    @Test fun unsafePathsAndDifferentSubscriptionFilesAreRejected() {
        for (name in listOf("../subscriptions.csv", "/subscriptions.csv", "Takeout\\..\\subscriptions.csv",
                "C:\\subscriptions.csv", "private-data/../note.txt")) {
            invalid(zip(name to csv))
        }
        invalid(zip("A/subscriptions.csv" to csv, "B/подписки.csv" to csv))
    }

    @Test fun corruptOrTruncatedArchiveDoesNotCommitReadablePrefix() {
        val archive = zip("subscriptions.csv" to csv)
        invalid(archive.copyOf(archive.size - 1))
        invalid(archive.copyOf(archive.size / 2))
        invalid(byteArrayOf(80, 75, 3, 4))
        archive[30 + "subscriptions.csv".length + 2] = 0
        invalid(archive)
    }

    @Test fun limitsApplyToPlainAndCompressedCsv() {
        val oversized = "$csv\n" + " ".repeat(2 * 1024 * 1024)
        assertTrue(invalid(oversized).contains("большой"))
        assertTrue(invalid(zip("subscriptions.csv" to oversized)).contains("большой"))
        assertTrue(invalid("$csv\n" + "$second,,Повтор\n".repeat(10000)).contains("большой"))
    }

    @Test fun inflationOfUnrelatedEntriesIsAlsoBounded() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { archive ->
            archive.putNextEntry(ZipEntry("subscriptions.csv"))
            archive.write(csv.toByteArray())
            archive.closeEntry()
            archive.putNextEntry(ZipEntry("other.bin"))
            val block = ByteArray(65536)
            repeat(1024) { archive.write(block) }
            archive.closeEntry()
        }
        assertTrue(invalid(out.toByteArray()).contains("большой"))
    }

    @Test fun providerErrorsAreSanitized() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("private-data")
        }
        val error = assertThrows(IllegalArgumentException::class.java) { readTakeout(broken) }
        assertFalse(error.message.orEmpty().contains("private-data"))
        assertNull(error.cause)
    }
}
