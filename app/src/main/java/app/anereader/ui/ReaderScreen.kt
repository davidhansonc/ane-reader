package app.anereader.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.anereader.DeepLink
import app.anereader.LibraryViewModel
import app.anereader.ReferenceRequest
import app.anereader.data.ReadingSpot
import app.anereader.data.AiClient
import app.anereader.data.AlignedRow
import app.anereader.data.BookContext
import app.anereader.data.CrossRef
import app.anereader.data.Library
import app.anereader.data.Passage
import app.anereader.data.ReadingPrefs
import app.anereader.data.SavedTranslation
import app.anereader.data.Target
import app.anereader.data.TranslateRequest
import app.anereader.data.TranslationJob
import app.anereader.data.Version
import app.anereader.data.align
import app.anereader.data.jobKey
import app.anereader.data.versionTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The tapped passage, for the passage sheet (translate, copy, delete). */
private data class PassageTarget(val row: AlignedRow)

/** A chapter translation waiting for confirmation. */
private data class ChapterAsk(val target: Target, val missing: Int, val total: Int)

@Composable
fun ReaderScreen(
    library: Library,
    vm: LibraryViewModel,
    bookId: Long,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onGoToBook: (Long) -> Unit,
    onOpenChat: () -> Unit = {},
    onOpenReference: () -> Unit = {},
) {
    val prefs = vm.prefs
    val store = vm.translations
    val ctx = rememberQuery(library, bookId) { library.bookContext(bookId) }
    var fontSize by remember { mutableFloatStateOf(prefs.fontSize) }
    var menu by remember { mutableStateOf(false) }
    var showLayers by remember { mutableStateOf(false) }
    var showGoTo by remember { mutableStateOf(false) }

    val title = ctx?.let { if (it.work.bookCount > 1) "${it.work.title} · ${it.book.label}" else it.work.title } ?: ""

    ScreenScaffold(
        title = title,
        subtitle = ctx?.groupName,
        onBack = onBack,
        actions = {
            IconButton(onClick = {
                if (vm.studyTab == "reference") {
                    vm.pendingReference = ReferenceRequest("", source = title,
                        language = ctx?.versions?.firstOrNull { it.kind == "original" && it.key != "cun" }?.languageName ?: "")
                    onOpenReference()
                } else onOpenChat()
            }) { Icon(AppIcons.Chat, contentDescription = "AI chat and Reference") }
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
            ReaderMenu(
                expanded = menu,
                onDismiss = { menu = false },
                fontSize = fontSize,
                onFontSize = { fontSize = it.coerceIn(12f, 40f); prefs.fontSize = fontSize },
                vm = vm,
                ctx = ctx,
                onVersions = { menu = false; showLayers = true },
                onGoTo = { menu = false; showGoTo = true },
            )
            if (showGoTo) GoToDialog(library, onOpen = { showGoTo = false; vm.pendingLink = it.toLink() }, onDismiss = { showGoTo = false })
        },
    ) { padding ->
        if (ctx == null) return@ScreenScaffold Loading(padding)
        ReaderBody(library, vm, ctx, title, fontSize, padding, showLayers, { showLayers = it }, onOpenSettings, onGoToBook,
            onOpenChat, onOpenReference)
    }
}

