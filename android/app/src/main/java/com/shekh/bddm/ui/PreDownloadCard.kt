package com.shekh.bddm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.data.formatBytes

/**
 * Item 136: the fields of BDDM's pre-download dialog: an editable name, the folder,
 * the size and the free space on the phone. Used by the external-browser popup and
 * by the in-app confirm sheet. Rounded cards, BDDM's own look.
 */
@Composable
fun PreDownloadFields(
    name: String,
    onName: (String) -> Unit,
    size: Long,
    sizeIsEstimate: Boolean,
    folder: String,
    folders: List<Pair<String, String>>,
    onFolder: (String) -> Unit,
    freeBytes: Long,
    nameLabel: String = "File name",
) {
    OutlinedTextField(
        value = name,
        onValueChange = onName,
        label = { Text(nameLabel) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    FolderPicker(folder, folders, onFolder)
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        InfoTile("Size", if (size > 0) (if (sizeIsEstimate) "≈ " else "") + formatBytes(size) else "Unknown", Modifier.weight(1f))
        InfoTile("Free on phone", if (freeBytes > 0) formatBytes(freeBytes) else "Unknown", Modifier.weight(1f))
    }
    if (PreDownloadCheck.notEnoughSpace(size, freeBytes)) {
        Text(
            "Not enough free space for this file.",
            color = MaterialTheme.colorScheme.error,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun FolderPicker(folder: String, folders: List<Pair<String, String>>, onFolder: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = folders.firstOrNull { it.first == folder }?.second ?: folder
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(BDDMTheme.colors.neutral)
                .border(1.dp, BDDMTheme.colors.border, RoundedCornerShape(14.dp))
                .clickable(enabled = folders.isNotEmpty()) { open = true }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Save to", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (folders.isNotEmpty()) Icon(Icons.Default.KeyboardArrowDown, "Choose folder")
        }
        DropdownMenu(open, { open = false }) {
            folders.forEach { (path, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    leadingIcon = { if (path == folder) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { open = false; onFolder(path) },
                )
            }
        }
    }
}

@Composable
private fun InfoTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(BDDMTheme.colors.neutral)
            .border(1.dp, BDDMTheme.colors.border, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = TabularNumeralStyle, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = BDDMTheme.colors.text, maxLines = 1)
    }
}

/** Pure checks for the dialog. */
object PreDownloadCheck {
    fun notEnoughSpace(size: Long, free: Long): Boolean = size > 0 && free > 0 && size > free
    fun canStart(name: String, size: Long, free: Long): Boolean = name.isNotBlank() && !notEnoughSpace(size, free)
}
