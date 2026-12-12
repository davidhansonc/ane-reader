package app.anereader.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.anereader.data.GoToHit
import app.anereader.data.Group
import app.anereader.data.Library
import app.anereader.data.ReadingPrefs
import app.anereader.data.Work

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Clear, contentDescription = "Clear search") }
            }
        },
        placeholder = { Text(placeholder) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun GroupItem(g: Group, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(g.name) },
        supportingContent = g.info?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        overlineContent = g.nameNative?.let { { Text(it, fontFamily = TextFont) } },
        trailingContent = { Text(formatCount(g.workCount), style = MaterialTheme.typography.labelMedium) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun WorkItem(w: Work, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(w.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        overlineContent = w.titleNative?.let { { Text(it, fontFamily = TextFont) } },
        supportingContent = w.info?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

fun formatCount(n: Int): String = when {
    n >= 10_000 -> "${n / 1000}k"
    n >= 1000 -> "%.1fk".format(n / 1000.0)
    else -> n.toString()
}

@Composable
fun HomeScreen(
    library: Library,
    prefs: ReadingPrefs,
    onGroup: (Long) -> Unit,
    onWork: (Work) -> Unit,
    onContinue: (Long) -> Unit,
    onSaved: () -> Unit,
    onAbout: () -> Unit,
    onSettings: () -> Unit,
    onChat: () -> Unit = {},
    onReference: () -> Unit = {},
    onGoTo: (GoToHit) -> Unit = {},
) {
    val groups = rememberQuery(library) { library.groups(null) }
    val lastRead = remember { prefs.lastRead() }
    val continueId = rememberQuery(library, lastRead) { lastRead?.let { library.findBook(it.workKey, it.bookRef) } }
    var filter by rememberSaveable { mutableStateOf("") }
    val folded = foldForSearch(filter.trim())
    val results = rememberQuery(library, folded) { if (folded.length >= 2) library.searchWorks(folded) else null }
    val hits = rememberGoTo(library, filter)

    ScreenScaffold(
        title = "ANE Reader",
        actions = {
            IconButton(onClick = onChat) { Icon(AppIcons.Chat, contentDescription = "AI chat and Reference") }
            IconButton(onClick = onSaved) { Icon(Icons.Filled.Star, contentDescription = "Saved translations") }
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
            IconButton(onClick = onAbout) { Icon(Icons.Filled.Info, contentDescription = "About") }
        },
    ) { padding ->
        if (groups == null) return@ScreenScaffold Loading(padding)
        // The search box sits above the list so typing never rebuilds it (which would drop focus).
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            SearchField(filter, { filter = it }, "Search titles or go to Gen 12:6")
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())) {
                if (folded.length >= 2) {
                    val r = results.orEmpty()
                    val g = hits.orEmpty()
                    goToItems(g, onGoTo)
                    if (results != null && r.isEmpty() && g.isEmpty()) item { Text("No titles match.", Modifier.padding(16.dp)) }
                    if (g.isNotEmpty() && r.isNotEmpty()) item(key = "titles-head") {
                        Text("Titles", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 16.dp, top = 8.dp))
                    }
                    items(r, key = { it.id }) { w -> WorkItem(w) { onWork(w) } }
                    return@LazyColumn
                }
                if (continueId != null && lastRead != null) {
                    item(key = "continue") {
                        Card(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .clickable { onContinue(continueId) },
                        ) {
                            ListItem(
                                overlineContent = { Text("Continue reading") },
                                headlineContent = { Text(lastRead.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                items(groups, key = { it.id }) { g ->
                    GroupItem(g) { onGroup(g.id) }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
fun GroupScreen(
    library: Library,
    groupId: Long,
    onBack: () -> Unit,
    onGroup: (Long) -> Unit,
    onWork: (Work) -> Unit,
) {
    val group = rememberQuery(library, groupId) { library.group(groupId) }
    val children = rememberQuery(library, groupId) { library.groups(groupId) }
    val works = rememberQuery(library, groupId) { library.works(groupId, limit = 50_000) }
    var filter by rememberSaveable { mutableStateOf("") }
    val path = rememberQuery(library, groupId) { library.groupPath(groupId).dropLast(1).joinToString(" › ") { it.name } }

    ScreenScaffold(title = group?.name ?: "", subtitle = path?.takeIf { it.isNotEmpty() }, onBack = onBack) { padding ->
        if (children == null || works == null) return@ScreenScaffold Loading(padding)
        val folded = foldForSearch(filter.trim())
        val shownWorks = if (folded.isEmpty()) works else works.filter {
            folded in foldForSearch(it.title) || (it.titleNative != null && folded in foldForSearch(it.titleNative))
        }
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (works.size > 30) SearchField(filter, { filter = it }, "Filter ${formatCount(works.size)} titles")
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = padding.calculateBottomPadding())) {
                group?.info?.let { info ->
                    item { Text(info, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
                }
                if (filter.isEmpty()) {
                    items(children, key = { "g${it.id}" }) { g ->
                        GroupItem(g) { onGroup(g.id) }
                        HorizontalDivider()
                    }
                }
                items(shownWorks, key = { "w${it.id}" }) { w -> WorkItem(w) { onWork(w) } }
            }
        }
    }
}

@Composable
fun BooksScreen(library: Library, workId: Long, onBack: () -> Unit, onBook: (Long) -> Unit) {
    val work = rememberQuery(library, workId) { library.work(workId) }
    val books = rememberQuery(library, workId) { library.books(workId) }
    ScreenScaffold(title = work?.title ?: "", subtitle = work?.titleNative, onBack = onBack) { padding ->
        if (books == null) return@ScreenScaffold Loading(padding)
        // Numbered chapters as a grid of buttons; anything else as a list.
        val numbered = books.all { (it.ref ?: "").length in 1..4 }
        if (numbered) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(64.dp),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(books, key = { it.id }) { b ->
                    OutlinedCard(
                        onClick = { onBook(b.id) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.aspectRatio(1f),
                    ) {
                        Box(Modifier.fillMaxSize(), Alignment.Center) {
                            Text(b.ref ?: "", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = padding) {
                items(books, key = { it.id }) { b ->
                    ListItem(headlineContent = { Text(b.label) }, modifier = Modifier.clickable { onBook(b.id) })
                    HorizontalDivider()
                }
            }
        }
    }
}
