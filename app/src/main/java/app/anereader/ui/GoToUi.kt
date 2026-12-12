package app.anereader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anereader.DeepLink
import app.anereader.data.GoTo
import app.anereader.data.GoToHit
import app.anereader.data.Library

fun GoToHit.toLink() = DeepLink(workKey, bookRef, ref, version, inApp = true)

/** Places a typed reference resolves to, or null while the input is too short. */
@Composable
fun rememberGoTo(library: Library, input: String): List<GoToHit>? {
    val q = input.trim()
    val goTo = remember(library) { GoTo(library) }
    return rememberQuery(library, q) { if (q.length >= 2) goTo.resolve(q) else null }
}

/** "Go to" rows for a LazyColumn: the passage first, then each version and manuscript that has it. */
fun LazyListScope.goToItems(hits: List<GoToHit>, onOpen: (GoToHit) -> Unit) {
    if (hits.isEmpty()) return
    item(key = "goto-head") {
        Text("Go to", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 8.dp))
    }
    items(hits, key = { "goto/${it.workKey}/${it.bookRef}/${it.ref}/${it.version}" }) { h -> GoToRow(h) { onOpen(h) } }
}

@Composable
private fun GoToRow(h: GoToHit, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(h.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = h.detail.takeIf { it.isNotBlank() }?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** The reader's Go to box. */
@Composable
fun GoToDialog(library: Library, onOpen: (GoToHit) -> Unit, onDismiss: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val hits = rememberGoTo(library, input)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to") },
        text = {
            Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    placeholder = { Text("Gen 12:6, m. Ber 1:1, 4Q174, P456183…") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { hits?.firstOrNull()?.let(onOpen) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                if (hits != null && hits.isEmpty()) {
                    Text("Nothing matches. Try a book and chapter, a tractate, a P- or Q-number, an ETCSL number or a scroll siglum.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(hits.orEmpty(), key = { "${it.workKey}/${it.bookRef}/${it.ref}/${it.version}" }) { h -> GoToRow(h) { onOpen(h) } }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
