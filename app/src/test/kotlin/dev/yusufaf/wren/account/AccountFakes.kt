package dev.yusufaf.wren.account

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In-memory `DataStore<Preferences>`: writes are serialized like the real one and re-emit `data`. */
internal class InMemoryDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    private val mutex = Mutex()
    var onUpdate: () -> Unit = {}

    override val data: Flow<Preferences> get() = state

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        mutex.withLock {
            onUpdate()
            transform(state.value).also { state.value = it }
        }
}

/** XORs each byte with a constant and uses a fixed IV, so tests can predict and corrupt it. */
internal class FakePasswordCipher : PasswordCipher {
    var encryptFailure: Exception? = null
    var decryptFailure: Exception? = null

    override fun encrypt(plaintext: String): EncryptedPassword {
        encryptFailure?.let { throw it }
        return EncryptedPassword(xor(plaintext.toByteArray(Charsets.UTF_8)), IV.copyOf())
    }

    override fun decrypt(encrypted: EncryptedPassword): String {
        decryptFailure?.let { throw it }
        if (!encrypted.iv.contentEquals(IV)) throw PasswordUnrecoverableException("fake")
        return String(xor(encrypted.ciphertext), Charsets.UTF_8)
    }

    private fun xor(bytes: ByteArray) = ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5A).toByte() }

    private companion object {
        val IV = byteArrayOf(1, 2, 3)
    }
}
