package dev.yusufaf.wren.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListHeaderDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.yusufaf.wren.account.Account
import dev.yusufaf.wren.data.MailRepository
import dev.yusufaf.wren.mailkit.ConnectionFailure
import dev.yusufaf.wren.mailkit.Envelope
import dev.yusufaf.wren.mailkit.cleanSearchQuery
import dev.yusufaf.wren.mailkit.isConnectionLevel
import dev.yusufaf.wren.mailkit.toConnectionFailure
import kotlinx.coroutines.CancellationException

/**
 * Server-side inbox search. Results live in [MailRepository.searchResults], so
 * coming back from a message shows the same list, minus anything triaged there,
 * without searching again.
 */
@Composable
fun SearchScreen(
    account: Account,
    query: String,
    repository: MailRepository,
    onChangeQuery: (String) -> Unit,
    onOpenMessage: (String) -> Unit,
    onArchive: (String) -> Unit,
    onUndoArchive: (String) -> Unit,
    onDelete: (String) -> Unit,
    onSetFlagged: (String, Boolean) -> Unit,
    onSetUnread: (String, Boolean) -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val failedActions by repository.failedActions.collectAsState(initial = emptyMap())
    val latest by repository.searchResults.collectAsState()
    val envelopes = latest?.takeIf { it.query == query }?.envelopes
    var attempt by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var actionsFor by remember { mutableStateOf<Envelope?>(null) }

    fun searchAgain() {
        repository.clearSearch()
        error = null
        attempt++
    }

    val queryInput = rememberTextInputLauncher("Search inbox") { text ->
        when (val cleaned = cleanSearchQuery(text)) {
            null -> Unit
            query -> searchAgain()
            else -> onChangeQuery(cleaned)
        }
    }

    LaunchedEffect(account, query, attempt) {
        if (repository.searchResults.value?.query == query) return@LaunchedEffect
        try {
            repository.search(account, query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A rejected command's message quotes the raw IMAP command, so don't show it.
            val failure = e.toConnectionFailure(account)
            error = when {
                failure is ConnectionFailure.UntrustedCertificate ->
                    "${failure.message}. Refresh the inbox to review it."
                e.isConnectionLevel() -> failure.message
                else -> "The server couldn't run this search"
            }
        }
    }

    ScreenScaffold(scrollState = listState) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumVerticalContentPadding(
                            ListHeaderDefaults.minimumTopListContentPadding,
                            ListHeaderDefaults.minimumBottomListContentPadding,
                        )
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                ) {
                    Text("Search")
                }
            }
            item {
                ActionRow("\u201c$query\u201d", transformationSpec, queryInput)
            }
            val failure = error
            when {
                failure != null -> {
                    item { MessageCard(failure, transformationSpec) }
                    item { ActionRow("Retry", transformationSpec) { searchAgain() } }
                }

                envelopes == null -> item { MessageCard("Searching…", transformationSpec) }

                envelopes.isEmpty() -> item { MessageCard("No matches", transformationSpec) }

                else -> items(envelopes, key = { it.uid }) { envelope ->
                    EnvelopeCard(
                        envelope = envelope,
                        failedAction = failedActions[envelope.uid],
                        transformationSpec = transformationSpec,
                        listState = listState,
                        onClick = { onOpenMessage(envelope.uid) },
                        onShowActions = { actionsFor = envelope },
                        onArchive = { onArchive(envelope.uid) },
                        onUndoArchive = { onUndoArchive(envelope.uid) },
                    )
                }
            }
        }
    }

    MessageActionsDialog(
        envelope = actionsFor,
        onDismiss = { actionsFor = null },
        onOpen = { onOpenMessage(it.uid) },
        onArchive = { onArchive(it.uid) },
        onDelete = { onDelete(it.uid) },
        onSetFlagged = onSetFlagged,
        onSetUnread = onSetUnread,
    )
}