/** Ancient Maps (the map app) shows the places named in a Bible chapter: ancientmaps://open?ref=Gen.12 (OSIS book). */
private val OSIS = mapOf(
    "GEN" to "Gen", "EXO" to "Exod", "LEV" to "Lev", "NUM" to "Num", "DEU" to "Deut", "JOS" to "Josh", "JDG" to "Judg", "RUT" to "Ruth",
    "1SA" to "1Sam", "2SA" to "2Sam", "1KI" to "1Kgs", "2KI" to "2Kgs", "1CH" to "1Chr", "2CH" to "2Chr", "EZR" to "Ezra", "NEH" to "Neh",
    "EST" to "Esth", "JOB" to "Job", "PSA" to "Ps", "PRO" to "Prov", "ECC" to "Eccl", "SNG" to "Song", "ISA" to "Isa", "JER" to "Jer",
    "LAM" to "Lam", "EZK" to "Ezek", "DAN" to "Dan", "HOS" to "Hos", "JOL" to "Joel", "AMO" to "Amos", "OBA" to "Obad", "JON" to "Jonah",
    "MIC" to "Mic", "NAM" to "Nah", "HAB" to "Hab", "ZEP" to "Zeph", "HAG" to "Hag", "ZEC" to "Zech", "MAL" to "Mal",
    "MAT" to "Matt", "MRK" to "Mark", "LUK" to "Luke", "JHN" to "John", "ACT" to "Acts", "ROM" to "Rom", "1CO" to "1Cor", "2CO" to "2Cor",
    "GAL" to "Gal", "EPH" to "Eph", "PHP" to "Phil", "COL" to "Col", "1TH" to "1Thess", "2TH" to "2Thess", "1TI" to "1Tim", "2TI" to "2Tim",
    "TIT" to "Titus", "PHM" to "Phlm", "HEB" to "Heb", "JAS" to "Jas", "1PE" to "1Pet", "2PE" to "2Pet", "1JN" to "1John", "2JN" to "2John",
    "3JN" to "3John", "JUD" to "Jude", "REV" to "Rev",
)

private fun mapsLink(ctx: BookContext): String? {
    val book = OSIS[ctx.work.key.removePrefix("bible.").uppercase()] ?: return null
    if (!ctx.work.key.startsWith("bible.")) return null
    val ch = ctx.book.ref?.toIntOrNull() ?: return null
    return "ancientmaps://open?ref=$book.$ch"
}

/** Chapter-wide actions live in the overflow menu; they talk to the body through [chapterRequests]. */
private val chapterRequests = mutableStateOf<Pair<String, String>?>(null)   // action -> target code

@Composable
private fun ReaderMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    fontSize: Float,
    onFontSize: (Float) -> Unit,
    vm: LibraryViewModel,
    ctx: BookContext?,
    onVersions: () -> Unit,
    onGoTo: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (ctx != null) {
            DropdownMenuItem(text = { Text("Versions…") }, onClick = onVersions)
            DropdownMenuItem(text = { Text("Go to…") }, onClick = onGoTo)
            mapsLink(ctx)?.let { url ->
                val context = LocalContext.current
                DropdownMenuItem(text = { Text("Places on the map") }, onClick = {
                    onDismiss()
                    val ok = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess
                    if (!ok) android.widget.Toast.makeText(context, "Ancient Maps isn't installed.", android.widget.Toast.LENGTH_SHORT).show()
                })
            }
            HorizontalDivider()
            Target.entries.forEach { t ->
                DropdownMenuItem(
                    text = { Text("Translate ${if (ctx.work.bookCount > 1) "chapter" else "text"} into ${t.label}") },
                    onClick = { onDismiss(); chapterRequests.value = "translate" to t.code },
                )
            }
            Target.entries.forEach { t ->
                DropdownMenuItem(
                    text = { Text("Delete my ${t.label} translation here") },
                    onClick = { onDismiss(); chapterRequests.value = "delete" to t.code },
                )
            }
            HorizontalDivider()
        }
        DropdownMenuItem(text = { Text("Larger text") }, onClick = { onFontSize(fontSize + 2f) })
        DropdownMenuItem(text = { Text("Smaller text") }, onClick = { onFontSize(fontSize - 2f) })
    }
}

