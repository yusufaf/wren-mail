@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.yusufaf.wren.data

import com.fsck.k9.mail.ConnectionSecurity
import dev.yusufaf.wren.account.AccountStore
import dev.yusufaf.wren.account.FakePasswordCipher
import dev.yusufaf.wren.account.InMemoryDataStore
import dev.yusufaf.wren.mailkit.Envelope
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UNDO_WINDOW_MS = 5_000L

private val OLD = TEST_ACCOUNT
private val NEW = TEST_ACCOUNT.copy(host = "other.example.com", username = "bob")

class MailRepositoryAccountTest {
    private val inboxDao = FakeInboxDao()
    private val pendingOpDao = FakePendingOpDao()
    private val mail = FakeMailOperations()
    private val cipher = FakePasswordCipher()
    private val dataStore = InMemoryDataStore()
    private val store = AccountStore(dataStore, cipher)

    private suspend fun TestScope.repositoryWithOldAccount(): MailRepository {
        store.save(OLD) {}
        return newRepository(inboxDao, pendingOpDao, mail)
    }

    private fun envelope(uid: String) = Envelope(uid, "s", "subj", "d", unread = true, flagged = false)

    @Test
    fun `an op queued for one account is never sent to the next`() = runTest {
        val repository = repositoryWithOldAccount()
        seedRow(inboxDao, "1")
        mail.failures["42"] = IOException("offline")
        repository.delete(OLD, "42")
        pendingOpDao.insert(PendingOp(uid = "7", type = PendingOp.ARCHIVE, attempts = PendingOp.MAX_ATTEMPTS))
        mail.failures.clear()

        repository.saveAccount(store, NEW)

        assertTrue(inboxDao.rows.isEmpty())
        assertTrue(repository.failedActions.first().isEmpty())
        repository.refresh(NEW)
        assertEquals(listOf(OLD), mail.attemptedBy)
        assertEquals(NEW, store.account.first())
    }

    @Test
    fun `a password, port or security change keeps the queue and the inbox`() = runTest {
        for (changed in listOf(
            OLD.copy(password = "new"),
            OLD.copy(port = 993),
            OLD.copy(security = ConnectionSecurity.SSL_TLS_REQUIRED),
        )) {
            val repository = repositoryWithOldAccount()
            seedRow(inboxDao, "1")
            pendingOpDao.insert(PendingOp(uid = "42", type = PendingOp.DELETE))

            repository.saveAccount(store, changed)

            assertEquals(setOf("1"), inboxDao.rows.keys)
            repository.flushPendingOps(changed)
            assertEquals(changed, mail.attemptedBy.last())
            assertTrue(pendingOpDao.ops.isEmpty())
        }
        assertEquals(3, mail.deleted.size)
    }

