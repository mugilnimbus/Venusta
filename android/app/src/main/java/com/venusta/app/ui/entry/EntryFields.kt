package com.venusta.app.ui.entry

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.ExpenseSet
import com.venusta.app.ui.EntryEditorHeader
import com.venusta.app.ui.MAX_ATTACHMENTS_PER_ENTRY
import com.venusta.app.ui.openAttachment
import com.venusta.app.ui.readAttachment
import com.venusta.app.ui.rememberEntryDraft
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateSelector(label: String, date: LocalDate, onDateChange: (LocalDate) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = modifier.fillMaxWidth()) {
        Icon(Icons.Default.EventRepeat, null)
        Spacer(Modifier.width(8.dp))
        Text("$label: ${date.format(DateTimeFormatter.ofPattern("d MMMM yyyy"))}")
    }
    if (open) DatePickerPopup(date, onDateChange) { open = false }
}

@Composable
fun <T> SelectItemDialog(title: String, items: List<T>, label: (T) -> String, onDismiss: () -> Unit, onSelect: (T) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { item -> OutlinedButton(onClick = { onSelect(item) }, modifier = Modifier.fillMaxWidth()) { Text(label(item)) } }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** "14:30", or "1430" and "930" from a number keypad without a colon. */
internal fun parseMinuteOfDay(value: String): Int? {
    if (value.isBlank()) return null
    val trimmed = value.trim().replace('.', ':')
    val parts = if (':' !in trimmed && trimmed.length in 3..4 && trimmed.all(Char::isDigit)) listOf(trimmed.dropLast(2), trimmed.takeLast(2)) else trimmed.split(':')
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    return if (hour in 0..23 && minute in 0..59) hour * 60 + minute else null
}

/** Attachments as one row: tap to add; each file shows as a small chip under the row. */
@Composable
internal fun FilesLine(attachments: List<EntryAttachment>, onChange: (List<EntryAttachment>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val selected = uris.take((MAX_ATTACHMENTS_PER_ENTRY - attachments.size).coerceAtLeast(0))
        scope.launch {
            val added = mutableListOf<EntryAttachment>()
            selected.forEach { uri -> readAttachment(context, uri).onSuccess { added += it }.onFailure { error = it.message ?: "Could not attach file" } }
            if (added.isNotEmpty()) onChange((attachments + added).distinctBy { it.id }.take(MAX_ATTACHMENTS_PER_ENTRY))
        }
    }
    val full = attachments.size >= MAX_ATTACHMENTS_PER_ENTRY
    DetailLine(
        Icons.Default.AttachFile, "Files",
        onClick = if (full) null else ({ error = null; launcher.launch(arrayOf("image/*", "application/pdf", "text/*", "application/octet-stream")) })
    ) {
        LineValue(
            when {
                attachments.isEmpty() -> "Add"
                full -> "${attachments.size} of $MAX_ATTACHMENTS_PER_ENTRY"
                else -> "${attachments.size} · Add"
            },
            prompt = attachments.isEmpty()
        )
    }
    if (attachments.isNotEmpty() || error != null) Column(Modifier.padding(start = 48.dp, end = 14.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        attachments.forEach { attachment ->
            InputChip(
                selected = false, onClick = { openAttachment(context, attachment) },
                label = { Text(attachment.fileName, maxLines = 1) },
                trailingIcon = {
                    IconButton(onClick = { onChange(attachments.filterNot { it.id == attachment.id }) }, modifier = Modifier.size(24.dp)) { Icon(Icons.Default.Close, "Remove ${attachment.fileName}") }
                }
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
fun CreateExpenseSetDialog(existing: ExpenseSet? = null, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    val draft = rememberEntryDraft("expense-set", existing?.id)
    var name by draft.remember("name") { mutableStateOf(existing?.name.orEmpty()) }
    var description by draft.remember("description") { mutableStateOf(existing?.description.orEmpty()) }
    AlertDialog(onDismissRequest = {}, title = { EntryEditorHeader(if (existing == null) "Create expense set" else "Edit expense set", draft, existing != null, onDismiss) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(name, { name = it.take(120) }, label = { Text("Name") }, placeholder = { Text("Japan trip") }, singleLine = true)
            OutlinedTextField(description, { description = it.take(500) }, label = { Text("Description (optional)") })
        }
    }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { draft.save { onSave(name, description) }; onDismiss() }) { Text("Save") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}
