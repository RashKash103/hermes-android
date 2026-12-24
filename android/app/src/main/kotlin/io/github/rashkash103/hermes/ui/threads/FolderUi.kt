package io.github.rashkash103.hermes.ui.threads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.core.graphics.toColorInt
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.FOLDER_COLORS
import io.github.rashkash103.hermes.data.Folder
import io.github.rashkash103.hermes.data.FolderRepository

/** What the thread list can do with folders. */
class FolderActions(
  val onSelect: (String?) -> Unit = {},
  /** Name, colour, and a thread to file in the new folder (else it opens). */
  val onCreate: (String, String?, String?) -> Unit = { _, _, _ -> },
  val onEdit: (String, String, String?) -> Unit = { _, _, _ -> },
  val onDelete: (String) -> Unit = {},
  val onMove: (threadId: String, folderId: String?) -> Unit = { _, _ -> },
  val onDismissNotice: () -> Unit = {},
)

/** A folder's colour, or the theme's when it has none. */
@Composable
internal fun folderColor(hex: String?): Color =
  hex?.let { runCatching { Color(it.toColorInt()) }.getOrNull() } ?: MaterialTheme.colorScheme.primary

/** "All", one chip per folder, and "New folder": picks what the list below shows. */
@Composable
internal fun FolderChips(
  folders: List<Folder>,
  selected: String?,
  onSelect: (String?) -> Unit,
  onNew: () -> Unit,
  modifier: Modifier = Modifier,
  canCreate: Boolean = true,
) {
  Row(
    modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("folder-chips"),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    FilterChip(
      selected = selected == null,
      onClick = { onSelect(null) },
      label = { Text("All") },
      modifier = Modifier.testTag("folder-all"),
    )
    folders.forEach { f ->
      val tint = folderColor(f.color)
      FilterChip(
        selected = selected == f.id,
        onClick = { onSelect(if (selected == f.id) null else f.id) },
        label = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_folder), contentDescription = null, tint = tint, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
        modifier = Modifier.testTag("folder-${f.id}"),
      )
    }
    FilterChip(
      selected = false,
      onClick = onNew,
      enabled = canCreate,
      label = { Text("New folder") },
      leadingIcon = { Icon(painterResource(R.drawable.ic_create_new_folder), contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
      modifier = Modifier.testTag("folder-new"),
    )
  }
}

/** The open folder's name and count, with Edit and Delete. */
@Composable
internal fun FolderHeader(folder: Folder, onEdit: () -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
  var menu by remember { mutableStateOf(false) }
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Icon(painterResource(R.drawable.ic_folder), contentDescription = null, tint = folderColor(folder.color), modifier = Modifier.padding(start = 4.dp, end = 12.dp))
    Column(Modifier.weight(1f)) {
      Text(folder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
      Text(
        if (folder.count == 1) "1 thread" else "${folder.count} threads",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Box {
      IconButton(onClick = { menu = true }, modifier = Modifier.testTag("folder-menu")) {
        Icon(painterResource(R.drawable.ic_more_vert), contentDescription = "Folder options")
      }
      DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        DropdownMenuItem(
          text = { Text("Rename or recolour") },
          leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
          onClick = {
            menu = false
            onEdit()
          },
          modifier = Modifier.testTag("folder-edit"),
        )
        DropdownMenuItem(
          text = { Text("Delete folder") },
          leadingIcon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
          onClick = {
            menu = false
            onDelete()
          },
          modifier = Modifier.testTag("folder-delete"),
        )
      }
    }
  }
}

/** Name and colour for a new folder, or new ones for [folder]. */
@Composable
internal fun FolderDialog(folder: Folder?, onConfirm: (String, String?) -> Unit, onDismiss: () -> Unit) {
  var name by rememberSaveable { mutableStateOf(folder?.name.orEmpty()) }
  var color by rememberSaveable { mutableStateOf(folder?.color) }
  val valid = name.isNotBlank()
  AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Icon(painterResource(if (folder == null) R.drawable.ic_create_new_folder else R.drawable.ic_edit), contentDescription = null) },
    title = { Text(if (folder == null) "New folder" else "Edit folder") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it.take(FolderRepository.MAX_NAME) },
          label = { Text("Name") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
          modifier = Modifier.fillMaxWidth().testTag("folder-name"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = 4) {
          Swatch(null, color == null) { color = null }
          FOLDER_COLORS.forEach { hex -> Swatch(hex, color.equals(hex, ignoreCase = true)) { color = hex } }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { onConfirm(name.trim(), color) }, enabled = valid, modifier = Modifier.testTag("folder-save")) {
        Text(if (folder == null) "Create" else "Save")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

@Composable
private fun Swatch(hex: String?, selected: Boolean, onClick: () -> Unit) {
  val c = folderColor(hex)
  val ring = MaterialTheme.colorScheme.onSurface
  Box(
    Modifier
      .size(36.dp)
      .then(if (selected) Modifier.border(2.dp, ring, CircleShape).padding(4.dp) else Modifier)
      .background(c, CircleShape)
      .clickable(role = Role.RadioButton, onClick = onClick)
      .semantics {
        this.selected = selected
        contentDescription = if (hex == null) "Theme colour" else "Colour $hex"
      },
    contentAlignment = Alignment.Center,
  ) {
    if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(18.dp))
  }
}

@Composable
internal fun DeleteFolderDialog(folder: Folder, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
    title = { Text("Delete “${folder.name}”?") },
    text = { Text("Its threads stay; they just won't be in a folder.") },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("folder-delete-confirm")) { Text("Delete") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}

/** Where to file thread [label]: a folder, none, or a new one. [current] is the folder it's shown in. */
@Composable
internal fun MoveToFolderSheet(
  label: String,
  folders: List<Folder>,
  current: String?,
  onPick: (String?) -> Unit,
  onNewFolder: () -> Unit,
  onDismiss: () -> Unit,
  onArchive: (() -> Unit)? = null,
  hidden: Boolean = false,
  onHide: ((Boolean) -> Unit)? = null,
  onRename: (() -> Unit)? = null,
  pinned: Boolean = false,
  onPin: ((Boolean) -> Unit)? = null,
  unread: Boolean = false,
  onMarkUnread: ((Boolean) -> Unit)? = null,
) {
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    modifier = Modifier.testTag("move-sheet"),
  ) {
    MoveToFolderContent(label, folders, current, onPick, onNewFolder, onArchive, hidden, onHide, onRename, pinned, onPin, unread, onMarkUnread)
  }
}

@Composable
internal fun MoveToFolderContent(
  label: String,
  folders: List<Folder>,
  current: String?,
  onPick: (String?) -> Unit,
  onNewFolder: () -> Unit,
  onArchive: (() -> Unit)? = null,
  hidden: Boolean = false,
  onHide: ((Boolean) -> Unit)? = null,
  onRename: (() -> Unit)? = null,
  pinned: Boolean = false,
  onPin: ((Boolean) -> Unit)? = null,
  unread: Boolean = false,
  onMarkUnread: ((Boolean) -> Unit)? = null,
) {
  Column {
    val actions = onRename != null || onPin != null || onMarkUnread != null
    Text(
      if (actions) label else "Move “$label”",
      style = MaterialTheme.typography.titleMedium,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
    )
    val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    if (onRename != null) {
      ListItem(
        colors = colors,
        leadingContent = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
        headlineContent = { Text("Rename") },
        modifier = Modifier.clickable(onClick = onRename).testTag("thread-rename"),
      )
    }
    if (onPin != null) {
      ListItem(
        colors = colors,
        leadingContent = { Icon(painterResource(if (pinned) R.drawable.ic_keep_off else R.drawable.ic_keep), contentDescription = null) },
        headlineContent = { Text(if (pinned) "Unpin" else "Pin") },
        supportingContent = { Text(if (pinned) "Back in order by date" else "At the top of the list, here and in Hermes") },
        modifier = Modifier.clickable { onPin(!pinned) }.testTag("thread-pin"),
      )
    }
    if (onMarkUnread != null) {
      ListItem(
        colors = colors,
        leadingContent = {
          Icon(painterResource(if (unread) R.drawable.ic_mark_chat_read else R.drawable.ic_mark_chat_unread), contentDescription = null)
        },
        headlineContent = { Text(if (unread) "Mark as read" else "Mark as unread") },
        modifier = Modifier.clickable { onMarkUnread(!unread) }.testTag("thread-unread"),
      )
    }
    if (actions) {
      HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
      Text(
        "Move to",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
      )
    }
    folders.forEach { f ->
      ListItem(
        colors = colors,
        leadingContent = { Icon(painterResource(R.drawable.ic_folder), contentDescription = null, tint = folderColor(f.color)) },
        headlineContent = { Text(f.name) },
        trailingContent = { if (f.id == current) Icon(painterResource(R.drawable.ic_check), contentDescription = "Here now") },
        modifier = Modifier.clickable(enabled = f.id != current) { onPick(f.id) }.testTag("move-to-${f.id}"),
      )
    }
    ListItem(
      colors = colors,
      leadingContent = { Icon(painterResource(R.drawable.ic_folder_off), contentDescription = null) },
      headlineContent = { Text("No folder") },
      modifier = Modifier.clickable { onPick(null) }.testTag("move-to-none"),
    )
    ListItem(
      colors = colors,
      leadingContent = { Icon(painterResource(R.drawable.ic_create_new_folder), contentDescription = null) },
      headlineContent = { Text("New folder…") },
      modifier = Modifier.clickable(onClick = onNewFolder).padding(bottom = if (onArchive == null && onHide == null) 16.dp else 0.dp).testTag("move-to-new"),
    )
    if (onArchive != null || onHide != null) HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    if (onHide != null) {
      ListItem(
        colors = colors,
        leadingContent = { Icon(painterResource(if (hidden) R.drawable.ic_visibility else R.drawable.ic_visibility_off), contentDescription = null) },
        headlineContent = { Text(if (hidden) "Show in the list" else "Hide") },
        supportingContent = { Text(if (hidden) "Back among your threads" else "Out of the list, still live and found by search") },
        modifier = Modifier.clickable { onHide(!hidden) }.padding(bottom = if (onArchive == null) 16.dp else 0.dp).testTag("move-hide"),
      )
    }
    if (onArchive != null) {
      ListItem(
        colors = colors,
        leadingContent = { Icon(painterResource(R.drawable.ic_archive), contentDescription = null) },
        headlineContent = { Text("Archive") },
        supportingContent = { Text("Out of the list, messages kept") },
        modifier = Modifier.clickable(onClick = onArchive).padding(bottom = 16.dp).testTag("move-archive"),
      )
    }
  }
}


/** A new title for thread [current]: empty or unchanged can't be saved. */
@Composable
internal fun RenameThreadDialog(current: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
  var text by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = androidx.compose.ui.text.input.TextFieldValue.Saver) {
    androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(current, androidx.compose.ui.text.TextRange(0, current.length)))
  }
  val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
  val name = text.text.trim()
  val ok = name.isNotEmpty() && name != current.trim()
  androidx.compose.material3.AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Rename thread") },
    text = {
      androidx.compose.material3.OutlinedTextField(
        value = text,
        onValueChange = { if (it.text.length <= io.github.rashkash103.hermes.data.FolderRepository.MAX_TITLE) text = it },
        singleLine = true,
        label = { Text("Title") },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
          capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
          imeAction = androidx.compose.ui.text.input.ImeAction.Done,
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (ok) onConfirm(name) }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("rename-field"),
      )
    },
    confirmButton = { androidx.compose.material3.TextButton(onClick = { onConfirm(name) }, enabled = ok, modifier = Modifier.testTag("rename-save")) { Text("Rename") } },
    dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
  androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
}
