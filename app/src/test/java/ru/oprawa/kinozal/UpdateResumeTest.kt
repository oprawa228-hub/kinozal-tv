package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class UpdateResumeTest {
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun anInstallerCallbackCannotVerifyAnUnchangedOrWrongApk() {
        assertEquals(UNKNOWN_INSTALL, installedUpdateResult(20,19,hash,hash))
        assertEquals(UNKNOWN_INSTALL, installedUpdateResult(20,21,hash,hash))
        assertEquals(UNKNOWN_INSTALL, installedUpdateResult(20,20,null,null))
        assertTrue(installedUpdateResult(20,20,hash,"1".repeat(64)).contains("отличается"))
        assertTrue(installedUpdateResult(20,20,hash,hash).contains("совпадает"))
    }

    @Test fun installerAndTargetMustBothBelongToThisApp() {
        assertTrue(ownsInstallSession("tv","tv","tv"))
        assertFalse(ownsInstallSession("tv","other","tv"))
        assertFalse(ownsInstallSession("tv","tv","other"))
        assertFalse(ownsInstallSession("tv",null,null))
    }

    private fun cached(block: suspend (File, File, StagedApk) -> Unit) {
        val directory = Files.createTempDirectory("update-cache").toFile()
        val file = File.createTempFile("kinozal-update-", ".apk", directory)
        try {
            file.writeText("abc")
            runBlocking { block(directory, file, StagedApk(file.name, 3, 21, hash)) }
        } finally {
            file.delete()
            directory.delete()
        }
    }

    @Test fun permissionReturnRehashesTheActualPrivateCopy() = cached { directory, file, apk ->
        assertEquals(file.canonicalFile, apk.recheck(directory))
        file.writeText("xyz")
        assertThrows(UpdateRejected::class.java) { runBlocking { apk.recheck(directory) } }
    }

    @Test fun lostOrTruncatedCopyRequiresANewCheck() = cached { directory, file, apk ->
        file.writeText("ab")
        assertThrows(UpdateRejected::class.java) { apk.source(directory) }
        assertTrue(file.delete())
        assertThrows(UpdateRejected::class.java) { apk.source(directory) }
    }

    @Test fun stalePathsAndInvalidMetadataCannotBeUsedForPermissionResume() = cached { directory, file, apk ->
        listOf(apk.copy(name = file.absolutePath),apk.copy(name = "../" + file.name),
            apk.copy(name = "other.apk"),apk.copy(code = -1),apk.copy(digest = "abc"),
            apk.copy(size = 0),apk.copy(size = Long.MAX_VALUE)).forEach {
            assertThrows(UpdateRejected::class.java) { it.source(directory) }
        }
    }

    @Test fun notEnoughSpaceBeforeTransferDoesNotReadTheSourceOrWriteAnyBytes() {
        val unread = object : InputStream() {
            override fun read(): Int = error("Must check storage before copying")
        }
        val output = ByteArrayOutputStream()
        val error = assertThrows(UpdateRejected::class.java) {
            runBlocking { copyUpdate(unread,output,128,127) }
        }
        assertTrue(error.message!!.contains("места"))
        assertEquals(0,output.size())
        assertThrows(UpdateRejected::class.java) { verifyUpdateSize(MAX_APK+1, Long.MAX_VALUE) }
    }

    @Test fun storageExhaustedAfterThePrecheckIsNotReportedAsANetworkFailure() {
        val sink = object : OutputStream() {
            override fun write(b: Int) { throw IOException("fsync",IOException("ENOSPC")) }
        }
        val error = assertThrows(IOException::class.java) {
            runBlocking { copyUpdate("abc".byteInputStream(),sink,3,100) }
        }
        assertTrue(updateError(error,true).contains("места"))
        assertTrue(updateError(IOException("EDQUOT"),false).contains("места"))
        assertTrue(updateError(IOException("socket closed"),true).contains("GitHub"))
    }

    @Test fun cancellationDuringABlockingReadDoesNotWriteOrPublishProgress() = runBlocking {
        val output = ByteArrayOutputStream()
        val task = launch {
            val ownJob = coroutineContext.job
            val input = object : InputStream() {
                override fun read() = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    ownJob.cancel()
                    b[off] = 123
                    return 1
                }
            }
            copyUpdate(input,output,1,1) { fail("Unexpected progress") }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(0,output.size())
    }

    @Test fun cancellingWhileWaitingForHeadersClosesWithoutOpeningTheBody() = runBlocking {
        var closed = false
        val task = launch {
            val ownJob = coroutineContext.job
            findGitHubUpdate(1) { address ->
                object : HttpURLConnection(URL(address)) {
                    override fun connect() {}
                    override fun usingProxy() = false
                    override fun disconnect() { closed = true }
                    override fun getResponseCode(): Int { ownJob.cancel(); return 200 }
                    override fun getInputStream(): InputStream = error("Cancelled")
                }
            }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertTrue(closed)
    }
}