@Composable
private fun ReaderBody(
    library: Library,
    vm: LibraryViewModel,
    ctx: BookContext,
    title: String,
    fontSize: Float,
    padding: PaddingValues,
    showLayers: Boolean,
    setShowLayers: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onGoToBook: (Long) -> Unit,
    onOpenChat: () -> Unit,
    onOpenReference: () -> Unit,
) {
    val prefs = vm.prefs
    val store = vm.translations
    val workKey = ctx.work.key
    val bookRef = ctx.book.ref
    val versions = ctx.versions
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(ctx.book.id) { prefs.saveLastRead(workKey, bookRef, title) }

    // Which versions to show, remembered for every work that has the same set of versions.
    val layerScope = remember(versions) { versions.map { it.key }.sorted().joinToString(",") }
    var layers by remember(layerScope) { mutableStateOf(prefs.layers(layerScope) ?: defaultLayers(versions)) }
    val primary = versions.firstOrNull { it.key == layers.primary } ?: versions.firstOrNull()
    val parallel = layers.parallel.mapNotNull { k -> versions.firstOrNull { it.key == k } }.filter { it != primary }
    val shown = listOfNotNull(primary) + parallel

    // The version AI translations are made from, whatever is on screen: the original-language text
    // (for cuneiform, the transliteration the signs were made from, never the generated signs),
    // else the first ancient version, else whatever there is.
    val sourceVersion = versions.firstOrNull { it.kind == "original" && it.key != "cun" && !it.isEnglish }
        ?: versions.firstOrNull { !it.isEnglish && it.key != "cun" }
        ?: primary
    // Load the source too when it isn't shown, so translating never depends on the display.
    val loadIds = (shown + listOfNotNull(sourceVersion)).map { it.id }.distinct()
    val byVersion = rememberQuery(library, ctx.book.id, loadIds) {
        library.passages(ctx.book.id, loadIds)
    }
    val mine by produceState<List<SavedTranslation>>(emptyList(), workKey, bookRef, store.revision) {
        value = store.forBook(workKey, bookRef)
    }
    if (byVersion == null || primary == null || sourceVersion == null) return Loading(padding)

    val rows = remember(byVersion, shown) { align(shown.map { it.id }, byVersion) }
    val mineByRef = remember(mine) { mine.groupBy { it.ref }.mapValues { (_, l) -> l.associateBy { it.target } } }

    val chapterSource = remember(byVersion, sourceVersion) { byVersion[sourceVersion.id] }

    var passageTarget by remember { mutableStateOf<PassageTarget?>(null) }
    var aiTarget by remember { mutableStateOf<AiTarget?>(null) }
    var ask by remember { mutableStateOf<ChapterAsk?>(null) }
    var deleteAsk by remember { mutableStateOf<Target?>(null) }

    // Restore the saved position by passage ref (row ids change between library versions).
    val startIndex = remember(rows) {
        prefs.position(workKey, bookRef)?.let { ref -> rows.indexOfFirst { it.ref == ref }.takeIf { it >= 0 } } ?: 0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
    LaunchedEffect(listState, rows) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { i ->
                rows.getOrNull(i)?.let {
                    prefs.savePosition(workKey, bookRef, it.ref)
                    vm.readingSpot = ReadingSpot(workKey, ctx.work.title, bookRef, ctx.book.label, it.ref)
                }
            }
    }

    fun aids(): List<Pair<String, Map<String, String>>> =
        shown.filter { it != sourceVersion && (it.isEnglish || it.kind == "ancient") }
            .mapNotNull { v -> byVersion[v.id]?.let { ps -> v.label to ps.associate { it.ref to it.text } } }

    fun job(target: Target, passages: List<Pair<String, String>>) = TranslationJob(
        workKey = workKey, workTitle = ctx.work.title, bookRef = bookRef, bookLabel = ctx.book.label,
        source = sourceVersion, passages = passages, aids = aids(), target = target,
    )

    // Requests from the overflow menu.
    val request by chapterRequests
    LaunchedEffect(request) {
        val (action, code) = request ?: return@LaunchedEffect
        chapterRequests.value = null
        val target = Target.of(code) ?: return@LaunchedEffect
        when (action) {
            "translate" -> {
                val src = chapterSource.orEmpty()
                ask = ChapterAsk(target, src.count { mineByRef[it.ref]?.get(target) == null }, src.size)
            }
            "delete" -> deleteAsk = target
        }
    }

    val view = LocalView.current
    val toolbar = remember(view, rows, primary) {
        ReaderTextToolbar(
            view,
            onAiAction = { action, text ->
                aiTarget = AiTarget(
                    action = action,
                    selection = text,
                    context = contextAround(rows, primary.id, text, listState.firstVisibleItemIndex),
                    source = title,
                    language = guessLanguage(text, shown),
                )
            },
            onReference = { text ->
                vm.pendingReference = ReferenceRequest(
                    query = text,
                    context = contextAround(rows, primary.id, text, listState.firstVisibleItemIndex),
                    source = title,
                    language = guessLanguage(text, shown),
                )
                onOpenReference()
            },
        )
    }

    Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        Target.entries.forEach { t ->
            val key = jobKey(workKey, bookRef, t)
            vm.translator.states[key]?.let { st ->
                JobBar(
                    label = "${t.label}: ${st.done} of ${st.total} passages",
                    progress = if (st.total == 0) 0f else st.done.toFloat() / st.total,
                    running = st.running,
                    error = st.error,
                    onStop = { vm.translator.cancel(key) },
                    onDismiss = { vm.translator.dismiss(key) },
                )
            }
        }
        CompositionLocalProvider(LocalTextToolbar provides toolbar) {
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp, top = 8.dp,
                        bottom = padding.calculateBottomPadding() + 24.dp,
                    ),
                ) {
                    itemsIndexed(rows, key = { i, r -> "$i:${r.ref}" }) { _, row ->
                        RowBlock(
                            row = row,
                            primary = primary,
                            parallel = parallel,
                            mine = if (layers.showMine) mineByRef[row.ref].orEmpty() else emptyMap(),
                            fontSize = fontSize,
                            onRef = { passageTarget = PassageTarget(row) },
                        )
                    }
                    item { BookFooter(ctx.prevBookId, ctx.nextBookId, onGoToBook) }
                }
            }
        }
    }

    if (showLayers) {
        LayersSheet(
            versions = versions,
            layers = layers,
            onChange = { layers = it; prefs.saveLayers(layerScope, it) },
            onDismiss = { setShowLayers(false) },
        )
    }

    passageTarget?.let { t ->
        val xrefs = rememberQuery(library, ctx.book.id, t.row.ref) { library.crossRefs(ctx.book.id, t.row.ref) }
        PassageSheet(
            row = t.row,
            crossRefs = xrefs.orEmpty(),
            onOpenRef = { x ->
                passageTarget = null
                vm.pendingLink = DeepLink(x.workKey, x.bookRef, x.ref, inApp = true)
            },
            versions = shown,
            mine = mineByRef[t.row.ref].orEmpty(),
            source = sourceVersion,
            sourceText = t.row.cells[sourceVersion.id]?.text ?: chapterSource?.firstOrNull { it.ref == t.row.ref }?.text,
            hasKey = vm.ai.hasKey,
            onTranslate = { target, text ->
                val j = job(target, listOf(t.row.ref to text))
                AiClient(vm.ai.apiKey, vm.ai.model).translate(
                    TranslateRequest("${j.workTitle}, ${j.bookLabel}", j.source.languageName, j.source.label,
                        j.passages, j.aids, target, vm.ai.divineName),
                ).values.firstOrNull()?.also { out ->
                    store.save(listOf(SavedTranslation(workKey, bookRef, t.row.ref, target, out, sourceVersion.key,
                        vm.ai.model, System.currentTimeMillis(), ctx.work.title, ctx.book.label)))
                } ?: throw IllegalStateException("The model returned no translation.")
            },
            onDelete = { target -> scope.launch { store.delete(workKey, bookRef, target, t.row.ref) } },
            onSaveEdit = { target, text ->
                val old = mineByRef[t.row.ref]?.get(target)
                val by = when {
                    old == null -> "written by you"
                    old.model == "written by you" || old.model.endsWith("edited by you") -> old.model
                    else -> "${old.model}, edited by you"
                }
                scope.launch {
                    store.save(listOf(SavedTranslation(workKey, bookRef, t.row.ref, target, text, old?.sourceVersion ?: sourceVersion.key,
                        by, System.currentTimeMillis(), ctx.work.title, ctx.book.label)))
                }
            },
            onCopy = { text ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("passage", text))
            },
            onOpenSettings = { passageTarget = null; onOpenSettings() },
            onDismiss = { passageTarget = null },
        )
    }

    aiTarget?.let { target ->
        AiSheet(
            target = target,
            settings = vm.ai,
            onDismiss = { aiTarget = null },
            onOpenSettings = { aiTarget = null; onOpenSettings() },
            onContinueInChat = { seed -> aiTarget = null; vm.startChat(seed); onOpenChat() },
        )
    }

    ask?.let { a ->
        val src = chapterSource.orEmpty()
        val chars = src.sumOf { it.text.length }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("Translate into ${a.target.label}?") },
            text = {
                Text(
                    if (!vm.ai.hasKey) "Add your Anthropic API key in Settings first."
                    else "From ${sourceVersion.label}: ${a.total} passages (about ${formatCount(chars)} characters). " +
                        (if (a.missing < a.total) "${a.total - a.missing} already have a saved translation. " else "") +
                        "Uses ${vm.ai.model}, billed to your API key. You can leave the reader while it works.",
                )
            },
            confirmButton = {
                if (!vm.ai.hasKey) {
                    TextButton(onClick = { ask = null; onOpenSettings() }) { Text("Open Settings") }
                } else if (a.missing > 0) {
                    TextButton(onClick = {
                        ask = null
                        vm.translator.start(job(a.target,
                            src.filter { mineByRef[it.ref]?.get(a.target) == null }.map { it.ref to it.text }))
                    }) { Text(if (a.missing < a.total) "Translate ${a.missing} missing" else "Translate") }
                } else {
                    TextButton(onClick = {
                        ask = null
                        vm.translator.start(job(a.target, src.map { it.ref to it.text }))
                    }) { Text("Translate again") }
                }
            },
            dismissButton = {
                if (vm.ai.hasKey && a.missing in 1 until a.total) {
                    TextButton(onClick = {
                        ask = null
                        vm.translator.start(job(a.target, src.map { it.ref to it.text }))
                    }) { Text("Redo all") }
                }
                TextButton(onClick = { ask = null }) { Text("Cancel") }
            },
        )
    }

    deleteAsk?.let { t ->
        val n = mine.count { it.target == t }
        AlertDialog(
            onDismissRequest = { deleteAsk = null },
            title = { Text("Delete your ${t.label} translation?") },
            text = { Text(if (n == 0) "There is no saved ${t.label} translation here." else "$n saved passages will be deleted.") },
            confirmButton = {
                TextButton(enabled = n > 0, onClick = {
                    deleteAsk = null
                    scope.launch { store.delete(workKey, bookRef, t) }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteAsk = null }) { Text("Cancel") } },
        )
    }
}

