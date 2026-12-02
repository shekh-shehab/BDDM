package com.shekh.bddm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Item 121 / 136: confirm card shown over a translucent activity: editable name,
 * folder choice, size and free space, then Start. All copy is English.
 */
@Composable
fun HandoffConfirmCard(
    fileName: String,
    size: Long,
    folder: String,
    folders: List<Pair<String, String>> = emptyList(),
    freeBytes: (String) -> Long = { 0L },
    onFolder: (String) -> Unit = {},
    onStart: (name: String) -> Unit,
    onCancel: () -> Unit,
    /** Item 64: shown only while the phone is paired with a PC. */
    onSendToPc: (() -> Unit)? = null,
) {
    var name by remember { mutableStateOf(fileName.ifBlank { "download" }) }
    var edited by remember { mutableStateOf(false) }
    // A name found later (Content-Disposition) replaces the guess unless the user typed one.
    LaunchedEffect(fileName) { if (!edited && fileName.isNotBlank()) name = fileName }
    val free = remember(folder) { freeBytes(folder) }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onCancel,
                ),
        )
        Card(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 22.dp)
                .fillMaxWidth()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
            shape = RoundedCornerShape(26.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 20.dp)) {
                Text("Download with BDDM", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                Spacer(Modifier.height(14.dp))
                PreDownloadFields(
                    name = name,
                    onName = { name = it; edited = true },
                    size = size,
                    sizeIsEstimate = false,
                    folder = folder,
                    folders = folders,
                    onFolder = onFolder,
                    freeBytes = free,
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onSendToPc != null) {
                        TextButton(onClick = onSendToPc) { Text("Send to PC") }
                        Spacer(Modifier.weight(1f))
                    }
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onStart(if (edited) name.trim() else "") },
                        enabled = PreDownloadCheck.canStart(name, size, free),
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("Start") }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}
