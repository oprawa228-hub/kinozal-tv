package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import javax.crypto.KeyGenerator

class SessionVaultTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val sample = "test-fixture/кино_+42=="

    private fun read(bytes: ByteArray, length: Long = bytes.size.toLong()) =
        DataInputStream(bytes.inputStream()).use { SessionRecord.read(it, length) }

    @Test fun roundTripUsesOnlyOneVersionedAuthenticatedRecord() {
        val record = SessionRecord.seal(sample, key)
        assertArrayEquals(byteArrayOf(0x4b, 0x5a, 1), record.copyOf(3))
        assertEquals(3 + 12 + sample.encodeToByteArray().size + 16, record.size)
        assertFalse(record.decodeToString().contains(sample))
        assertEquals(sample, SessionRecord.open(read(record), key))
    }

    @Test fun identicalValuesHaveIndependentRandomIvs() {
        val first = SessionRecord.seal(sample, key)
        val second = SessionRecord.seal(sample, key)
        assertFalse(first.copyOfRange(3,15).contentEquals(second.copyOfRange(3,15)))
        assertFalse(first.copyOfRange(15,first.size).contentEquals(second.copyOfRange(15,second.size)))
        assertEquals(sample, SessionRecord.open(second, key))
    }

    @Test fun wrongKeyAndCorruptionHaveTheSameRedactedError() {
        val record = SessionRecord.seal(sample, key)
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val failure = assertThrows(IOException::class.java) { SessionRecord.open(record,otherKey) }
        assertNull(failure.cause)
        assertFalse(failure.toString().contains(sample))
        for (index in listOf(0,2,3,14,15,record.lastIndex)) {
            val changed = record.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            val error = assertThrows(IOException::class.java) { SessionRecord.open(changed,key) }
            assertEquals(failure.message,error.message)
            assertNull(error.cause)
            assertEquals(0,error.suppressed.size)
        }
        assertEquals(sample, SessionRecord.open(record,key))
    }

    @Test fun rejectsTruncationConcatenationAndPlaintext() {
        val record = SessionRecord.seal(sample,key)
        val invalid = listOf(byteArrayOf(), sample.encodeToByteArray(), record.copyOf(15),
            record.copyOf(record.size - 1), record + 0.toByte(), record + record)
        for (corrupt in invalid) {
            assertThrows(IOException::class.java) { SessionRecord.open(corrupt,key) }
        }
    }

    @Test fun boundedInputRejectsInconsistentLengthBeforeDecryption() {
        val bytes = SessionRecord.seal(sample,key)
        for (badLength in listOf(-1L,0L,31L,Long.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { read(bytes,badLength) }
        }
        assertThrows(EOFException::class.java) { read(bytes,bytes.size + 1L) }
        assertThrows(IllegalStateException::class.java) { read(bytes,bytes.size - 1L) }
    }

    @Test fun malformedOrOversizedTokensCannotBeWritten() {
        for (value in listOf("", "   ", "a\nb", "\u0000", "a".repeat(16385), "я".repeat(8193))) {
            assertThrows(IllegalArgumentException::class.java) { SessionRecord.seal(value,key) }
        }
        val longest = "a".repeat(16384)
        assertEquals(longest,SessionRecord.open(read(SessionRecord.seal(longest,key)),key))
    }
}
