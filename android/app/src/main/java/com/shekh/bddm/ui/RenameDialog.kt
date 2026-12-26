package com.shekh.bddm.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.data.FileRename

/**
 * Item 158: one small dialog for both "name it before downloading" and "rename a finished file".
 * [extension] is shown as fixed text after the field (it is kept). [onConfirm] returns an error
 * message to keep the dialog open, or null when done.
 */
@Composable
fun RenameDialog(
    title: String,
    initial: String,
    extension: String,
    confirmLabel: String = "Rename",
    onDismiss: () -> Unit,
    onConfirm: (String) -> String?,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    val ext = extension.trimStart('.')
    fun submit() { error = onConfirm(value.text.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BDDMTheme.colors.surface,
        shape = RoundedCornerShape(22.dp),
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it; error = null },
                    label = { Text("Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    isError = error != null,
                    suffix = if (ext.isNotEmpty()) ({ Text(".$ext") }) else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                val bad = FileRename.changedCharacters(value.text)
                val msg = error ?: if (bad.isNotEmpty()) "These characters are not allowed in a file name and will be replaced by a space: $bad" else null
                if (msg != null) {
                    Text(
                        msg, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { submit() }, enabled = value.text.isNotBlank()) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
