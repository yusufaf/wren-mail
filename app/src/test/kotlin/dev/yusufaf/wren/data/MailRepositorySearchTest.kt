@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.yusufaf.wren.data

import dev.yusufaf.wren.mailkit.Envelope
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UNDO_WINDOW_MS = 5_000L

class MailRepositorySearchTest {
    private val pendingOpDao = FakePendingOpDao()
    private val mail = FakeMailOperations().apply {
        onSearch = { listOf(envelope("2"), envelope("1")) }
    }

    private fun TestScope.repository() = newRepository(FakeInboxDao(), pendingOpDao, mail)

    private fun envelope(uid: String) =
        Envelope(uid, "sender", "subject", "date", unread = true, flagged = false)

    private fun MailRepository.uids() = searchResults.value?.envelopes?.map { it.uid }

    @Test
    fun `a queued delete is hidden from new results`() = runTest {
        pendingOpDao.insert(PendingOp(uid = "2", type = PendingOp.DELETE))
        val repository = repository()

        repository.search(TEST_ACCOUNT, "q")

        assertEquals(listOf("1"), repository.uids())
    }

    @Test
    fun `triage and opening a message update the results`() = runTest {
        val repository = repository()
        repository.search(TEST_ACCOUNT, "q")

        repository.setFlagged(TEST_ACCOUNT, "2", true)
        repository.fetchMessage(TEST_ACCOUNT, "2")
        repository.delete(TEST_ACCOUNT, "1")

        assertEquals(
            listOf(envelope("2").copy(flagged = true, unread = false)),
            repository.searchResults.value?.envelopes,
        )
    }

    @Test
    fun `an archived result leaves only after its undo window`() = runTest {
        val repository = repository()
        repository.search(TEST_ACCOUNT, "q")

        repository.archive(TEST_ACCOUNT, "1", UNDO_WINDOW_MS)
        repository.archive(TEST_ACCOUNT, "2", UNDO_WINDOW_MS)
        repository.undoArchive("2")
        assertEquals(listOf("2", "1"), repository.uids())
        advanceUntilIdle()

        assertEquals(listOf("2"), repository.uids())
        assertEquals(listOf("1"), mail.archived)
    }

    @Test
    fun `a slow search cannot replace a newer one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        mail.onSearch = { query ->
            if (query == "slow") gate.await()
            listOf(envelope(query))
        }
        val repository = repository()
        launch { repository.search(TEST_ACCOUNT, "slow") }
        runCurrent()

        repository.search(TEST_ACCOUNT, "new")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SearchResults("new", listOf(envelope("new"))), repository.searchResults.value)
    }

    @Test
    fun `a failed search throws and publishes nothing`() = runTest {
        mail.onSearch = { throw IOException("offline") }
        val repository = repository()

        val failure = runCatching { repository.search(TEST_ACCOUNT, "q") }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertNull(repository.searchResults.value)
    }
}
