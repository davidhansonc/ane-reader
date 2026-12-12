package app.anereader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anereader.data.AiAction
import app.anereader.data.AiClient
import app.anereader.data.AiRequest
import app.anereader.data.AiSettings
import app.anereader.data.ChatSeed
import kotlinx.coroutines.CancellationException

/** One selection sent to the AI: the action picked first, the text, and its context. */
data class AiTarget(
    val action: AiAction,
    val selection: String,
    val context: String,
    val source: String,
    val language: String,
)

/**
 * Bottom sheet with Translate / Parse / Define / Explain tabs for a selection; a result can be carried into the AI chat.
 * Each tab is requested the first time it's opened and kept while the sheet is open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSheet(
    target: AiTarget,
    settings: AiSettings,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onContinueInChat: ((ChatSeed) -> Unit)? = null,
) {
    var action by rememberSaveable(target) { mutableStateOf(target.action) }
    val results = remember(target) { mutableStateMapOf<AiAction, Result<String>>() }
    var attempt by remember { mutableIntStateOf(0) }
    val hasKey = settings.hasKey

    LaunchedEffect(target, action, attempt) {
        if (!hasKey || results[action] != null) return@LaunchedEffect
        val request = AiRequest(action, target.selection, target.context, target.source, target.language)
        results[action] = try {
            Result.success(AiClient(settings.apiKey, settings.model).run(request))
        } catch (e: CancellationException) {
            throw e   // user switched tabs or closed the sheet
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                target.selection,
                fontFamily = TextFont,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            TabRow(selectedTabIndex = action.ordinal) {
                AiAction.entries.forEach { a ->
                    Tab(selected = a == action, onClick = { action = a }, text = { Text(a.label) })
                }
            }

            val result = results[action]
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 520.dp),
                contentAlignment = if (result == null) Alignment.Center else Alignment.TopStart,
            ) {
                when {
                    !hasKey -> Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Add your Anthropic API key in Settings to use Translate, Parse, Define and Explain.")
                        Button(onClick = onOpenSettings) { Text("Open Settings") }
                    }
                    result == null -> CircularProgressIndicator()
                    result.isFailure -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            result.exceptionOrNull()?.message ?: "Something went wrong.",
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(onClick = { results.remove(action); attempt++ }) { Text("Try again") }
                    }
                    else -> SelectionContainer {
                        Text(
                            result.getOrDefault(""),
                            fontFamily = TextFont,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                        )
                    }
                }
            }
            val done = result?.getOrNull()
            if (done != null && onContinueInChat != null) {
                OutlinedButton(onClick = {
                    onContinueInChat(ChatSeed(action.label, target.selection, target.context, target.source, done, target.language))
                }) { Text("Continue in chat") }
            }
            Text(
                "AI answers can contain mistakes. Model: ${settings.model}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
