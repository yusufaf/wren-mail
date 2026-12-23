package dev.yusufaf.wren.account

import com.fsck.k9.mail.ConnectionSecurity

/**
 * A single IMAP account. v1 supports exactly one, authenticated with a
 * username and (app) password — no OAuth.
 */
data class Account(
    val host: String,
    val port: Int,
    val security: ConnectionSecurity,
    val username: String,
    val password: String,
) {
    val isComplete: Boolean
        get() = host.isNotBlank() && port in 1..65535 && username.isNotBlank() && password.isNotEmpty()

    /**
     * Whether [host] and [username] name this account's mailbox. Message UIDs only
     * mean something within one mailbox; the other fields are just how to reach it.
     */
    fun isSameMailbox(host: String?, username: String?): Boolean =
        this.host.equals(host, ignoreCase = true) && this.username == username

    companion object {
        fun defaultPortFor(security: ConnectionSecurity): Int = when (security) {
            ConnectionSecurity.SSL_TLS_REQUIRED -> 993
            else -> 143
        }
    }
}
