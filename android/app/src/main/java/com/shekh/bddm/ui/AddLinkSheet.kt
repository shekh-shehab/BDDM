package com.shekh.bddm.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.browser.ThumbCache
import com.shekh.bddm.data.EarlyDownload
import com.shekh.bddm.data.LinkPaste
import com.shekh.bddm.data.isMagnet
import com.shekh.bddm.data.PendingDownload
import com.shekh.bddm.data.YtDlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun online(ctx: Context): Boolean = try {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
    caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
} catch (_: Exception) { true }

/**
 * Add URL (item 115). A plain file link behaves as before. A YouTube / TikTok / Instagram /
 * Facebook link shows the video's name, thumbnail, length and quality choices first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddLinkSheet(
    initial: String,
    onDismiss: () -> Unit,
    onStartFile: (url: String, later: Boolean) -> Unit,
    onStartVideo: (PendingDownload, later: Boolean) -> Unit,
    /** Item 151: the early button, pressed while the video details are still loading. */
    onStartEarly: (url: String, site: LinkPaste.Site) -> Unit = { _, _ -> },
    /** Item 64: shown only while the phone is paired with a PC. */
    onSendToPc: ((url: String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var text by remember { mutableStateOf(initial) }
    var attempt by remember { mutableStateOf(0) }
    var state by remember { mutableStateOf<LinkPaste.State>(LinkPaste.State.Idle) }
    var picked by remember { mutableStateOf("") }
    val url = remember(text) { LinkPaste.extract(text) }
    val site = remember(url) { url?.let { LinkPaste.siteOf(it) } }

    LaunchedEffect(url, attempt) {
        picked = ""
        val u = url
        val s = site
        if (u == null || s == null) { state = LinkPaste.State.Idle; return@LaunchedEffect }
        state = LinkPaste.State.Loading
        delay(350) // wait for typing/pasting to settle; a new link cancels this
        if (!online(ctx)) { state = LinkPaste.State.Failed(LinkPaste.friendlyError(null, offline = true)); return@LaunchedEffect }
        val r = withContext(Dispatchers.IO) { runCatching { YtDlp.probe(u) } }
        state = r.fold(
            onSuccess = { info ->
                val c = LinkPaste.choices(info)
                picked = c.first().id
                LinkPaste.State.Ready(info, s, c)
            },
            onFailure = { LinkPaste.State.Failed(LinkPaste.friendlyError(it.message)) },
        )
    }

    fun startVideo(later: Boolean) {
        val st = state as? LinkPaste.State.Ready ?: return
        onStartVideo(
            PendingDownload(
                url = st.info.url, title = st.info.title, subtitle = st.site.label, thumb = st.info.thumb,
                kind = PendingDownload.Kind.Video, qualityId = picked.ifBlank { "best" },
            ),
            later,
        )
    }

    val isSocial = site != null
    val canStart = if (isSocial) state is LinkPaste.State.Ready && picked.isNotBlank() else url?.startsWith("http") == true

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = BDDMTheme.colors.surface, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).navigationBarsPadding()) {
            Text("Add download", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = text, onValueChange = { text = it }, label = { Text("Link") },
                modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    IconButton(onClick = { clipboard.getText()?.text?.let { text = it.trim() } }) {
                        Icon(Icons.Default.ContentPaste, "Paste from clipboard")
                    }
                },
            )
            if (state is LinkPaste.State.Idle) {
                val hint = when {
                    url != null && isMagnet(url) && onSendToPc != null ->
                        "Magnet links download on your PC. Tap Send to PC."
                    url != null && isMagnet(url) ->
                        "Magnet links download on your PC. Pair your PC to send this link."
                    else ->
                        "Paste a file link, or a YouTube, TikTok, Instagram or Facebook video link to choose a quality."
                }
                Text(
                    hint,
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            when (val st = state) {
                LinkPaste.State.Idle -> {}
                LinkPaste.State.Loading -> {
                    StatusCard {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(14.dp))
                        Text("Reading video details…", fontSize = 14.sp)
                    }
                    // Item 151: no need to wait for the quality list.
                    if (url != null && site != null) {
                        Spacer(Modifier.height(10.dp))
                        EarlyDownloadCard(EarlyDownload.offer(site)) { onStartEarly(url, site) }
                    }
                }
                is LinkPaste.State.Failed -> StatusCard(error = true) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(st.message, fontSize = 14.sp)
                        TextButton(onClick = { attempt++ }, contentPadding = PaddingValues(0.dp)) { Text("Try again") }
                    }
                }
                is LinkPaste.State.Ready -> VideoPreview(st, picked) { picked = it }
            }
            Spacer(Modifier.height(16.dp))
            if (onSendToPc != null) {
                OutlinedButton(
                    onClick = { url?.let { onSendToPc(it) } },
                    enabled = url != null && com.shekh.bddm.data.PhoneSender.cleanLink(url) != null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Default.Computer, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Send to PC instead")
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (isSocial) startVideo(true) else url?.let { onStartFile(it, true) } }, enabled = canStart) { Text("Download later") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(
                    onClick = { if (isSocial) startVideo(false) else url?.let { onStartFile(it, false) } },
                    enabled = canStart,
                ) { Text(if (isSocial) "Download" else "Start download") }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Item 151: one tap starts the download now, before the details and quality list have loaded. */
@Composable
private fun EarlyDownloadCard(offer: EarlyDownload.Offer, onClick: () -> Unit) {
    var tapped by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = if (tapped) 0.08f else 0.14f),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .clickable(enabled = !tapped) { tapped = true; onClick() },
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(offer.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(2.dp))
                Text(offer.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatusCard(error: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (error) MaterialTheme.colorScheme.error.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, content = content) }
}

@Composable
private fun VideoPreview(st: LinkPaste.State.Ready, picked: String, onPick: (String) -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Thumb(st.info.thumb, st.info.duration)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(st.info.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        listOf(st.site.label, st.info.duration).filter { it.isNotBlank() }.joinToString(" · "),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("Quality", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                st.choices.forEach { c ->
                    val on = c.id == picked
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.5.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onPick(c.id) },
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = on, onClick = { onPick(c.id) })
                            Spacer(Modifier.width(6.dp))
                            Text(c.title, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            Text(c.sizeText, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Thumb(thumb: String, duration: String) {
    val bmp by produceState(initialValue = ThumbCache.get(thumb), thumb) {
        if (value == null && thumb.isNotBlank()) value = ThumbCache.load(thumb, "")
    }
    Box(
        Modifier.size(width = 120.dp, height = 68.dp).clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF6D28D9)))),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Default.PlayCircle, null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(30.dp))
        if (duration.isNotBlank()) {
            Text(
                duration, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}
