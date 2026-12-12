package ru.oprawa.kinozal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PreviewSixTest {
    private val fake = "test-example-session-id"
    @Test fun previousRecordDoesNotForceSignIn() {
        val old = SavedSession.decode(fake)
        assertNull(old.page)
        assertEquals(fake,old.encode())
        val branded = SavedSession.decode(SavedSession(fake,"27502").encode())
        assertEquals("27502",branded.page)
        assertEquals(fake,branded.refresh)
        assertFalse(branded.toString().contains(fake))
    }

    @Test fun badRecordsDoNotSupplyAHeader() {
        for(value in listOf("KZ2 abc $fake","KZ2 1 $fake\r\n","KZ2 00 $fake","KZ2 1 ", "KZ2 1 $fake extra","KZ2 1"))
            assertThrows(IllegalArgumentException::class.java) { SavedSession.decode(value) }
    }

    @Test fun televisionRequestsOriginalDirectoryLayout() {
        assertFalse(accountBody(JSONObject().put("browseId","FEsubscriptions")).has("subscriptionSettingsState"))
    }

    @Test fun directoryCanFallBackOnlyToValidSubscriptionAuthors() {
        val rows = listOf(beast,beast,lofi.copy(author=""),lofi.copy(channelId="tvtab:123"),
            nasa.copy(kind=Kind.CHANNEL),nasa.copy(youtube=false),nasa)
        assertEquals(listOf(beast.channelId,nasa.channelId),recentSubscriptionAuthors(rows).map { it.id })
    }
}
