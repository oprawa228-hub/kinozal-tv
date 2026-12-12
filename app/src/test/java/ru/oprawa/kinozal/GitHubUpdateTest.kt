package ru.oprawa.kinozal

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class GitHubUpdateTest {
    private val name = "2.3.4-preview.5"
    private val url = "https://github.com/oprawa228-hub/kinozal-tv/releases/download/v$name/KinozalTV-$name.apk"
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val json = """{"versionCode":82,"versionName":"$name","url":"$url","sha256":"$hash","size":3}"""
    private val asset = "https://release-assets.githubusercontent.com/github-production-release-asset/123/abc-123?sp=r&v=1"

    private class Reply(
        address: String, private val status: Int = 200, private val body: String = "",
        private val location: String? = null, private val length: Long = body.toByteArray().size.toLong()
    ) : HttpURLConnection(URL(address)) {
        var closed = false
        var opened = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(key: String) = if (key == "Location") location else null
        override fun getContentLengthLong(): Long = length
        override fun getInputStream(): InputStream {
            opened = true
            return body.byteInputStream()
        }
    }

    @Test fun checkingIndexOnlyRequestsMetadataAndRequiresAnUpgrade() = runBlocking {
        for (installed in listOf(81L, 82L, 100L)) {
            val requests = mutableListOf<Reply>()
            val next = findGitHubUpdate(installed) { address ->
                assertEquals("https://raw.githubusercontent.com/oprawa228-hub/kinozal-tv/main/update.json", address)
                Reply(address, body = "\uFEFF" + json.replace(hash, hash.uppercase())).also { requests.add(it) }
            }
            assertTrue(requests.single().closed)
            assertFalse(requests.single().instanceFollowRedirects)
            if (installed < 82L) {
                assertEquals(82L, next!!.code)
                assertEquals(hash, next.digest)
                assertEquals(name, next.name)
                assertEquals(url, next.url)
            } else assertNull(next)
        }
    }

    @Test fun acceptsOnlyTheBrandedOrLegacyNameAtTheSameRepositoryAndVersion() {
        val renamed = url.replace("KinozalTV-","OprawaTube-")
        assertEquals(renamed,GitHubUpdate.parse(json.replace(url,renamed)).url)
        assertEquals(url,GitHubUpdate.parse(json).url)
        for(bad in listOf("oprawatube","OprawaTube/..","OprawaTube.apk","Kinozal","OprawaTube2")) {
            assertThrows(UpdateRejected::class.java) { GitHubUpdate.parse(json.replace("KinozalTV-",bad+"-")) }
        }
    }

    @Test fun onlyExactVersionedPreviewAssetOfThisRepoIsAccepted() {
        for (bad in listOf(url.replace("https", "http"), url.replace("github.com", "github.com.evil.example"),
            url.replace("kinozal-tv", "foreign"), url.replace("github.com", "other@github.com"),
            url.replace("/v$name/", "/latest/"), url.replace(".apk", ".zip"), "$url?test=1", "$url#fragment")) {
            assertThrows(UpdateRejected::class.java) { GitHubUpdate.parse(json.replace(url, bad)) }
        }
        for (bad in listOf("../main", "latest", "1.2.3", "2.3.4-beta.2", "2.3.4-preview.3?x=1")) {
            assertThrows(UpdateRejected::class.java) { GitHubUpdate.parse(json.replace(name, bad)) }
        }
    }

    @Test fun malformedHashesInvalidNumbersAndOversizedIndexAreRejected() {
        val invalid = listOf("{}", "null", json.replace(hash, "xyz"), json.replace(hash, "f".repeat(63)),
            json.replace(":82", ":0"), json.replace(":82", ":2147483648"), json.replace(":82", ":\"82\""),
            json.replace(":3}", ":3.1}"), json.replace(":3}", ":-1}"), json.replace(":3}", ":999999999}"))
        for (body in invalid) assertThrows(UpdateRejected::class.java) { GitHubUpdate.parse(body) }
        assertThrows(UpdateRejected::class.java) {
            runBlocking { findGitHubUpdate(1L) { Reply(it, body = " ".repeat(17000) + json, length = -1) } }
        }
    }

    @Test fun onlySignedAssetHostsAndProductionReleasePathsAreAccepted() {
        assertTrue(validAssetRedirect(asset))
        assertTrue(validAssetRedirect(asset.replace("release-assets.", "objects.")))
        for (bad in listOf(url, asset.replace("https", "http"), asset.replace("https://", "https://x@"),
            asset.replace(".com/", ".com:8443/"), asset.replace(".com/", ".com.evil.example/"),
            asset.replace("release-assets.", "other."), asset.replace("/123/", "/../"),
            asset.replace("/123/", "/%2E%2E/"), "$asset#fragment", "/relative/path")) {
            assertFalse(validAssetRedirect(bad))
        }
    }

    @Test fun releaseMayRedirectButMetadataCannot() {
        val release = GitHubUpdate.parse(json)
        val replies = mutableListOf<Reply>()
        val downloaded = runBlocking {
            readGitHub(release, { address ->
                val reply = if (address == url) Reply(address, 302, location = asset)
                    else Reply(address, body = "abc", length = -1)
                replies += reply
                reply
            }) { copyUpdate(it, null, release.size, release.size) }
        }
        assertEquals(listOf(url, asset), replies.map { it.url.toString() })
        assertTrue(replies.all { it.closed && !it.instanceFollowRedirects })
        assertFalse(replies.first().opened)
        release.verifyBytes(downloaded.first, downloaded.second)
        assertThrows(UpdateRejected::class.java) {
            runBlocking { findGitHubUpdate(1L) { Reply(it, 302, location = asset) } }
        }
    }

    @Test fun repeatedRedirectsStatusErrorsAndWrongLengthNeverReadApk() {
        val release = GitHubUpdate.parse(json)
        for (status in listOf(200, 206, 302, 404, 503)) {
            val replies = mutableListOf<Reply>()
            assertThrows(UpdateRejected::class.java) {
                runBlocking {
                    readGitHub(release, { address ->
                        Reply(address, status, "abcd", asset).also { replies.add(it) }
                    }) { fail() }
                }
            }
            assertEquals(if (status == 302) 4 else 1, replies.size)
            assertTrue(replies.all { it.closed && !it.opened })
        }
    }

    @Test fun manifestMustMatchDownloadedBytesAndTheInspectedPackage() {
        val release = GitHubUpdate.parse(json)
        val apk = CheckedUpdate(File("test.apk"), 82L, name, 3L, hash)
        release.verifyPackage(apk)
        for (mismatch in listOf(apk.copy(size = 2L), apk.copy(digest = "f".repeat(64)),
            apk.copy(code = 83), apk.copy(name = "2.3.4-preview.6"))) {
            assertThrows(UpdateRejected::class.java) { release.verifyPackage(mismatch) }
        }
    }
}
