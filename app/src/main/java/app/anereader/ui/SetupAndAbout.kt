package app.anereader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.anereader.LibraryViewModel
import app.anereader.UpdateState
import app.anereader.data.Library

/** Shown when no library is installed yet. */
@Composable
fun SetupScreen(vm: LibraryViewModel, error: String?) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("ANE Reader", style = MaterialTheme.typography.headlineMedium, fontFamily = TextFont)
        Text(
            "The library of ancient Near Eastern texts needs to be downloaded once. " +
                "Wi-Fi is recommended. If the download is refused, add a GitHub token in Settings.",
            textAlign = TextAlign.Center,
        )
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        UpdateControls(vm, firstInstall = true)
        var token by remember { mutableStateOf(vm.prefs.githubToken) }
        var restoreMsg by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
            if (u == null) return@rememberLauncherForActivityResult
            scope.launch {
                restoreMsg = vm.keysBackup.restoreFrom(u).fold({ it }, { it.message ?: "Couldn't read the file." })
                token = vm.prefs.githubToken
            }
        }
        OutlinedTextField(
            value = token,
            onValueChange = { token = it.trim(); vm.prefs.githubToken = token },
            label = { Text("GitHub token (only while the repository is private)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { openFile.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
            Text("Restore keys from backup file…")
        }
        restoreMsg?.let { Text(it, textAlign = TextAlign.Center) }
    }
}

/** Library info, update check and attribution. */
@Composable
fun AboutScreen(library: Library, vm: LibraryViewModel, onBack: () -> Unit) {
    val meta = rememberQuery(library) {
        listOf("built_at", "corpus_versions").associateWith { library.meta(it) }
    }
    ScreenScaffold(title = "About", onBack = onBack) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Library", style = MaterialTheme.typography.titleMedium)
            Text("Built: ${meta?.get("built_at") ?: "—"}")
            meta?.get("corpus_versions")?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            UpdateControls(vm, firstInstall = false)

            HorizontalDivider()
            Text("Texts and licenses", style = MaterialTheme.typography.titleMedium)
            Text(
                "Each version shows its own source and license in the Versions panel of the reader. " +
                    "Texts marked CC BY-NC may be used for non-commercial purposes only.",
                style = MaterialTheme.typography.bodySmall,
            )
            SOURCES.forEach { (name, line) ->
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "The texts have been converted to plain text; notes and apparatus were removed. Converted texts " +
                    "are shared under the same license as their source.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun UpdateControls(vm: LibraryViewModel, firstInstall: Boolean) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = if (firstInstall) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        when (val u = vm.update) {
            UpdateState.Idle ->
                OutlinedButton(onClick = vm::checkForUpdate) {
                    Text(if (firstInstall) "Check for library" else "Check for updates")
                }
            UpdateState.Checking -> CircularProgressIndicator()
            UpdateState.UpToDate -> {
                Text("The library is up to date.")
                OutlinedButton(onClick = vm::checkForUpdate) { Text("Check again") }
            }
            is UpdateState.Available -> {
                Text(if (firstInstall) "Library: ${u.manifest.sizeMb} MB" else "A new library is available (${u.manifest.sizeMb} MB).")
                Button(onClick = { vm.download(u.manifest) }) { Text("Download") }
            }
            is UpdateState.AppTooOld ->
                Text("A newer library is available, but it needs a newer version of the app.")
            is UpdateState.Downloading -> {
                LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth())
                Text(if (u.progress >= 1f) "Unpacking…" else "${(u.progress * 100).toInt()}%")
                OutlinedButton(onClick = vm::cancelDownload) { Text("Cancel") }
            }
            is UpdateState.Failed -> {
                Text(u.message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = vm::checkForUpdate) { Text("Try again") }
            }
        }
    }
}

private val SOURCES = listOf(
    "Lexicons (Reference)" to "A separate download. BDB and Strong's (Open Scriptures, CC BY 4.0), Jastrow (Sefaria), " +
        "Payne Smith and Jennings (open-library, CC0), Lewis & Short, LSJ and the Middle Liddell (Perseus, CC BY-SA), " +
        "Abbott-Smith and Dodson (public domain), the Comprehensive Coptic Lexicon (CC BY-SA 4.0) and the ORACC " +
        "glossaries (CC BY-SA 3.0). Reference lists each lexicon with its license.",
    "Go to and cross-references" to "Verse-number maps between the Hebrew, English, Septuagint and Vulgate numberings: " +
        "STEPBible TVTMS (STEPBible.org, CC BY 4.0). Cross-references between Bible verses: OpenBible.info (CC BY). " +
        "Links between the Bible and the rabbinic texts: Sefaria, where its export provides them.",
    "Bible versions" to "Westminster Leningrad Codex, Septuagint (Rahlfs), Clementine Vulgate, JPS 1917, " +
        "Brenton's Septuagint, Douay-Rheims and Etheridge's Targum Onkelos, from eBible.org (public domain).",
    "Peshitta" to "ETCBC Peshitta (github.com/ETCBC/peshitta), CC BY-NC 4.0.",
    "Dead Sea Scrolls" to "ETCBC DSS, based on Martin Abegg's transcriptions (github.com/ETCBC/dss), CC BY-NC 4.0.",
    "Targums and rabbinic literature" to "Sefaria (sefaria.org) database export; each version keeps its own " +
        "license (public domain, CC0, CC BY, CC BY-SA, CC BY-NC).",
    "Coptic" to "Coptic SCRIPTORIUM (copticscriptorium.org, github.com/CopticScriptorium/corpora): Sahidic and " +
        "Bohairic Bible, Shenoute, Nag Hammadi and other texts, with their English translations; CC BY 4.0 or " +
        "CC BY-SA 4.0 (a few CC BY-NC-SA 4.0). English New Testament: World English Bible (public domain).",
    "Cuneiform (ORACC)" to "Open Richly Annotated Cuneiform Corpus projects, from the ORACC Zenodo snapshot; " +
        "CC BY-SA 3.0 unless a project states otherwise.",
    "Sumerian literature (ETCSL)" to "The Electronic Text Corpus of Sumerian Literature, University of Oxford " +
        "(etcsl.orinst.ox.ac.uk); for non-commercial use.",
    "Cuneiform signs" to "Generated from the transliterations with the ORACC Sign List (github.com/oracc/osl, CC0), " +
        "shown in Noto Sans Cuneiform (SIL Open Font License). Signs use standard modern shapes; broken text shows as ….",
    "Cuneiform (CDLI)" to "Cuneiform Digital Library Initiative transliterations (github.com/cdli-gh/data), CC0.",
)
