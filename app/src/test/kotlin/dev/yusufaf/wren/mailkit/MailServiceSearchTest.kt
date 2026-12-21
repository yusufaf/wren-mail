package dev.yusufaf.wren.mailkit

import com.fsck.k9.mail.store.imap.OpenMode
import kotlinx.coroutines.runBlocking
import net.thunderbird.core.common.mail.Flag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailServiceSearchTest {

    @Test
    fun `line breaks and control characters collapse to single spaces`() {
        assertEquals("a b c", cleanSearchQuery("  a\r\nb \t\u0000 c\n"))
        assertEquals("café \"x\"", cleanSearchQuery("café \"x\""))
        assertNull(cleanSearchQuery(" \r\n "))
    }

    @Test
    fun `searches headers read-only and skips deleted messages`() = runBlocking {
        val factory = RecordingStoreFactory()
        MailService(FakeSocketFactory, factory).searchInbox(TEST_ACCOUNT, "in\r\nvoice")

        assertEquals(
            listOf(SearchCall("in voice", setOf(Flag.DELETED), fullText = false, OpenMode.READ_ONLY)),
            factory.stores.single().script(INBOX).searches.toList(),
        )
    }

    @Test
    fun `fetches only the newest matches and keeps them newest first`() = runBlocking {
        val factory = RecordingStoreFactory { it.script(INBOX).searchMatches = listOf("9", "7", "3") }
        val found = MailService(FakeSocketFactory, factory).searchInbox(TEST_ACCOUNT, "invoice", limit = 2)

        assertEquals(listOf("9", "7"), found.map { it.uid })
        assertEquals(listOf("9", "7"), factory.stores.single().script(INBOX).fetchedUids.toList())
    }

    @Test
    fun `a blank query never reaches the server`() = runBlocking {
        val factory = RecordingStoreFactory()

        assertTrue(MailService(FakeSocketFactory, factory).searchInbox(TEST_ACCOUNT, " \n ").isEmpty())
        assertEquals(0, factory.createCalls)
    }
}
