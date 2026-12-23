@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.yusufaf.wren.data

import dev.yusufaf.wren.mailkit.Envelope
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.thunderbird.core.common.exception.MessagingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun rejected() = MessagingException("NO [CANNOT] Archive is read-only", true)

private fun envelope(uid: String) = Envelope(uid, "s", "subj", "d", unread = true, flagged = false)

class MailRepositoryParkTest {

    private val inboxDao = FakeInboxDao()
    private val pendingOpDao = FakePendingOpDao()
    private val mail = FakeMailOperations()

    private suspend fun MailRepository.flushUntilParked() =
        repeat(PendingOp.MAX_ATTEMPTS) { flushPendingOps(TEST_ACCOUNT) }

    @Test
    fun `an op the server keeps rejecting stops being sent`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.ARCHIVE))

        repeat(PendingOp.MAX_ATTEMPTS + 2) { repository.flushPendingOps(TEST_ACCOUNT) }

        assertEquals(PendingOp.MAX_ATTEMPTS, mail.attempted.size)
        assertEquals(PendingOp.ARCHIVE, repository.failedActions.first()["1"]?.type)
    }

    @Test
    fun `connection failures never park an op`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = MessagingException("IO Error", IOException("Connection reset"))
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.ARCHIVE))

        repeat(PendingOp.MAX_ATTEMPTS + 2) {
            runCatching { repository.flushPendingOps(TEST_ACCOUNT) }
        }
        mail.failures.clear()
        repository.flushPendingOps(TEST_ACCOUNT)

        assertEquals(listOf("1"), mail.archived)
        assertTrue(repository.failedActions.first().isEmpty())
    }

    @Test
    fun `parking an archive outside a refresh brings the message back`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        mail.inbox = listOf(envelope("1"))
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.ARCHIVE))

        repository.flushUntilParked()

        assertEquals(setOf("1"), inboxDao.rows.keys)
        assertEquals(1, mail.fetchCalls)
    }

    @Test
    fun `refresh shows the server's state once an op is parked and fetches once`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        mail.inbox = listOf(envelope("1"))
        pendingOpDao.insert(
            PendingOp(uid = "1", type = PendingOp.ARCHIVE, attempts = PendingOp.MAX_ATTEMPTS - 1),
        )

        repository.refresh(TEST_ACCOUNT)

        assertEquals(setOf("1"), inboxDao.rows.keys)
        assertEquals(1, mail.fetchCalls)
    }

    @Test
    fun `a failed refetch after parking doesn't fail the flush`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        mail.fetchFailure = MessagingException("IO Error", IOException("Connection reset"))
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.ARCHIVE))
        pendingOpDao.insert(PendingOp(uid = "2", type = PendingOp.DELETE))

        repository.flushUntilParked()

        assertEquals(1, mail.fetchCalls)
        assertEquals(listOf("2"), mail.deleted)
    }

    @Test
    fun `the next flush refetches when the connection dropped after an op was parked`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        mail.failures["2"] = MessagingException("IO Error", IOException("Connection reset"))
        mail.inbox = listOf(envelope("1"))
        pendingOpDao.insert(
            PendingOp(uid = "1", type = PendingOp.ARCHIVE, attempts = PendingOp.MAX_ATTEMPTS - 1),
        )
        pendingOpDao.insert(PendingOp(uid = "2", type = PendingOp.DELETE))
        runCatching { repository.flushPendingOps(TEST_ACCOUNT) }
        mail.failures.remove("2")

        repeat(2) { repository.flushPendingOps(TEST_ACCOUNT) }

        assertEquals(setOf("1"), inboxDao.rows.keys)
        assertEquals(1, mail.fetchCalls)
    }

    @Test
    fun `later ops for a message are sent once the op ahead of them is parked`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.ARCHIVE))
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.SET_FLAGGED, value = true))

        repeat(PendingOp.MAX_ATTEMPTS - 1) { repository.flushPendingOps(TEST_ACCOUNT) }
        assertEquals(PendingOp.MAX_ATTEMPTS - 1, mail.attempted.size)
        repository.flushPendingOps(TEST_ACCOUNT)

        // The archive's last attempt, then the flag's first in the same flush.
        assertEquals(PendingOp.MAX_ATTEMPTS + 1, mail.attempted.size)
        assertEquals(1, pendingOpDao.ops.single { it.type == PendingOp.SET_FLAGGED }.attempts)
    }

    @Test
    fun `a new action on a message clears its failure`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.ARCHIVE))
        repository.flushUntilParked()
        mail.failures.clear()

        repository.setFlagged(TEST_ACCOUNT, "1", true)

        assertNull(repository.failedActions.first()["1"])
        assertTrue(pendingOpDao.ops.isEmpty())
    }

    @Test
    fun `an archive with an undo window clears the earlier failure`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        pendingOpDao.insert(
            PendingOp(uid = "1", type = PendingOp.ARCHIVE, attempts = PendingOp.MAX_ATTEMPTS),
        )

        repository.archive(TEST_ACCOUNT, "1", undoWindowMs = 5_000)

        assertNull(repository.failedActions.first()["1"])
        assertEquals(0, pendingOpDao.ops.single().attempts)
    }

    @Test
    fun `a delete replaces a stuck archive`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        repository.archive(TEST_ACCOUNT, "1")

        repository.delete(TEST_ACCOUNT, "1")

        assertEquals(listOf(PendingOp.DELETE), pendingOpDao.ops.map { it.type })
    }

    @Test
    fun `archiving again doesn't queue a duplicate`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = rejected()
        repository.archive(TEST_ACCOUNT, "1")

        repository.archive(TEST_ACCOUNT, "1")

        assertEquals(listOf(PendingOp.ARCHIVE), pendingOpDao.ops.map { it.type })
    }

    @Test
    fun `an archive keeps a flag queued before it`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = MessagingException("IO Error", IOException("Connection reset"))
        repository.setFlagged(TEST_ACCOUNT, "1", true)

        repository.archive(TEST_ACCOUNT, "1")

        assertEquals(
            listOf(PendingOp.SET_FLAGGED, PendingOp.ARCHIVE),
            pendingOpDao.ops.map { it.type },
        )
    }
}
