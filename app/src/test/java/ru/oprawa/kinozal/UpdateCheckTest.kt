package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UpdateCheckTest {
    private fun identity(pkg: String = "test", signers: Set<String> = setOf("trusted"),
                         version: Long = 3, min: Int = 26) {
        verifyIdentity("test", pkg, 2, version, setOf("trusted"), signers, 36, min)
    }

    @Test fun exactIdentityAndNewerVersionAccepted() = identity()
    @Test fun rejectsDifferentPackage() {
        assertThrows(UpdateRejected::class.java) { identity(pkg = "other") }
    }
    @Test fun requiresExactNonEmptySignerSet() {
        for (invalid in listOf(emptySet(), setOf("other"), setOf("trusted", "extra"))) {
            assertThrows(UpdateRejected::class.java) { identity(signers = invalid) }
        }
        assertThrows(UpdateRejected::class.java) { verifyIdentity("x", "x", 2, 3, emptySet(), emptySet(), 36, 26) }
    }
    @Test fun rejectsEqualOlderAndFutureSdk() {
        assertThrows(UpdateRejected::class.java) { identity(version = 1) }
        assertThrows(UpdateRejected::class.java) { identity(version = 2) }
        assertThrows(UpdateRejected::class.java) { identity(min = 37) }
    }
    @Test fun accountsForSpaceWithoutOverflow() {
        verifySpace(50, 100, 2)
        assertThrows(UpdateRejected::class.java) { verifySpace(51, 100, 2) }
        assertThrows(UpdateRejected::class.java) { verifySpace(Long.MAX_VALUE, Long.MAX_VALUE, 2) }
    }
    @Test fun copyHashesTheWholeFile() {
        val output = ByteArrayOutputStream()
        val data = "abc".toByteArray()
        val (size, digest) = runBlocking { copyUpdate(data.inputStream(), output, -1, 3) }
        assertEquals(3L, size)
        assertArrayEquals(data, output.toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest)
        assertNotEquals(digest, runBlocking { copyUpdate("abd".byteInputStream(), null, 3, 3).second })
    }
    @Test fun rejectsTruncatedEmptyOverlongAndOversizedInput() {
        for ((bytes, declared, max) in listOf(Triple("abc", 4L, 10L), Triple("", -1L, 10L),
            Triple("abc", 2L, 10L), Triple("abc", -1L, 2L))) {
            assertThrows(UpdateRejected::class.java) {
                runBlocking { copyUpdate(bytes.byteInputStream(), null, declared, max) }
            }
        }
    }

    private fun zip(names: List<String>, check: (File) -> Unit) {
        val file = File.createTempFile("update-test", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { out ->
                for (name in names) {
                    out.putNextEntry(ZipEntry(name))
                    out.write("content".toByteArray())
                    out.closeEntry()
                }
            }
            check(file)
        } finally { file.delete() }
    }

    @Test fun rejectsPartialPackagesAndIncompatibleNativeCode() {
        zip(listOf("classes.dex")) { file ->
            assertThrows(UpdateRejected::class.java) { runBlocking { verifyArchive(file, setOf("arm64-v8a")) } }
        }
        zip(listOf("AndroidManifest.xml", "classes.dex", "lib/x86_64/libmovie.so")) { file ->
            assertThrows(UpdateRejected::class.java) { runBlocking { verifyArchive(file, setOf("arm64-v8a")) } }
            runBlocking { verifyArchive(file, setOf("x86_64")) }
        }
    }
}
