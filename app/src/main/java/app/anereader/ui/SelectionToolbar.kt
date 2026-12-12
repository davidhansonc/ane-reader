package app.anereader.ui

import android.content.ClipboardManager
import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import app.anereader.data.AiAction

/**
 * Replaces the standard text-selection menu in the reader with
 * Translate / Parse / Define / Explain / Reference / Copy / Select all.
 *
 * Compose doesn't hand the selected text to a custom toolbar, so for the AI
 * actions we trigger Copy and read the text back from the clipboard.
 */
class ReaderTextToolbar(
    private val view: View,
    private val onAiAction: (AiAction, String) -> Unit,
    private val onReference: (String) -> Unit = {},
) : TextToolbar {

    private var actionMode: ActionMode? = null
    private var rect: Rect = Rect.Zero
    private var onCopy: (() -> Unit)? = null
    private var onSelectAll: (() -> Unit)? = null

    override var status: TextToolbarStatus = TextToolbarStatus.Hidden
        private set

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        this.rect = rect
        onCopy = onCopyRequested
        onSelectAll = onSelectAllRequested
        val mode = actionMode
        if (mode == null) {
            status = TextToolbarStatus.Shown
            actionMode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        } else {
            mode.invalidate()
            mode.invalidateContentRect()
        }
    }

    override fun hide() {
        status = TextToolbarStatus.Hidden
        actionMode?.finish()
        actionMode = null
    }

    private fun clipboardText(): String {
        val cm = view.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(view.context)?.toString().orEmpty()
    }

    private val callback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            populate(menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.clear()
            populate(menu)
            return true
        }

        private fun populate(menu: Menu) {
            if (onCopy != null) {
                AiAction.entries.forEachIndexed { i, a -> menu.add(Menu.NONE, i, i, a.label) }
                menu.add(Menu.NONE, ID_REFERENCE, 9, "Reference")
                menu.add(Menu.NONE, ID_COPY, 10, android.R.string.copy)
            }
            if (onSelectAll != null) menu.add(Menu.NONE, ID_SELECT_ALL, 11, android.R.string.selectAll)
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (val id = item.itemId) {
                ID_COPY -> onCopy?.invoke()
                ID_REFERENCE -> {
                    onCopy?.invoke()
                    val text = clipboardText().replace(Regex("\\s+"), " ").trim()
                    if (text.isNotEmpty()) onReference(text)
                }
                ID_SELECT_ALL -> {
                    onSelectAll?.invoke()
                    return true      // keep the menu open on the larger selection
                }
                else -> {
                    val action = AiAction.entries.getOrNull(id) ?: return false
                    onCopy?.invoke()
                    val text = clipboardText().replace(Regex("\\s+"), " ").trim()
                    if (text.isNotEmpty()) onAiAction(action, text)
                }
            }
            hide()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            status = TextToolbarStatus.Hidden
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
            outRect.set(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
        }
    }

    private companion object {
        const val ID_COPY = 100
        const val ID_SELECT_ALL = 101
        const val ID_REFERENCE = 102
    }
}
