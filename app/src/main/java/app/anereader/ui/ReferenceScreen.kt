package app.anereader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.anereader.LibraryViewModel
import app.anereader.ReferenceRequest
import app.anereader.UpdateState
import app.anereader.data.AiAction
import app.anereader.data.AiClient
import app.anereader.data.ChatSeed
import app.anereader.data.ChatTools
import app.anereader.data.LANGUAGES
import app.anereader.data.LexEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Language filters: label -> codes. */
private val LANG_FILTERS = listOf(
    "Hebrew" to setOf("hbo", "arc"), "Aramaic" to setOf("arc"), "Syriac" to setOf("syc"), "Greek" to setOf("grc"),
    "Latin" to setOf("lat"), "Coptic" to setOf("cop"), "Sumerian" to setOf("sux"), "Akkadian" to setOf("akk"),
    "Other cuneiform" to setOf("elx", "hit", "xhu", "xur", "uga", "qeb", "peo"),
)

private fun filterFor(languageName: String): String? {
    val code = LANGUAGES.entries.firstOrNull { it.value.equals(languageName, true) }?.key ?: return null
    return LANG_FILTERS.firstOrNull { code in it.second }?.first
}

/**
 * Reference: the open lexicons (looked up by the word, its dictionary form or an English gloss),
 * the AI tools for the word or selection, and "Ask in chat".
 */
