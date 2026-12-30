package dev.yusufaf.wren

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.navigation3.SwipeDismissableSceneStrategy
import com.fsck.k9.mail.ConnectionSecurity
import dev.yusufaf.wren.account.Account
import dev.yusufaf.wren.account.AccountStore
import dev.yusufaf.wren.data.MailRepository
import dev.yusufaf.wren.mailkit.ConnectionFailure
import dev.yusufaf.wren.mailkit.TrustExceptions
import dev.yusufaf.wren.mailkit.cleanSearchQuery
import dev.yusufaf.wren.mailkit.toConnectionFailure
import dev.yusufaf.wren.ui.AccountSetupScreen
import dev.yusufaf.wren.ui.InboxScreen
import dev.yusufaf.wren.ui.InboxState
import dev.yusufaf.wren.ui.MessageScreen
import dev.yusufaf.wren.ui.SearchScreen
import dev.yusufaf.wren.ui.TrustedCertificatesScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

class MainActivity : ComponentActivity() {
    // Not lifecycleScope: androidx.lifecycle:lifecycle-runtime-ktx isn't a
    // dependency here. Cancelled in onDestroy.
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as WrenApplication
        // Runs straight through unless there is a debug account to seed. Seeding must finish
        // before first composition, to avoid a race with the start-screen decision, but can't
        // block this thread: it may wait for a repository call that resumes here.
        activityScope.launch {
            seedAccountFromIntentForDebug(app, intent)
            setContent {
                MaterialTheme {
                    WrenApp(app.accountStore, app.repository, app.trustExceptions)
                }
            }
        }
    }

    // Backgrounded: drop the pooled IMAP connection rather than hold an idle
    // socket open while the watch sleeps. The next call reconnects lazily.
    // NonCancellable: onDestroy can follow onStop immediately and cancels
    // activityScope — without this, a release still waiting on the store's
    // mutex would be cancelled before it ran, defeating the whole point.
    override fun onStop() {
        super.onStop()
        val app = application as WrenApplication
        activityScope.launch {
            withContext(NonCancellable) {
                app.repository.releaseConnections()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        activityScope.cancel()
    }
}

/**
 * Debuggable builds only: seed the account from launch intent extras so
 * emulator testing doesn't require the on-watch keyboard, e.g.
 * `adb shell am start -n dev.yusufaf.wren/.MainActivity --es wren.host 10.0.2.2
 *  --ei wren.port 3143 --es wren.security NONE --es wren.username wren
 *  --es wren.password secret`
 */
private suspend fun ComponentActivity.seedAccountFromIntentForDebug(app: WrenApplication, intent: Intent?) {
    val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    if (!debuggable) return
    val host = intent?.getStringExtra("wren.host") ?: return
    val security = intent.getStringExtra("wren.security")
        ?.let { runCatching { ConnectionSecurity.valueOf(it) }.getOrNull() }
        ?: ConnectionSecurity.SSL_TLS_REQUIRED
    val account = Account(
        host = host,
        port = intent.getIntExtra("wren.port", Account.defaultPortFor(security)),
        security = security,
        username = intent.getStringExtra("wren.username") ?: "",
        password = intent.getStringExtra("wren.password") ?: "",
    )
    if (account.isComplete) app.repository.saveAccount(app.accountStore, account)
}

@Serializable
private data object InboxKey : NavKey

@Serializable
private data object SetupKey : NavKey

@Serializable
private data class SearchKey(val query: String) : NavKey

@Serializable
private data class MessageKey(val uid: String) : NavKey

@Serializable
private data object TrustedCertificatesKey : NavKey

/**
 * Below this age a return to the inbox renders the cache as-is rather than
 * re-hitting the network — otherwise every triage pop (archive/delete/mark
 * unread all leave the message screen) paid for a full sync on top of the
 * 15-minute background one. Becomes a setting later; hardcoded for now.
 */
private const val INBOX_STALE_AFTER_MS = 2 * 60 * 1000L

/** How long a swiped Archive can still be undone from the inbox row. */
private const val UNDO_WINDOW_MS = 5 * 1000L

@Composable
fun WrenApp(accountStore: AccountStore, repository: MailRepository, trustExceptions: TrustExceptions) {
    val backStack = rememberNavBackStack(InboxKey)
    var account by remember { mutableStateOf<Account?>(null) }
    var accountLoaded by remember { mutableStateOf(false) }
    val envelopes by repository.inbox.collectAsState(initial = null)
    val failedActions by repository.failedActions.collectAsState(initial = emptyMap())
    // The account a refresh is running for, or null when none is. Compared by identity, so a
    // refresh that outlives an account change can't report its outcome for the new account.
    var refreshingFor by remember { mutableStateOf<Account?>(null) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    // Set alongside refreshError when the failure was an untrusted certificate
    // the user can review. Plain remember: a certificate can't go in a Bundle.
    var untrustedCertificate by remember {
        mutableStateOf<ConnectionFailure.UntrustedCertificate?>(null)
    }
    var lastRefreshAt by remember { mutableStateOf(0L) }
    // Set when a listed message turned out to be missing. Separate from lastRefreshAt, which a
    // refresh already in flight would overwrite; cleared when a new refresh starts,
    // and set again if that refresh fails.
    var inboxOutdated by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        accountStore.account.collect { stored ->
            account = stored
            if (!accountLoaded) {
                accountLoaded = true
                if (stored == null) backStack.add(SetupKey)
            }
        }
    }

    fun refreshInbox(force: Boolean = true) {
        val current = account ?: return
        // A refresh for another mailbox may be stuck on its old server, so it doesn't block this one.
        // One for the same mailbox does, since a second fetch would be redundant; if the settings
        // changed meanwhile, it starts another when it ends.
        if (refreshingFor?.isSameMailbox(current.host, current.username) == true) return
        if (!force && !inboxOutdated && System.currentTimeMillis() - lastRefreshAt < INBOX_STALE_AFTER_MS) {
            // Cache is fresh enough to skip a full refetch, but a triage
            // action taken while offline still has a PendingOp waiting —
            // give it a chance to reach the server now, rather than making
            // it wait for the next stale window or the 15-minute worker.
            // Clearing refreshError here too: trusting the cache as fresh
            // enough to skip a refetch while still showing a stale error
            // banner from an earlier failed refresh would be self-contradictory.
            refreshError = null
            untrustedCertificate = null
            scope.launch { runCatching { repository.flushPendingOps(current) } }
            return
        }
        refreshingFor = current
        val wasOutdated = inboxOutdated
        inboxOutdated = false
        refreshError = null
        untrustedCertificate = null
        scope.launch {
            try {
                repository.refresh(current)
                if (refreshingFor !== current) return@launch
                if (account == current) lastRefreshAt = System.currentTimeMillis()
            } catch (e: Exception) {
                if (refreshingFor !== current) return@launch
                if (account == current) {
                    if (wasOutdated) inboxOutdated = true
                    val failure = e.toConnectionFailure(current)
                    refreshError = failure.message
                    untrustedCertificate = failure as? ConnectionFailure.UntrustedCertificate
                }
            }
            refreshingFor = null
            if (account != current) refreshInbox()
        }
    }

    // Refreshes on first load and whenever the account changes; a plain
    // return to the inbox (a triage pop or swipe-dismiss) only refreshes if
    // the cache has gone stale, since the cache already reflects the action
    // that sent us back here.
    val previousAccount = remember { mutableStateOf<Account?>(null) }
    LaunchedEffect(account, backStack.lastOrNull()) {
        if (account != null && backStack.lastOrNull() is InboxKey) {
            val accountChanged = previousAccount.value != account
            previousAccount.value = account
            // The last refresh was for the previous account, so it says nothing about this one.
            if (accountChanged) lastRefreshAt = 0L
            refreshInbox(force = accountChanged)
        }
    }

    fun archive(uid: String) {
        account?.let { current -> scope.launch { repository.archive(current, uid, UNDO_WINDOW_MS) } }
    }

    fun delete(uid: String) {
        account?.let { current -> scope.launch { repository.delete(current, uid) } }
    }

    fun setFlagged(uid: String, flagged: Boolean) {
        account?.let { current -> scope.launch { repository.setFlagged(current, uid, flagged) } }
    }

    fun undoArchive(uid: String) {
        account?.let { current -> repository.undoArchive(current, uid) }
    }

    fun setUnread(uid: String, unread: Boolean) {
        account?.let { current -> scope.launch { repository.setUnread(current, uid, unread) } }
    }

    AppScaffold(timeText = { TimeText() }) {
        NavDisplay(
            backStack = backStack,
            onBack = { backStack.removeLastOrNull() },
            sceneStrategy = SwipeDismissableSceneStrategy(),
            entryProvider = entryProvider {
                entry<InboxKey> {
                    InboxScreen(
                        state = InboxState(
                            envelopes,
                            refreshingFor != null,
                            refreshError,
                            untrustedCertificate,
                            failedActions,
                        ),
                        onRefresh = { refreshInbox(force = true) },
                        onOpenSettings = { backStack.add(SetupKey) },
                        onSearch = { text ->
                            cleanSearchQuery(text)?.let { query ->
                                repository.clearSearch()
                                backStack.add(SearchKey(query))
                            }
                        },
                        onOpenMessage = { uid -> backStack.add(MessageKey(uid)) },
                        onArchive = ::archive,
                        onUndoArchive = ::undoArchive,
                        onDelete = ::delete,
                        onSetFlagged = ::setFlagged,
                        onSetUnread = ::setUnread,
                        onTrustCertificate = { failure ->
                            scope.launch {
                                try {
                                    trustExceptions.accept(failure.host, failure.port, failure.certificate)
                                    untrustedCertificate = null
                                    refreshInbox(force = true)
                                } catch (e: Exception) {
                                    refreshError = "Couldn't save certificate: ${e.message ?: e}"
                                }
                            }
                        },
                    )
                }
                entry<SetupKey> {
                    AccountSetupScreen(
                        initial = account,
                        onValidateAndSave = { candidate ->
                            try {
                                repository.checkSettings(candidate)
                                repository.saveAccount(accountStore, candidate)
                                null
                            } catch (e: Exception) {
                                e.toConnectionFailure(candidate)
                            }
                        },
                        onTrustCertificate = { failure ->
                            try {
                                trustExceptions.accept(failure.host, failure.port, failure.certificate)
                                null
                            } catch (e: Exception) {
                                "Couldn't save certificate: ${e.message ?: e}"
                            }
                        },
                        onOpenTrustedCertificates = { backStack.add(TrustedCertificatesKey) },
                        onSaved = { backStack.removeLastOrNull() },
                    )
                }
                entry<TrustedCertificatesKey> {
                    TrustedCertificatesScreen(trustExceptions)
                }
                entry<SearchKey> { key ->
                    val current = account
                    if (current != null) {
                        SearchScreen(
                            account = current,
                            query = key.query,
                            repository = repository,
                            onChangeQuery = { query ->
                                repository.clearSearch()
                                backStack[backStack.lastIndex] = SearchKey(query)
                            },
                            onOpenMessage = { uid -> backStack.add(MessageKey(uid)) },
                            onArchive = ::archive,
                            onUndoArchive = ::undoArchive,
                            onDelete = ::delete,
                            onSetFlagged = ::setFlagged,
                            onSetUnread = ::setUnread,
                        )
                    }
                }
                entry<MessageKey> { key ->
                    val current = account
                    if (current != null) {
                        MessageScreen(
                            account = current,
                            uid = key.uid,
                            repository = repository,
                            onDone = { backStack.removeLastOrNull() },
                            onNotFound = { inboxOutdated = true },
                        )
                    }
                }
            },
        )
    }
}