/**
 * Default: the first (original-language) version, with the first English one beside it.
 * Cuneiform signs also show their transliteration, since the signs are generated from it.
 */
internal fun defaultLayers(versions: List<Version>): ReadingPrefs.Layers {
    val primary = versions.firstOrNull()
    val translit = if (primary?.key == "cun") versions.firstOrNull { it != primary && it.kind == "original" } else null
    val english = versions.firstOrNull { it.isEnglish && it != primary }
    return ReadingPrefs.Layers(primary?.key ?: "", listOfNotNull(translit?.key, english?.key), showMine = true)
}

/** Which shown version a selection most likely came from, by script. */
private fun guessLanguage(text: String, shown: List<Version>): String {
    fun script(s: String): Character.UnicodeScript? = s.firstOrNull { it.isLetter() }?.let { Character.UnicodeScript.of(it.code) }
    val sel = script(text)
    val hit = shown.firstOrNull { v -> !v.isEnglish && v.rtl == (sel == Character.UnicodeScript.HEBREW || sel == Character.UnicodeScript.SYRIAC) &&
        (sel != Character.UnicodeScript.GREEK || v.language == "grc") && (sel != Character.UnicodeScript.LATIN || v.language !in setOf("hbo", "arc", "syc", "grc")) }
    return (hit ?: shown.firstOrNull())?.languageName ?: "the original language"
}