@Composable
fun ReferenceScreen(vm: LibraryViewModel, onBack: () -> Unit, onOpenSettings: () -> Unit, onOpenChat: () -> Unit) {
    vm.studyTab = "reference"
    val req = remember { vm.pendingReference.also { vm.pendingReference = null } ?: ReferenceRequest("") }
    var query by rememberSaveable { mutableStateOf(req.query) }
    var submitted by rememberSaveable { mutableStateOf(req.query) }
    var filter by rememberSaveable { mutableStateOf(filterFor(req.language)) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<LexEntry>?>(null) }
    var english by remember { mutableStateOf<List<LexEntry>>(emptyList()) }
    var lemmas by remember { mutableStateOf<List<String>>(emptyList()) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var aiTarget by remember { mutableStateOf<AiTarget?>(null) }
    var autoAiDone by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lexicon = vm.lexicon
    val langs = LANG_FILTERS.firstOrNull { it.first == filter }?.second.orEmpty()
    val languageName = filter ?: req.language.ifBlank { "the original language" }

    fun words(q: String) = (listOf(q) + q.split(Regex("[\\s,;:.·־׃]+"))).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(9)

    suspend fun askAiForLemmas() {
        if (!vm.ai.hasKey || submitted.isBlank()) return
        aiBusy = true
        aiError = null
        try {
            val ls = AiClient(vm.ai.apiKey, vm.ai.model).lemmas(submitted, languageName, req.context)
            lemmas = ls
            val lx = vm.lexicon
            if (lx != null && ls.isNotEmpty()) {
                val more = withContext(Dispatchers.IO) { lx.lookup(ls, langs) }
                results = (more + results.orEmpty()).distinctBy { it.id }
            }
        } catch (e: Exception) {
            aiError = e.message ?: e.toString()
        } finally {
            aiBusy = false
        }
    }

    LaunchedEffect(submitted, filter, lexicon) {
        val lx = lexicon ?: return@LaunchedEffect
        val q = submitted.trim()
        if (q.isEmpty()) { results = null; english = emptyList(); return@LaunchedEffect }
        lemmas = emptyList()
        val found = withContext(Dispatchers.IO) { lx.lookup(words(q), langs) }
        results = found
        english = if (q.all { it.code < 0x250 }) withContext(Dispatchers.IO) { lx.searchEnglish(q, langs, 40) } else emptyList()
        // A selection from the text is often an inflected form: ask the AI for its dictionary form once.
        if (!autoAiDone && req.query.isNotBlank() && q == req.query.trim() && vm.ai.hasKey && found.isEmpty()) {
            autoAiDone = true
            askAiForLemmas()
        }
    }

    ScreenScaffold(
        title = "Reference",
        subtitle = req.source.ifBlank { null },
        onBack = onBack,
        actions = {
            TextButton(
                onClick = {
                    val shown = results.orEmpty()
                    val text = buildString {
                        if (lemmas.isNotEmpty()) appendLine("Dictionary forms suggested: ${lemmas.joinToString(", ")}")
                        append(ChatTools.entriesText(shown, 6000))
                    }
                    vm.startChat(ChatSeed("Reference lookup", submitted.ifBlank { query }, req.context, req.source, text, languageName))
                    onOpenChat()
                },
                enabled = submitted.isNotBlank(),
            ) { Text("Ask in chat") }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            StudyTabs(1, onChat = onOpenChat, onReference = {})
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = TextFont),
                    placeholder = { Text("A word, its dictionary form, or English") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitted = query.trim() }),
                )
                Button(onClick = { submitted = query.trim() }, modifier = Modifier.padding(top = 4.dp)) { Text("Look up") }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text("All") })
                LANG_FILTERS.forEach { (label, _) ->
                    FilterChip(selected = filter == label, onClick = { filter = label }, label = { Text(label) })
                }
            }
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Lexicons") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("AI") })
            }
            if (tab == 1) {
                AiTab(
                    text = submitted.ifBlank { query },
                    hasKey = vm.ai.hasKey,
                    onOpenSettings = onOpenSettings,
                    onAction = { a ->
                        aiTarget = AiTarget(a, submitted.ifBlank { query }, req.context, req.source.ifBlank { "Reference lookup" }, languageName)
                    },
                )
            } else if (lexicon == null) {
                LexiconDownload(vm)
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (lemmas.isNotEmpty()) Text("Dictionary forms (AI): ${lemmas.joinToString(", ")}", fontFamily = TextFont,
                                style = MaterialTheme.typography.bodyMedium)
                            if (aiBusy) {
                                Text("Finding the dictionary form…", style = MaterialTheme.typography.bodySmall)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            aiError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            if (submitted.isNotBlank() && !aiBusy && vm.ai.hasKey) {
                                OutlinedButton(onClick = { scope.launch { askAiForLemmas() } }) { Text("Find the dictionary form with AI") }
                            }
                            if (submitted.isBlank()) {
                                Text("Look up a word in ${lexicon.lexicons.size} open lexicons. Select a word in a text and choose Reference, " +
                                    "or type one here: in its own script (vowel points and accents optional), in transliteration " +
                                    "for cuneiform languages, or an English word to find the words glossed that way.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else if (results?.isEmpty() == true && english.isEmpty() && !aiBusy) {
                                Text("Nothing found${filter?.let { " in the $it lexicons" } ?: ""}.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    items(results.orEmpty(), key = { "e${it.id}" }) { EntryCard(it) }
                    if (english.isNotEmpty()) {
                        item { Text("Glossed “${submitted}”", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                        items(english.filter { e -> results.orEmpty().none { it.id == e.id } }, key = { "g${it.id}" }) { EntryCard(it) }
                    }
                    item { LexiconList(vm) }
                }
            }
        }
    }

    aiTarget?.let { t ->
        AiSheet(
            target = t,
            settings = vm.ai,
            onDismiss = { aiTarget = null },
            onOpenSettings = { aiTarget = null; onOpenSettings() },
            onContinueInChat = { seed -> aiTarget = null; vm.startChat(seed); onOpenChat() },
        )
    }
}


@Composable
private fun EntryCard(e: LexEntry) {
    var open by remember(e.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { open = !open }) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(e.lexicon.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Text(e.headword, fontFamily = TextFont, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            if (!open) {
                e.gloss?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2) }
            } else {
                SelectionContainer {
                    Text(AnnotatedString.fromHtml(e.body), fontFamily = TextFont, style = MaterialTheme.typography.bodyMedium)
                }
                Text(e.lexicon.license, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AiTab(text: String, hasKey: Boolean, onOpenSettings: () -> Unit, onAction: (AiAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (text.isBlank()) {
            Text("Type a word or phrase above, or select text in a reading and choose Reference.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }
        Text(text, fontFamily = TextFont, style = MaterialTheme.typography.titleMedium, maxLines = 3)
        if (!hasKey) {
            Text("The AI tools need your Anthropic API key.")
            Button(onClick = onOpenSettings) { Text("Open Settings") }
            return
        }
        AiAction.entries.forEach { a ->
            OutlinedButton(onClick = { onAction(a) }, modifier = Modifier.fillMaxWidth()) { Text(a.label) }
        }
    }
}

@Composable
private fun LexiconDownload(vm: LibraryViewModel) {
    LaunchedEffect(Unit) { if (vm.lexiconUpdate is UpdateState.Idle) vm.checkLexicon() }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("The lexicons are a separate download.", style = MaterialTheme.typography.titleMedium)
        Text("Brown-Driver-Briggs, Strong's Hebrew, Jastrow, Payne Smith and Jennings (Syriac), Lewis & Short, LSJ, the Middle " +
            "Liddell, Abbott-Smith, Dodson, the Comprehensive Coptic Lexicon and the ORACC Sumerian and Akkadian glossaries.")
        when (val u = vm.lexiconUpdate) {
            UpdateState.Idle, UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
            is UpdateState.Available -> Button(onClick = { vm.downloadLexicon(u.manifest) }) { Text("Download (${u.manifest.sizeMb} MB)") }
            is UpdateState.Downloading -> {
                LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { vm.cancelLexiconDownload() }) { Text("Cancel") }
            }
            is UpdateState.AppTooOld -> Text("These lexicons need a newer version of the app.")
            is UpdateState.Failed -> {
                Text(u.message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { vm.checkLexicon() }) { Text("Try again") }
            }
            UpdateState.UpToDate -> Text("Opening…")
        }
    }
}

/** Every lexicon with its size, license and source; and a check for a newer build. */
@Composable
private fun LexiconList(vm: LibraryViewModel) {
    var open by remember { mutableStateOf(false) }
    val lx = vm.lexicon ?: return
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide the lexicons and licenses" else "The lexicons and their licenses") }
        if (!open) return
        lx.lexicons.forEach { l ->
            Column {
                Text(l.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                Text("${"%,d".format(l.entries)} entries · ${l.languages.joinToString(", ") { LANGUAGES[it] ?: it }}",
                    style = MaterialTheme.typography.bodySmall)
                l.info?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(l.license, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                l.source?.let { Text("Source: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        when (val u = vm.lexiconUpdate) {
            is UpdateState.Available -> Button(onClick = { vm.downloadLexicon(u.manifest) }) { Text("Update the lexicons (${u.manifest.sizeMb} MB)") }
            is UpdateState.Downloading -> LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth())
            UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
            UpdateState.UpToDate -> Text("The lexicons are up to date.", style = MaterialTheme.typography.bodySmall)
            is UpdateState.Failed -> Text(u.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            else -> OutlinedButton(onClick = { vm.checkLexicon() }) { Text("Check for updated lexicons") }
        }
    }
}