    @Test
    fun `switching during a send neither waits for it nor sends the rest`() = runTest {
        val repository = repositoryWithOldAccount()
        val gate = CompletableDeferred<Unit>()
        mail.onAttempt = { if (it == OLD) gate.await() }
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.DELETE))
        pendingOpDao.insert(PendingOp(uid = "2", type = PendingOp.DELETE))
        val flush = launch { repository.flushPendingOps(OLD) }
        runCurrent()

        repository.saveAccount(store, NEW)
        repository.delete(NEW, "2")
        assertEquals(listOf(OLD, NEW), mail.attemptedBy)
        gate.complete(Unit)
        flush.join()

        assertEquals(listOf("1", "2"), mail.attempted)
    }

    @Test
    fun `a fetch for the old account doesn't fill the new inbox`() = runTest {
        val repository = repositoryWithOldAccount()
        val gate = CompletableDeferred<Unit>()
        mail.onFetch = { gate.await() }
        mail.inbox = listOf(envelope("1"))
        val refresh = launch { repository.refresh(OLD) }
        runCurrent()

        repository.saveAccount(store, NEW)
        gate.complete(Unit)
        refresh.join()

        assertTrue(inboxDao.rows.isEmpty())
    }

    @Test
    fun `an op sent for the old account doesn't change the new account's fetch`() = runTest {
        val repository = repositoryWithOldAccount()
        val sendGate = CompletableDeferred<Unit>()
        mail.onAttempt = { sendGate.await() }
        val delete = launch { repository.delete(OLD, "1") }
        runCurrent()
        repository.saveAccount(store, NEW)
        val fetchGate = CompletableDeferred<Unit>()
        mail.onFetch = { fetchGate.await() }
        mail.inbox = listOf(envelope("1"))
        val refresh = launch { repository.refresh(NEW) }
        runCurrent()

        sendGate.complete(Unit)
        delete.join()
        fetchGate.complete(Unit)
        refresh.join()

        assertEquals(setOf("1"), inboxDao.rows.keys)
    }

    @Test
    fun `an op sent for another account doesn't change a fetch that outlives two switches`() = runTest {
        val repository = repositoryWithOldAccount()
        val gate = CompletableDeferred<Unit>()
        mail.onFetch = { gate.await() }
        mail.inbox = listOf(envelope("1"))
        val refresh = launch { repository.refresh(OLD) }
        runCurrent()

        repository.saveAccount(store, NEW)
        repository.delete(NEW, "1")
        repository.saveAccount(store, OLD)
        gate.complete(Unit)
        refresh.join()

        assertEquals(setOf("1"), inboxDao.rows.keys)
    }

    @Test
    fun `an op sent after switching back applies to a fetch from before the switch`() = runTest {
        val repository = repositoryWithOldAccount()
        val gate = CompletableDeferred<Unit>()
        mail.onFetch = { gate.await() }
        mail.inbox = listOf(envelope("1"))
        val refresh = launch { repository.refresh(OLD) }
        runCurrent()

        // A new password is still the same mailbox.
        val back = OLD.copy(password = "new")
        repository.saveAccount(store, NEW)
        repository.saveAccount(store, back)
        repository.delete(back, "1")
        assertEquals(listOf("1"), mail.deleted)
        gate.complete(Unit)
        refresh.join()

        assertTrue(inboxDao.rows.isEmpty())
    }

    @Test
    fun `another account's newer fetch doesn't block one that outlives two switches`() = runTest {
        val repository = repositoryWithOldAccount()
        mail.inbox = listOf(envelope("1"))
        val gate = CompletableDeferred<Unit>()
        mail.onListed = { gate.await() }
        val refresh = launch { repository.refresh(OLD) }
        runCurrent()

        repository.saveAccount(store, NEW)
        mail.onListed = {}
        mail.inbox = listOf(envelope("2"))
        repository.refresh(NEW)
        repository.saveAccount(store, OLD)
        gate.complete(Unit)
        refresh.join()

        assertEquals(setOf("1"), inboxDao.rows.keys)
    }

    @Test
    fun `calls still holding the old account don't touch the new one`() = runTest {
        val repository = repositoryWithOldAccount()
        repository.saveAccount(store, NEW)
        seedRow(inboxDao, "1")
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.SET_FLAGGED, value = true))

        repository.refresh(OLD)
        repository.delete(OLD, "1")
        repository.archive(OLD, "1", UNDO_WINDOW_MS)
        repository.fetchMessage(OLD, "1")
        advanceUntilIdle()

        assertTrue(mail.attempted.isEmpty())
        assertEquals(0, mail.fetchCalls)
        assertEquals(listOf(PendingOp.SET_FLAGGED), pendingOpDao.ops.map { it.type })
        assertTrue(inboxDao.rows.getValue("1").unread)
    }

    @Test
    fun `an archive in its undo window is dropped by a switch`() = runTest {
        val repository = repositoryWithOldAccount()
        repository.archive(OLD, "1", UNDO_WINDOW_MS)

        repository.saveAccount(store, NEW)
        seedRow(inboxDao, "1")
        assertFalse(repository.undoArchive(OLD, "1"))
        advanceUntilIdle()

        assertTrue(mail.attempted.isEmpty())
        assertEquals(setOf("1"), inboxDao.rows.keys)
    }

    @Test
    fun `an undo overtaken by a switch doesn't drop the new account's op`() = runTest {
        val repository = repositoryWithOldAccount()
        // Never expires: virtual time runs ahead while the password is encrypted on another thread.
        repository.archive(OLD, "1", Long.MAX_VALUE)
        // The tap lands just before the switch, but its delete only runs after it.
        dataStore.onUpdate = { assertTrue(repository.undoArchive(OLD, "1")) }

        repository.saveAccount(store, NEW)
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.DELETE))
        advanceUntilIdle()

        assertEquals(listOf(PendingOp.DELETE), pendingOpDao.ops.map { it.type })
    }

    @Test
    fun `search results don't outlive a switch`() = runTest {
        val repository = repositoryWithOldAccount()
        mail.onSearch = { listOf(envelope("1")) }
        repository.search(OLD, "q")
        val gate = CompletableDeferred<Unit>()
        mail.onSearch = {
            gate.await()
            listOf(envelope("2"))
        }
        val search = launch { repository.search(OLD, "slow") }
        runCurrent()

        repository.saveAccount(store, NEW)
        assertNull(repository.searchResults.value)
        gate.complete(Unit)
        search.join()

        assertNull(repository.searchResults.value)
    }

    @Test
    fun `a failed save keeps the old account working with its queue`() = runTest {
        val repository = repositoryWithOldAccount()
        pendingOpDao.insert(PendingOp(uid = "1", type = PendingOp.DELETE))
        cipher.encryptFailure = GeneralSecurityException("fake")

        val thrown = runCatching { repository.saveAccount(store, NEW) }.exceptionOrNull()
        repository.flushPendingOps(OLD)

        assertTrue(thrown is GeneralSecurityException)
        assertEquals(listOf("1"), mail.deleted)
    }
}
