package com.shekh.bddm.browser

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.data.TabState
import com.shekh.bddm.ui.BDDMTheme
import com.shekh.bddm.ui.TabularNumeralStyle

@Composable
fun TabSwitcher(
    tabs: List<TabState>,
    currentId: String,
    incognitoSpace: Boolean,
    thumbs: Map<String, Bitmap?>,
    favicons: Map<String, Bitmap?>,
    onSelect: (TabState) -> Unit,
    onClose: (TabState) -> Unit,
    onNewTab: (incognito: Boolean) -> Unit,
    onCloseAll: () -> Unit,
    onCloseOthers: () -> Unit,
    onDismiss: () -> Unit,
    onToggleIncognitoSpace: () -> Unit,
    onMessage: (String) -> Unit,
) {
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val c = BDDMTheme.colors
    var confirmCloseAll by remember { mutableStateOf(false) }

    val visible = tabs.filter { it.incognito == incognitoSpace }
        .filter {
            query.isBlank() || it.title.contains(query, true) || it.url.contains(query, true)
        }
    val count = tabs.count { it.incognito == incognitoSpace }

    // Item 182: open the grid already positioned on the current tab instead of at the top.
    // The initial index is read once, so typing in search or closing tabs never jumps the grid.
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = visible.indexOfFirst { it.id == currentId }.coerceAtLeast(0),
    )
    var centeredOnOpen by remember { mutableStateOf(false) }
    LaunchedEffect(gridState) {
        if (centeredOnOpen) return@LaunchedEffect
        // Wait until the grid has been laid out so item and viewport sizes are known.
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
        val index = visible.indexOfFirst { it.id == currentId }
        if (index >= 0) gridState.centerItem(index)
        centeredOnOpen = true
    }

    Box(Modifier.fillMaxSize().background(c.page).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (incognitoSpace) "Private ($count)" else "Tabs ($count)",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.text,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { searchOpen = !searchOpen }) { Icon(Icons.Default.Search, "Search tabs", tint = c.text) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Menu", tint = c.text) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Close all") }, onClick = { menu = false; confirmCloseAll = true })
                        DropdownMenuItem(text = { Text("Close other tabs") }, onClick = { menu = false; onCloseOthers() })
                    }
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close", tint = c.text) }
            }
            if (searchOpen) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    singleLine = true,
                    placeholder = { Text("Search tabs") },
                    shape = RoundedCornerShape(24.dp),
                )
            }
            if (visible.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        if (incognitoSpace) "No private tabs" else "No tabs",
                        color = c.textSecondary,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = gridState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 140.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(visible, key = { it.id }) { t ->
                        TabCard(
                            tab = t,
                            active = t.id == currentId,
                            thumb = thumbs[t.id],
                            favicon = favicons[t.id],
                            onSelect = { onSelect(t) },
                            onClose = { onClose(t) },
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { onNewTab(incognitoSpace) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 96.dp),
            containerColor = c.accent,
            contentColor = Color.White,
            shape = RoundedCornerShape(16.dp),
        ) { Icon(Icons.Default.Add, "New tab") }

        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(c.surface)
                .border(1.dp, c.border, RoundedCornerShape(28.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PillIcon(selected = !incognitoSpace, onClick = { if (incognitoSpace) onToggleIncognitoSpace() }) {
                Box(
                    Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                        .then(if (!incognitoSpace) Modifier.background(c.accentContainer) else Modifier)
                        .border(1.5.dp, if (!incognitoSpace) c.accent else c.textSecondary, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "${tabs.count { !it.incognito }}",
                        fontSize = 13.sp,
                        style = TabularNumeralStyle,
                        fontWeight = FontWeight.Bold,
                        color = if (!incognitoSpace) c.onAccentContainer else c.textSecondary,
                    )
                }
            }
            PillIcon(selected = incognitoSpace, onClick = { if (!incognitoSpace) onToggleIncognitoSpace() }) {
                Icon(Icons.Outlined.VisibilityOff, "Private tabs", tint = if (incognitoSpace) c.accent else c.textSecondary, modifier = Modifier.size(26.dp))
            }
            PillIcon(selected = false, onClick = { onMessage("Tab groups are not in this version yet.") }) {
                Icon(Icons.Default.GridView, "Tab groups", tint = c.textSecondary, modifier = Modifier.size(26.dp))
            }
            PillIcon(selected = false, onClick = { onMessage("Tab sync is not available yet.") }) {
                Icon(Icons.Default.Cloud, "Synced tabs", tint = c.textSecondary, modifier = Modifier.size(26.dp))
            }
            PillIcon(selected = false, onClick = { confirmCloseAll = true }) {
                Icon(Icons.Default.Delete, "Close all", tint = c.textSecondary, modifier = Modifier.size(26.dp))
            }
        }
    }

    if (confirmCloseAll) {
        AlertDialog(
            onDismissRequest = { confirmCloseAll = false },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text(if (incognitoSpace) "Close all private tabs?" else "Close all tabs?") },
            confirmButton = {
                TextButton(onClick = { confirmCloseAll = false; onCloseAll() }) { Text("Close all") }
            },
            dismissButton = { TextButton(onClick = { confirmCloseAll = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Item 182: scroll so the item at [index] sits in the middle of the visible grid area
 * (the area not covered by content padding). Near the start or end of the list the
 * scroll is clamped by the grid itself, so the item stays as close to the middle as possible.
 */
private suspend fun LazyGridState.centerItem(index: Int) {
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    // Coordinates are relative to the content area: 0 is just after beforeContentPadding.
    val areaTop = 0
    val areaBottom = info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding
    val areaCenter = (areaTop + areaBottom) / 2
    val itemCenter = item.offset.y + item.size.height / 2
    val delta = itemCenter - areaCenter
    if (delta != 0) scroll { scrollBy(delta.toFloat()) }
}

@Composable
private fun PillIcon(selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun TabCard(
    tab: TabState,
    active: Boolean,
    thumb: Bitmap?,
    favicon: Bitmap?,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val c = BDDMTheme.colors
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .aspectRatio(0.78f)
            .clip(shape)
            .background(c.surface)
            .then(if (active) Modifier.border(2.dp, c.accent, shape) else Modifier.border(1.dp, c.border, shape))
            .clickable(onClick = onSelect)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (favicon != null) {
                Image(favicon.asImageBitmap(), null, modifier = Modifier.size(16.dp).clip(RoundedCornerShape(3.dp)))
            } else {
                Box(Modifier.size(16.dp).clip(RoundedCornerShape(3.dp)).background(c.neutral))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                tab.title.ifBlank { if (tab.incognito) "Private tab" else "New tab" },
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Default.Close,
                "Close tab",
                tint = c.textSecondary,
                modifier = Modifier.size(28.dp).clickable(onClick = onClose).padding(4.dp),
            )
        }
        Box(
            Modifier.fillMaxSize().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(c.neutral)
        ) {
            if (thumb != null) {
                Image(
                    thumb.asImageBitmap(),
                    contentDescription = tab.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        tab.url.ifBlank { "Blank tab" }.removePrefix("https://").removePrefix("http://"),
                        color = c.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 3,
                    )
                }
            }
        }
    }
}
