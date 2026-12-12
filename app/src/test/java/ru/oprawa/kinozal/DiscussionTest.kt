package ru.oprawa.kinozal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscussionTest {
    @Test fun onlyKnownGuestEndpointsExposeComments() {
        val copy = Film("fmDvykGJqhs", "Video", "Author", youtube = false,
            stream = "https://tilvids.com/static/streaming-playlists/hls/4fba6221-c3e3-49c1-adf8-2202e47f9691/list.m3u8")
        assertTrue(canDiscuss(copy))
        assertEquals("4fba6221-c3e3-49c1-adf8-2202e47f9691", discussionPeerId(copy))
        assertFalse(canDiscuss(copy.copy(stream = copy.stream.replace("tilvids.com", "tilvids.com.example.org"))))
        assertFalse(canDiscuss(copy.copy(live = true)))
        assertFalse(canDiscuss(iceland))
        assertTrue(canDiscuss(beast))
        assertTrue(canDiscuss(beast.copy(short = true)))
        assertFalse(canDiscuss(beast.copy(id = "bad-id")))
        assertFalse(canDiscuss(beast.copy(kind = Kind.PLAYLIST)))
        assertFalse(canDiscuss(beast.copy(kind = Kind.CHANNEL)))
        assertFalse(canDiscuss(nasa))
    }

    @Test fun htmlIsReducedToInertText() {
        val raw = """<p><span><a href="https://example.com/">@Name</a></span> I&#39;m here<br />Hello &amp; welcome</p>
            <script>unsafe()</script><STYLE>body{display:none}</STYLE>"""
        assertEquals("@Name I'm here\nHello & welcome", plainComment(raw))
        assertEquals("Hello", plainComment("Hello<script>alert('bad')"))
        assertEquals("Я & 👍", plainComment("&#1071; &amp; &#x1F44D;&#xD800;"))
        assertEquals("&#39;", plainComment("&amp;#39;"))
    }

    private fun row(id: Int) = """{"id":$id,"text":"<p>Text</p>","account":{"name":"A","avatars":[{"fileUrl":"https://example.org/test"}]},"totalReplies":2,"createdAt":"2026-09-06T10:07:03.000Z"}"""

    @Test fun peerThreadsExcludeDeletedHeldAndDuplicates() {
        val body = JSONObject("""{"total":51,"data":[
            ${row(1)},${row(1)},{"isDeleted":true,"text":"deleted"},{"heldForReview":true,"text":"held"}
        ]}""")
        val page = peerComments(body, false, 0)
        val first = page.rows.single()
        assertEquals("1", first.id)
        assertEquals("Text", first.text)
        assertEquals("A", first.name)
        assertTrue(first.avatar.isEmpty())
        assertEquals(2, first.replies)
        assertTrue(first.date > 0)
        assertEquals(PeerOffset(50), page.next)
    }

    @Test fun repliesExcludeParentAndFlattenInReadingOrder() {
        val data = JSONObject("""{"comment":${row(1)},"children":[
          {"comment":${row(2)},"children":[{"comment":${row(3)}}]},
          {"comment":${row(4)}},{"comment":${row(3)}}]}""")
        val rows = peerComments(data, true, 0).rows
        assertEquals(listOf("2","3","4"), rows.map { it.id })
        assertTrue(rows.all { it.replies == 0 })
    }

}
