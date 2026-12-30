@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.yusufaf.wren.data

import dev.yusufaf.wren.mailkit.Envelope
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.core.common.exception.MessagingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailRepositoryRefreshTest {
    private val inboxDao = FakeInboxDao()
    private val pendingOpDao = FakePendingOpDao()
    private val mail = FakeMailOperations().apply {
        inbox = listOf(envelope("1"), envelope("2"))
    }

    private fun envelope(uid: String) =
        Envelope(uid, "sender", "subject", "date", unread = true, flagged = false)

    /** Starts a refresh whose fetch returns only once the returned gate completes. */
    private fun TestScope.startRefresh(repository: MailRepository): Pair<CompletableDeferred<Unit>, Job> {
        val gate = CompletableDeferred<Unit>()
        mail.onFetch = { gate.await() }
        val refresh = launch { repository.refresh(TEST_ACCOUNT) }
        runCurrent()
        return gate to refresh
    }

    @Test
    fun `a delete sent while the inbox is fetched stays applied`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, refresh) = startRefresh(repository)

        repository.delete(TEST_ACCOUNT, "1")
        assertEquals(listOf("1"), mail.deleted)
        assertTrue(pendingOpDao.ops.isEmpty())
        gate.complete(Unit)
        refresh.join()

        assertEquals(setOf("2"), inboxDao.rows.keys)
    }

    @Test
    fun `the latest flag and read changes sent while the inbox is fetched stay applied`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, refresh) = startRefresh(repository)

        repository.setFlagged(TEST_ACCOUNT, "1", false)
        repository.setFlagged(TEST_ACCOUNT, "1", true)
        repository.setUnread(TEST_ACCOUNT, "2", false)
        assertTrue(pendingOpDao.ops.isEmpty())
        gate.complete(Unit)
        refresh.join()

        assertTrue(inboxDao.rows.getValue("1").flagged)
        assertFalse(inboxDao.rows.getValue("2").unread)
    }

    @Test
    fun `a change still queued wins over an earlier one sent during the fetch`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, refresh) = startRefresh(repository)

        repository.setFlagged(TEST_ACCOUNT, "1", true)
        mail.failures["1"] = IOException("offline")
        repository.setFlagged(TEST_ACCOUNT, "1", false)
        gate.complete(Unit)
        refresh.join()

        assertEquals(listOf("1" to true), mail.flagged)
        assertFalse(inboxDao.rows.getValue("1").flagged)
    }

    @Test
    fun `a message opened while the inbox is fetched stays read`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, refresh) = startRefresh(repository)

        repository.fetchMessage(TEST_ACCOUNT, "1")
        gate.complete(Unit)
        refresh.join()

        assertFalse(inboxDao.rows.getValue("1").unread)
    }

    @Test
    fun `an action survives every fetch it overlaps`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (olderGate, older) = startRefresh(repository)
        val (newerGate, newer) = startRefresh(repository)

        repository.delete(TEST_ACCOUNT, "1")
        olderGate.complete(Unit)
        older.join()
        assertEquals(setOf("2"), inboxDao.rows.keys)
        newerGate.complete(Unit)
        newer.join()

        assertEquals(setOf("2"), inboxDao.rows.keys)
    }

    @Test
    fun `a delete sent during the refetch after parking stays applied`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        mail.failures["1"] = MessagingException("NO [CANNOT] Mailbox is read-only", true)
        pendingOpDao.insert(
            PendingOp(uid = "1", type = PendingOp.ARCHIVE, attempts = PendingOp.MAX_ATTEMPTS - 1),
        )
        val gate = CompletableDeferred<Unit>()
        mail.onFetch = { gate.await() }
        val flush = launch { repository.flushPendingOps(TEST_ACCOUNT) }
        runCurrent()

        repository.delete(TEST_ACCOUNT, "2")
        assertEquals(listOf("2"), mail.deleted)
        gate.complete(Unit)
        flush.join()

        assertEquals(1, mail.fetchCalls)
        assertEquals(setOf("1"), inboxDao.rows.keys)
    }

    @Test
    fun `an archive undone while the inbox is fetched isn't applied`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, refresh) = startRefresh(repository)

        repository.archive(TEST_ACCOUNT, "1", undoWindowMs = 5_000L)
        assertTrue(repository.undoArchive(TEST_ACCOUNT, "1"))
        runCurrent()
        gate.complete(Unit)
        refresh.join()

        assertEquals(setOf("1", "2"), inboxDao.rows.keys)
    }

    @Test
    fun `an action parked while the inbox is fetched isn't applied`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, refresh) = startRefresh(repository)
        mail.onFetch = { throw IOException("offline") }
        mail.failures["1"] = MessagingException("NO [CANNOT] Mailbox is read-only", true)

        repository.delete(TEST_ACCOUNT, "1")
        repeat(PendingOp.MAX_ATTEMPTS - 1) { repository.flushPendingOps(TEST_ACCOUNT) }
        assertTrue(pendingOpDao.ops.single().isParked)
        gate.complete(Unit)
        refresh.join()

        assertEquals(setOf("1", "2"), inboxDao.rows.keys)
    }

    @Test
    fun `a delete stays applied when the fetch ends just after it left the queue`() = runTest {
        val dao = HookedPendingOpDao(pendingOpDao)
        val repository = newRepository(inboxDao, dao, mail)
        val (gate, refresh) = startRefresh(repository)
        val leftQueue = CompletableDeferred<Unit>()
        dao.afterDelete = { leftQueue.await() }
        val delete = launch { repository.delete(TEST_ACCOUNT, "1") }
        runCurrent()

        assertTrue(pendingOpDao.ops.isEmpty())
        gate.complete(Unit)
        refresh.join()

        assertEquals(setOf("2"), inboxDao.rows.keys)
        leftQueue.complete(Unit)
        delete.join()
    }

    @Test
    fun `a delete accepted just before the fetch reads the queue stays applied`() = runTest {
        val dao = HookedPendingOpDao(pendingOpDao)
        val repository = newRepository(inboxDao, dao, mail)
        val (gate, refresh) = startRefresh(repository)
        val sendGate = CompletableDeferred<Unit>()
        mail.onAttempt = { sendGate.await() }
        val delete = launch { repository.delete(TEST_ACCOUNT, "1") }
        runCurrent()

        dao.beforeDue = {
            sendGate.complete(Unit)
            delete.join()
        }
        gate.complete(Unit)
        refresh.join()

        assertTrue(pendingOpDao.ops.isEmpty())
        assertEquals(setOf("2"), inboxDao.rows.keys)
    }

    @Test
    fun `an older list that arrives last doesn't replace a newer one`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val gate = CompletableDeferred<Unit>()
        mail.onListed = { gate.await() }
        val older = launch { repository.refresh(TEST_ACCOUNT) }
        runCurrent()
        mail.onListed = {}
        mail.inbox += envelope("3")
        repository.refresh(TEST_ACCOUNT)

        gate.complete(Unit)
        older.join()

        assertEquals(setOf("1", "2", "3"), inboxDao.rows.keys)
    }

    @Test
    fun `a fetch that started first but opened the inbox last is written`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val (gate, slowToConnect) = startRefresh(repository)
        mail.onFetch = {}
        repository.refresh(TEST_ACCOUNT)

        mail.inbox += envelope("3")
        gate.complete(Unit)
        slowToConnect.join()

        assertEquals(setOf("1", "2", "3"), inboxDao.rows.keys)
    }

    @Test
    fun `an older list is still written when the newer fetch fails`() = runTest {
        val repository = newRepository(inboxDao, pendingOpDao, mail)
        val gate = CompletableDeferred<Unit>()
        mail.onListed = { gate.await() }
        val older = launch { repository.refresh(TEST_ACCOUNT) }
        runCurrent()
        mail.onListed = { throw IOException("connection lost") }
        assertTrue(runCatching { repository.refresh(TEST_ACCOUNT) }.isFailure)

        gate.complete(Unit)
        older.join()

        assertEquals(setOf("1", "2"), inboxDao.rows.keys)
    }

    /** Runs a hook around the queue reads and deletes, to interleave a send with the end of a fetch. */
    private class HookedPendingOpDao(private val dao: PendingOpDao) : PendingOpDao by dao {
        var beforeDue: suspend () -> Unit = {}
        var afterDelete: suspend () -> Unit = {}

        override suspend fun due(now: Long): List<PendingOp> {
            beforeDue()
            return dao.due(now)
        }

        override suspend fun delete(id: Long) {
            dao.delete(id)
            afterDelete()
        }
    }
}
