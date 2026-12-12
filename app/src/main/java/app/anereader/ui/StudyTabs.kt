package app.anereader.ui

import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** The AI chat and Reference share one top-bar button; these tabs switch between them. */
@Composable
fun StudyTabs(selected: Int, onChat: () -> Unit, onReference: () -> Unit) {
    TabRow(selectedTabIndex = selected) {
        Tab(selected = selected == 0, onClick = { if (selected != 0) onChat() }, text = { Text("AI chat") })
        Tab(selected = selected == 1, onClick = { if (selected != 1) onReference() }, text = { Text("Reference") })
    }
}