/** The rows around a selection, in the main version, for the AI to read it in context. */
private fun contextAround(rows: List<AlignedRow>, versionId: Long, selection: String, visible: Int): String {
    val probe = selection.take(30)
    val hit = rows.indexOfFirst { r -> r.cells.values.any { probe in it.text } }
    val center = if (hit >= 0) hit else visible.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
    val from = (center - 3).coerceAtLeast(0)
    val to = (center + 3).coerceAtMost(rows.size - 1)
    if (from > to) return ""
    return (from..to).joinToString("\n") { i ->
        val r = rows[i]
        val cell = r.cells[versionId] ?: r.cells.values.first()
        "[${r.ref}] ${cell.text}"
    }.take(5000)
}

/** One passage: ref, main text, then each parallel version and your translations underneath. */
@Composable
private fun RowBlock(
    row: AlignedRow,
    primary: Version,
    parallel: List<Version>,
    mine: Map<Target, SavedTranslation>,
    fontSize: Float,
    onRef: () -> Unit,
) {
    val main = row.cells[primary.id]
    Column(Modifier.fillMaxWidth().padding(bottom = (fontSize * 0.7f).dp)) {
        Text(
            row.ref,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable(onClick = onRef).padding(vertical = 2.dp),
        )
        if (main != null) VersionText(main, primary, fontSize, tag = null)
        parallel.forEach { v -> row.cells[v.id]?.let { VersionText(it, v, fontSize * 0.82f, tag = versionTag(v)) } }
        Target.entries.forEach { t ->
            mine[t]?.let { m ->
                Text(
                    m.text,
                    fontFamily = TextFont,
                    fontSize = (fontSize * 0.82f).sp,
                    lineHeight = (fontSize * 0.82f * 1.45f).sp,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun VersionText(p: Passage, v: Version, size: Float, tag: String?) {
    val tagColor = MaterialTheme.colorScheme.secondary
    Text(
        if (tag == null) AnnotatedString(p.text) else buildAnnotatedString {
            append(p.text)
            // Where the text comes from, after it, small, in its own direction.
            withStyle(SpanStyle(fontSize = (size * 0.72f).sp, color = tagColor, fontFamily = FontFamily.Default)) {
                append("\u2068  — $tag\u2069")
            }
        },
        fontFamily = fontFor(v.key),
        fontSize = size.sp,
        lineHeight = (size * 1.5f).sp,
        color = if (tag == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        style = TextStyle(textDirection = if (v.rtl) TextDirection.Rtl else TextDirection.Content),
        modifier = Modifier.fillMaxWidth().padding(top = if (tag == null) 0.dp else 4.dp),
    )
}

@Composable
private fun JobBar(
    label: String,
    progress: Float,
    running: Boolean,
    error: String?,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (running) "Translating · $label" else if (error == null) "Done · $label" else label,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                if (running) TextButton(onClick = onStop) { Text("Stop") }
                else TextButton(onClick = onDismiss) { Text("OK") }
            }
            if (running) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LayersSheet(
    versions: List<Version>,
    layers: ReadingPrefs.Layers,
    onChange: (ReadingPrefs.Layers) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Main text", style = MaterialTheme.typography.titleMedium)
            versions.forEach { v ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = layers.primary == v.key,
                            role = Role.RadioButton,
                            onClick = { onChange(layers.copy(primary = v.key, parallel = layers.parallel - v.key)) },
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = layers.primary == v.key, onClick = null)
                    VersionLabel(v, Modifier.padding(start = 12.dp))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("Show beside it", style = MaterialTheme.typography.titleMedium)
            versions.filter { it.key != layers.primary }.forEach { v ->
                val on = v.key in layers.parallel
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = on,
                            role = Role.Checkbox,
                            onValueChange = {
                                val keys = if (it) layers.parallel + v.key else layers.parallel - v.key
                                // Keep the library's order.
                                onChange(layers.copy(parallel = versions.map { x -> x.key }.filter { k -> k in keys }))
                            },
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null)
                    VersionLabel(v, Modifier.padding(start = 12.dp))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(layers.showMine, role = Role.Switch) { onChange(layers.copy(showMine = it)) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("My saved translations", Modifier.weight(1f))
                Switch(checked = layers.showMine, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun VersionLabel(v: Version, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(v.label)
        v.license?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

/** Tapping a passage's ref: translate just that passage, copy it, or delete your translation of it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PassageSheet(
    row: AlignedRow,
    crossRefs: List<CrossRef>,
    onOpenRef: (CrossRef) -> Unit,
    versions: List<Version>,
    mine: Map<Target, SavedTranslation>,
    source: Version,
    sourceText: String?,
    hasKey: Boolean,
    onTranslate: suspend (Target, String) -> String,
    onDelete: (Target) -> Unit,
    onSaveEdit: (Target, String) -> Unit,
    onCopy: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<Target?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Target?>(null) }
    var draft by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(row.ref, style = MaterialTheme.typography.titleMedium)
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    versions.forEach { v ->
                        row.cells[v.id]?.let { p ->
                            Text(v.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            Text(
                                p.text, fontFamily = fontFor(v.key),
                                style = TextStyle(textDirection = if (v.rtl) TextDirection.Rtl else TextDirection.Content),
                            )
                        }
                    }
                    Target.entries.forEach { t ->
                        mine[t]?.takeIf { editing != t }?.let { m ->
                            Text("Your ${t.label} translation (${m.model})", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary)
                            Text(m.text, fontFamily = TextFont)
                        }
                    }
                }
            }
            if (crossRefs.isNotEmpty()) CrossRefList(crossRefs, onOpenRef)
            editing?.let { t ->
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Your ${t.label} translation") },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = TextFont),
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = draft.isNotBlank(), onClick = { onSaveEdit(t, draft.trim()); editing = null }) { Text("Save") }
                    TextButton(onClick = { editing = null }) { Text("Cancel") }
                }
            }
            if (editing == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Target.entries.forEach { t ->
                    TextButton(onClick = { draft = mine[t]?.text.orEmpty(); editing = t }) {
                        Text(if (mine[t] != null) "Edit ${t.short}" else "Write ${t.short}")
                    }
                }
            }
            HorizontalDivider()
            if (sourceText == null) {
                Text("${source.label} has no text for this passage, so it can't be translated here.",
                    style = MaterialTheme.typography.bodySmall)
            } else if (!hasKey) {
                Text("Add your Anthropic API key in Settings to translate passages.")
                Button(onClick = onOpenSettings) { Text("Open Settings") }
            } else {
                Text("Translate from ${source.label}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Target.entries.forEach { t ->
                        OutlinedButton(
                            enabled = busy == null,
                            onClick = {
                                busy = t
                                error = null
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.Default) { onTranslate(t, sourceText) }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        error = e.message ?: e.toString()
                                    } finally {
                                        busy = null
                                    }
                                }
                            },
                        ) { Text(if (mine[t] == null) t.label else "${t.label} again") }
                    }
                    if (busy != null) CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    onCopy(buildString {
                        append(row.ref)
                        versions.forEach { v -> row.cells[v.id]?.let { append("\n${versionTag(v)}: ${it.text}") } }
                        mine.values.forEach { append("\n${it.target.short}: ${it.text}") }
                    })
                }) { Text("Copy") }
                Target.entries.forEach { t ->
                    if (mine[t] != null) TextButton(onClick = { onDelete(t) }) { Text("Delete my ${t.short}") }
                }
            }
            Text(
                "AI translations can contain mistakes. Saved translations stay on this phone.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Cross-references of a passage: OpenBible.info (most-voted first), then Sefaria's links. */
@Composable
private fun CrossRefList(refs: List<CrossRef>, onOpen: (CrossRef) -> Unit) {
    var all by remember(refs) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        refs.groupBy { it.source }.forEach { (source, list) ->
            Text(
                if (source == "sefaria") "Linked passages (Sefaria)" else "Cross-references (OpenBible.info)",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary,
            )
            val shown = if (all) list else list.take(12)
            shown.forEach { x ->
                Text(
                    x.label, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(x) }
                        .padding(vertical = 6.dp),
                )
            }
            if (!all && list.size > 12) TextButton(onClick = { all = true }) { Text("Show all ${list.size}") }
        }
    }
}

@Composable
private fun BookFooter(prevId: Long?, nextId: Long?, onGoToBook: (Long) -> Unit) {
    if (prevId == null && nextId == null) return
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (prevId != null) OutlinedButton(onClick = { onGoToBook(prevId) }) { Text("← Previous") }
        else Spacer(Modifier.width(1.dp))
        if (nextId != null) Button(onClick = { onGoToBook(nextId) }) { Text("Next →") }
    }
}
