package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.QuickCommandItem
import com.example.ui.SavedNote
import com.example.ui.SkimUiState

@Composable
fun ActionsScreen(
    state: SkimUiState,
    onRunCommand: (String) -> Unit,
    onReadScreen: () -> Unit,
    onAddNote: (String, String) -> Unit,
    onDeleteNote: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var showNoteDialog by remember { mutableStateOf(false) }

    val commands = remember {
        listOf(
            QuickCommandItem("torch", "Flashlight", "", "flashlight", "Device", "flash"),
            QuickCommandItem("vol_up", "Volume +", "", "volume up", "Device", "vol_up"),
            QuickCommandItem("vol_dn", "Volume -", "", "volume down", "Device", "vol_down"),
            QuickCommandItem("battery", "Battery", "", "battery", "Device", "battery"),
            QuickCommandItem("ram", "RAM", "", "ram", "Device", "ram"),
            QuickCommandItem("storage", "Storage", "", "storage", "Device", "storage"),
            QuickCommandItem("read", "Read Screen", "", "read screen", "Screen", "read", true),
            QuickCommandItem("scroll", "Scroll", "", "scroll down", "Screen", "scroll", true),
            QuickCommandItem("home", "Home", "", "home", "Screen", "home", true),
            QuickCommandItem("notifs", "Shade", "", "notifications", "Screen", "notifs", true),
            QuickCommandItem("wifi", "Wi-Fi", "", "wifi settings", "Shortcuts", "wifi"),
            QuickCommandItem("bt", "Bluetooth", "", "bluetooth settings", "Shortcuts", "bt"),
            QuickCommandItem("display", "Display", "", "display settings", "Shortcuts", "display"),
            QuickCommandItem("calc", "Calculator", "", "calculator", "Shortcuts", "calc"),
            QuickCommandItem("camera", "Camera", "", "camera", "Shortcuts", "camera"),
            QuickCommandItem("timer", "5m Timer", "", "timer 5 min", "Shortcuts", "timer"),
            QuickCommandItem("browser", "Browser", "", "browser", "Shortcuts", "browser"),
            QuickCommandItem("settings", "Settings", "", "settings", "Shortcuts", "settings")
        )
    }
    val grouped = remember(commands) { commands.groupBy { it.category } }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 680.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "Actions",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }

        grouped.forEach { (category, items) ->
            item(key = "header_$category") {
                Text(
                    text = category,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            item(key = "grid_$category") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { cmd ->
                                MinimalActionTile(
                                    item = cmd,
                                    dimmed = cmd.requiresAccessibility && !state.accessibilityConnected,
                                    onClick = {
                                        if (cmd.id == "read") onReadScreen()
                                        else onRunCommand(cmd.command)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        item(key = "notes_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Notes",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(
                    onClick = { showNoteDialog = true },
                    modifier = Modifier.testTag("add_note_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = "New note",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        if (state.savedNotes.isEmpty()) {
            item(key = "empty_notes") {
                Text(
                    text = "No notes saved yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        } else {
            items(state.savedNotes, key = { "note_${it.id}" }) { note ->
                MinimalNoteRow(note = note, onDelete = { onDeleteNote(note.id) })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    if (showNoteDialog) {
        NewNoteDialog(
            onDismiss = { showNoteDialog = false },
            onSave = { title, body ->
                onAddNote(title, body)
                showNoteDialog = false
            }
        )
    }
}

@Composable
private fun MinimalActionTile(
    item: QuickCommandItem,
    dimmed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.testTag("action_tile_${item.id}")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = iconForKey(item.iconKey),
                contentDescription = item.title,
                tint = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MinimalNoteRow(note: SavedNote, onDelete: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(note.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            Text(note.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_note_${note.id}")) {
            Icon(ImageVector.vectorResource(R.drawable.ic_delete_outline), contentDescription = "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun NewNoteDialog(onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.testTag("note_title_input"))
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Note") }, minLines = 2, modifier = Modifier.testTag("note_body_input"))
            }
        },
        confirmButton = {
            Button(onClick = { onSave(title, body) }, enabled = body.isNotBlank(), modifier = Modifier.testTag("save_note_confirm_button")) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun iconForKey(key: String): ImageVector = when (key) {
    "flash" -> ImageVector.vectorResource(R.drawable.ic_flashlight_on)
    "vol_up" -> ImageVector.vectorResource(R.drawable.ic_volume_up)
    "vol_down" -> ImageVector.vectorResource(R.drawable.ic_volume_down)
    "battery" -> ImageVector.vectorResource(R.drawable.ic_battery_std)
    "ram" -> ImageVector.vectorResource(R.drawable.ic_memory)
    "storage" -> ImageVector.vectorResource(R.drawable.ic_storage)
    "read" -> ImageVector.vectorResource(R.drawable.ic_center_focus_weak)
    "scroll" -> ImageVector.vectorResource(R.drawable.ic_vertical_align_bottom)
    "home" -> Icons.Outlined.Home
    "notifs" -> Icons.Outlined.Notifications
    "wifi" -> ImageVector.vectorResource(R.drawable.ic_wifi)
    "bt" -> ImageVector.vectorResource(R.drawable.ic_bluetooth)
    "display" -> ImageVector.vectorResource(R.drawable.ic_brightness_6)
    "calc" -> ImageVector.vectorResource(R.drawable.ic_calculate)
    "camera" -> ImageVector.vectorResource(R.drawable.ic_camera_alt)
    "timer" -> ImageVector.vectorResource(R.drawable.ic_timer)
    "browser" -> ImageVector.vectorResource(R.drawable.ic_language)
    else -> Icons.Outlined.Settings
}
