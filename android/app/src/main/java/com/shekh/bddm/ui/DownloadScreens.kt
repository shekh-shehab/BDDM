package com.shekh.bddm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.data.*

@Composable
fun DownloadListScreen(
    snap: Snap,
    query: String,
    onQuery: (String) -> Unit,
    filter: String,
    onFilter: (String) -> Unit,
    onOpen: (Job) -> Unit,
    onAdd: () -> Unit,
    onPaste: (String) -> Unit,
) {
    val filtered = remember(snap, filter, query) {
        snap.jobs.filter { j ->
            val q = query.isBlank() || j.name.contains(query, true) || j.url.contains(query, true)
            val f = when (filter) {
                "Active" -> j.status == "Downloading" || j.status == "Queued"
                "Completed" -> j.status == "Done"
                "Error" -> j.status == "Error"
                else -> true
            }
            q && f
        }
    }
    val later by LaterStore.items.collectAsState()
    val allVideo by VideoJobs.jobs.collectAsState()
    val videos = remember(allVideo, filter, query) {
        allVideo.filter { v ->
            val q = query.isBlank() || v.title.contains(query, true) || v.url.contains(query, true)
            val f = when (filter) {
                "Active" -> v.active
                "Completed" -> v.status == "Done"
                "Error" -> v.status == "Error" || v.status == "Cancelled"
                else -> true
            }
            q && f
        }
    }
    // Item 166: videos and regular files share one list, newest first by when they were added.
    val merged = remember(videos, filtered) { mergeDownloadsByStarted(videos, filtered) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("BDDM", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            // Item 192: clear every finished download off the list in one tap (files stay on the phone).
            val finishedCount = remember(snap, allVideo) { ClearFinished.count(snap.jobs, allVideo) }
            var confirmClear by remember { mutableStateOf(false) }
            if (finishedCount > 0) {
                Spacer(Modifier.weight(1f))
                FilledTonalButton(
                    onClick = { confirmClear = true },
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.CleaningServices, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Clear finished", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (confirmClear) {
                AlertDialog(
                    onDismissRequest = { confirmClear = false },
                    icon = { Icon(Icons.Outlined.CleaningServices, null) },
                    title = { Text("Clear finished downloads?") },
                    text = {
                        Text(
                            if (finishedCount == 1) "The finished download will be removed from the list. The file saved on your phone stays."
                            else "All $finishedCount finished downloads will be removed from the list. Files saved on your phone stay."
                        )
                    },
                    shape = RoundedCornerShape(24.dp),
                    confirmButton = {
                        TextButton(onClick = {
                            confirmClear = false
                            ClearFinished.clearNow(snap.jobs, VideoJobs.jobs.value)
                        }) { Text("Clear") }
                    },
                    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
                )
            }
        }
        // Item 194: a new version found by the automatic check (also shown when notifications are off).
        val update by UpdateChecker.banner.collectAsState()
        update?.let { u ->
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            ) {
                Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.SystemUpdate, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("BDDM ${u.version} is available", fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("Tap Update to download and install it.", fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { UpdateChecker.dismiss(u.version) }) { Text("Dismiss") }
                        Spacer(Modifier.width(4.dp))
                        TextButton(onClick = {
                            try {
                                ctx.startActivity(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u.url))
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (_: Exception) {}
                        }) { Text("Update", fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = {
                onQuery(it)
                if (it.trim().startsWith("http://") || it.trim().startsWith("https://")) {
                    // leave as search; user taps Add to confirm
                }
            },
            placeholder = { Text("Search or paste a link, video, or magnet", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val counts = mapOf(
                "All" to snap.jobs.size + allVideo.size,
                "Active" to snap.jobs.count { it.status == "Downloading" || it.status == "Queued" } + allVideo.count { it.active },
                "Completed" to snap.done + allVideo.count { it.status == "Done" },
                "Error" to snap.error + allVideo.count { it.status == "Error" || it.status == "Cancelled" },
            )
            counts.forEach { (name, n) ->
                FilterChip(
                    selected = filter == name,
                    onClick = { onFilter(name) },
                    label = { Text("$name $n", fontSize = 12.sp) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val vActive = allVideo.filter { it.status == "Downloading" }
            val totalSpeed = snap.speed + vActive.sumOf { it.speed }
            val vEta = vActive.maxOfOrNull { it.eta } ?: -1L
            StatCard("Speed", formatSpeed(totalSpeed), Modifier.weight(1f))
            StatCard("Time left", formatEta(maxOf(snap.eta, vEta)), Modifier.weight(1f))
            StatCard("Upload", formatSpeed(snap.upload), Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f)) {
            if (filtered.isEmpty() && later.isEmpty() && videos.isEmpty()) {
                Text(
                    "No downloads yet.\nPaste a link or share one to BDDM.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            } else {
                LazyColumn(contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (later.isNotEmpty() && (filter == "All" || filter == "Active")) {
                        items(later, key = { "later-"+it.url }) { item ->
                            LaterCard(item, onStart = { Downloads.startVideo(ctx, item, later = false) }, onRemove = { LaterStore.remove(item.url) })
                        }
                    }
                    items(merged, key = { it.listKey }) { row ->
                        when (row) {
                            is DownloadRow.Video -> {
                                val v = row.job
                                VideoJobCard(
                                    v,
                                    onCancel = {
                                        if (v.format == com.shekh.bddm.data.TelegramStream.FORMAT) {
                                            com.shekh.bddm.browser.TelegramDownloads.cancel(v.id)
                                            return@VideoJobCard
                                        }
                                        val i = android.content.Intent(ctx, com.shekh.bddm.service.DownloadService::class.java).apply {
                                            action = com.shekh.bddm.service.DownloadService.ACTION_CANCEL
                                            putExtra(com.shekh.bddm.service.DownloadService.EXTRA_JOB_ID, v.id)
                                        }
                                        androidx.core.content.ContextCompat.startForegroundService(ctx, i)
                                    },
                                    onRetry = {
                                        if (v.format == com.shekh.bddm.data.TelegramStream.FORMAT) {
                                            com.shekh.bddm.browser.TelegramDownloads.resume(ctx, v.id)
                                            return@VideoJobCard
                                        }
                                        // Bug 152: same job and file name, so the partial download continues.
                                        if (v.outputName.isNotBlank() && VideoJobs.requeue(v.id)) {
                                            Downloads.kick(ctx, v.title)
                                        } else {
                                            VideoJobs.remove(v.id)
                                            Downloads.startVideo(ctx, PendingDownload(v.url, v.title, kind = PendingDownload.Kind.Video, qualityId = v.format, referer = v.referer), later = false)
                                        }
                                    },
                                    onRemove = {
                                        if (v.format == com.shekh.bddm.data.TelegramStream.FORMAT) com.shekh.bddm.browser.TelegramDownloads.remove(v.id) else VideoJobs.remove(v.id)
                                    },
                                    onOpenFile = { FileOpener.open(ctx, v.file) },
                                    onRename = { typed -> RenamedFiles.renameVideo(v, typed) },
                                )
                            }
                            is DownloadRow.File -> {
                                val job = row.job
                                // Item 125: a finished file opens in its default app; details stay one tap away.
                                JobCard(
                                    job,
                                    onClick = { if (job.status == "Done") FileOpener.open(ctx, finishedPath(job)) else onOpen(job) },
                                    onDetails = if (job.status == "Done") ({ onOpen(job) }) else null,
                                    onRename = if (job.status == "Done") ({ typed -> RenamedFiles.renameJob(job, java.io.File(finishedPath(job)), typed) }) else null,
                                )
                            }
                        }
                    }
                }
            }
            FloatingActionButton(
                onClick = {
                    val t = query.trim()
                    if (t.startsWith("http://") || t.startsWith("https://")) onPaste(t) else onAdd()
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp),
                containerColor = PrimaryBtn,
                contentColor = OnPrimaryBtn,
            ) { Icon(Icons.Default.Add, "Add download") }
        }
    }
}


@Composable
private fun LaterCard(item: PendingDownload, onStart: () -> Unit, onRemove: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.title.ifBlank { item.url }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            StatusBadge("Later")
        }
        Spacer(Modifier.height(6.dp))
        Text(item.subtitle.ifBlank { item.url }, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onRemove) { Text("Remove") }
            Button(onClick = onStart) { Text("Start") }
        }
    }
}

@Composable
private fun VideoJobCard(
    v: VideoJob, onCancel: () -> Unit, onRetry: () -> Unit, onRemove: () -> Unit, onOpenFile: () -> Unit = {},
    onRename: (String) -> String? = { null },
) {
    val done = v.status == "Done" && v.file.isNotBlank()
    var showDetails by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    val failed = v.status == "Error" || v.status == "Cancelled"
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
            .clickable(enabled = done, onClick = onOpenFile)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(v.title.ifBlank { v.url }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            StatusBadge(if (v.status == "Cancelled") "Error" else v.status)
        }
        Spacer(Modifier.height(8.dp))
        // Item 180: while merging, the bar follows the merge when ffmpeg reports it.
        val mergingKnown = v.active && MergeStatus.isMerging(v.message) && v.mergePercent >= 0f
        if (v.active && v.percent <= 0f && !mergingKnown) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                color = AccentDark, trackColor = MaterialTheme.colorScheme.surfaceVariant, strokeCap = StrokeCap.Round,
            )
        } else {
            LinearProgressIndicator(
                progress = { ((if (mergingKnown) v.mergePercent else v.percent) / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                color = if (v.status == "Done") SuccessDark else AccentDark,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round,
            )
        }
        Spacer(Modifier.height(6.dp))
        val meta = VideoMeta.text(v)
        Text(meta, fontSize = 11.sp, color = if (v.status == "Error") DangerDark else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // Item 208: Telegram Web downloads can be paused and resumed from the saved position.
            val tg = v.format == com.shekh.bddm.data.TelegramStream.FORMAT
            if (v.active && tg) TextButton(onClick = { com.shekh.bddm.browser.TelegramDownloads.pause(v.id) }) { Text("Pause") }
            if (v.active) TextButton(onClick = onCancel) { Text("Cancel") }
            else {
                if (tg && v.status == "Paused") TextButton(onClick = onRetry) { Text("Resume") }
                // Bug 156: the card still shows the short last line; the full yt-dlp/ffmpeg error is behind Show details.
                if (failed && v.errorDetail.isNotBlank()) TextButton(onClick = { showDetails = true }) { Text("Show details") }
                if (failed) TextButton(onClick = onRetry) { Text(VideoMeta.retryLabel(v)) }
                TextButton(onClick = onRemove) { Text("Remove") }
                if (done) TextButton(onClick = { showRename = true }) { Text("Rename") }
                if (done) TextButton(onClick = onOpenFile) { Text("Open") }
            }
        }
    }
    if (showRename) {
        val f = java.io.File(v.file)
        RenameDialog(
            title = "Rename file",
            initial = f.nameWithoutExtension,
            extension = FileRename.extensionOf(f.name),
            onDismiss = { showRename = false },
            onConfirm = { typed -> onRename(typed).also { if (it == null) showRename = false } },
        )
    }
    if (showDetails) {
        val clipboard = LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("Error details") },
            text = {
                Text(
                    v.errorDetail,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { clipboard.setText(AnnotatedString(v.errorDetail)) }) { Text("Copy") }
            },
            dismissButton = { TextButton(onClick = { showDetails = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp)
    ) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun JobCard(job: Job, onClick: () -> Unit, onDetails: (() -> Unit)? = null, onRename: ((String) -> String?)? = null) {
    var showRename by remember { mutableStateOf(false) }
    val shownName = RenamedFiles.displayName(job)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(shownName.ifBlank { job.url }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            StatusBadge(job.status)
        }
        Spacer(Modifier.height(8.dp))
        if (job.segs != null && job.segs.segs.size >= 2) {
            PartBar(job.segs)
        } else {
            val p = if (job.size > 0) (job.done.toFloat() / job.size).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(
                progress = { p },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                color = if (job.status == "Done") SuccessDark else if (job.status == "Paused") OrangeDark else AccentDark,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round,
            )
        }
        Spacer(Modifier.height(6.dp))
        val meta = buildString {
            append(formatBytes(job.done))
            if (job.size > 0) append(" / ").append(formatBytes(job.size))
            if (job.status == "Downloading") append("  ·  ").append(formatSpeed(job.speed)).append("  ·  ").append(formatEta(job.eta))
            if (job.status == "Error" && job.error.isNotBlank()) append("  ·  ").append(job.error)
        }
        Text(meta, fontSize = 11.sp, color = if (job.status == "Error") DangerDark else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        if (onDetails != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDetails) { Text("Details") }
                if (onRename != null) TextButton(onClick = { showRename = true }) { Text("Rename") }
                TextButton(onClick = onClick) { Text("Open") }
            }
        }
    }
    if (showRename && onRename != null) {
        RenameDialog(
            title = "Rename file",
            initial = shownName.substringBeforeLast('.', shownName),
            extension = FileRename.extensionOf(shownName),
            onDismiss = { showRename = false },
            onConfirm = { typed -> onRename(typed).also { if (it == null) showRename = false } },
        )
    }
}

@Composable
fun PartBar(segs: Segs) {
    Row(Modifier.fillMaxWidth().height(8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        segs.segs.forEach { s ->
            val w = s.w.coerceAtLeast(1)
            val frac = (s.done.toFloat() / w).coerceIn(0f, 1f)
            val color = when (s.state) {
                "done" -> SuccessDark
                "active" -> AccentDark
                "retry" -> OrangeDark
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            Box(Modifier.weight(w.toFloat()).fillMaxHeight().clip(RoundedCornerShape(99.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(color))
            }
        }
    }
}

@Composable
fun StatusBadge(status: String) {
    val (fg, bg) = when (status) {
        "Downloading", "Queued" -> TextAccentDark to BgAccentDark
        "Done" -> Color(0xFF86EFAC) to Color(0xFF052E16)
        "Error" -> Color(0xFFFCA5A5) to Color(0xFF450A0A)
        "Paused" -> Color(0xFFFCD34D) to Color(0xFF2B1A05)
        else -> Text2Dark to NeutralDark
    }
    Text(
        status,
        color = fg,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
fun DetailScreen(job: Job, onBack: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onDelete: (Boolean) -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var linkDialog by remember { mutableStateOf(false) }
    var newLink by remember { mutableStateOf("") }
    var linkMsg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
            Text("Download details", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        Column(Modifier.padding(16.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(RenamedFiles.displayName(job), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2)
                StatusBadge(job.status)
            }
            Text(job.url, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatCard("Speed", formatSpeed(job.speed), Modifier.weight(1f))
                StatCard("Time left", formatEta(job.eta), Modifier.weight(1f))
                val pct = if (job.size > 0) "${(job.done * 100 / job.size)}%" else "—"
                StatCard("Progress", pct, Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            if (job.segs != null) PartBar(job.segs) else {
                val p = if (job.size > 0) job.done.toFloat() / job.size else 0f
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)))
            }
            Text("${formatBytes(job.done)} / ${formatBytes(job.size)}" + if (job.segs != null) "  ·  ${job.segs.active} active, ${job.segs.finished} done, ${job.segs.retrying} retrying" else "",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            if (job.error.isNotBlank()) Text(job.error, color = DangerDark, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (job.status == "Downloading" || job.status == "Queued") {
                    OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) { Text("Pause") }
                } else if (job.status != "Done") {
                    Button(onClick = onResume, modifier = Modifier.weight(1f)) { Text("Resume") }
                }
                OutlinedButton(onClick = { confirm = true }, modifier = Modifier.weight(1f)) { Text("Delete") }
            }
            if (job.status == "Paused" || job.status == "Error") {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    // Item 44: replace an expired link and continue from where it stopped.
                    TextButton(onClick = { newLink = job.url; linkDialog = true }) { Text("Change link") }
                    // Item 47: let Android's own downloader try with the browser cookies.
                    TextButton(onClick = {
                        linkMsg = if (Downloads.systemFallback(ctx, job.url, job.name)) "Sent to Android's downloader. Check the notification." else "Android's downloader could not take this link."
                    }) { Text("Try system downloader") }
                }
                if (linkMsg.isNotBlank()) Text(linkMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (linkDialog) {
        AlertDialog(
            onDismissRequest = { linkDialog = false },
            title = { Text("Change link") },
            text = {
                Column {
                    Text("Paste a fresh link for the same file. Downloaded parts are kept when the size matches.", fontSize = 13.sp)
                    OutlinedTextField(value = newLink, onValueChange = { newLink = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    linkDialog = false
                    linkMsg = try { EngineHolder.engine?.updateURL(job.id, newLink.trim()); EngineHolder.engine?.resume(job.id); EngineHolder.refresh(); "Link updated." }
                        catch (e: Exception) { e.message ?: "Could not change the link." }
                }) { Text("Save and resume") }
            },
            dismissButton = { TextButton(onClick = { linkDialog = false }) { Text("Cancel") } },
        )
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete download?") },
            text = { Text("Also delete the file from the device?") },
            confirmButton = { TextButton(onClick = { confirm = false; onDelete(true) }) { Text("Delete file") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirm = false; onDelete(false) }) { Text("Remove from list") }
                    TextButton(onClick = { confirm = false }) { Text("Cancel") }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmQueueSheet(
    items: List<PendingDownload>,
    onChange: (List<PendingDownload>) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (later: Boolean) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).navigationBarsPadding()) {
            Text(if (items.size == 1) "Download with BDDM" else "${items.size} downloads", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Spacer(Modifier.height(8.dp))
            if (items.size == 1) {
                // Item 136: one item gets the full pre-download dialog.
                SingleDownloadFields(items[0]) { onChange(listOf(it)) }
                Spacer(Modifier.height(12.dp))
            } else items.forEachIndexed { i, p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = p.selected, onCheckedChange = { checked ->
                        onChange(items.toMutableList().also { it[i] = p.copy(selected = checked) })
                    })
                    Column(Modifier.weight(1f)) {
                        Text(p.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(p.subtitle.ifBlank { p.url }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        QualityPicker(p) { q -> onChange(items.toMutableList().also { it[i] = p.copy(qualityId = q) }) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { onConfirm(true) }) { Text("Download later") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel") }
                val one = items.singleOrNull()
                val free = remember(one?.dir) { one?.let { DownloadNames.freeBytes(java.io.File(it.dir.ifBlank { com.shekh.bddm.BDDMApp.instance.prefs.downloadDirFile().absolutePath })) } ?: 0L }
                Button(
                    onClick = { onConfirm(false) },
                    enabled = one == null || PreDownloadCheck.canStart(one.customName.ifBlank { one.title }, pendingSize(one), free),
                    shape = RoundedCornerShape(14.dp),
                ) { Text(if (items.size == 1) "Start" else "Download selected") }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Size shown for a queued item: the picked quality's estimate, else what the browser reported. */
internal fun pendingSize(p: PendingDownload): Long {
    val f = p.formats.firstOrNull { it.id == p.qualityId } ?: p.formats.firstOrNull()
    return if (f != null && f.size > 0) f.size else p.size.coerceAtLeast(0)
}

@Composable
private fun QualityPicker(p: PendingDownload, onPick: (String) -> Unit) {
    if (p.loading && p.formats.isEmpty()) {
        Text("Reading available qualities…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (p.formats.isNotEmpty()) {
        var expanded by remember { mutableStateOf(false) }
        val selected = p.formats.firstOrNull { it.id == p.qualityId } ?: p.formats.first()
        Box {
            TextButton(onClick = { expanded = true }) { Text(selected.label) }
            DropdownMenu(expanded, { expanded = false }) {
                p.formats.forEach { f ->
                    DropdownMenuItem(text = { Text(buildString {
                        append(f.label)
                        if (f.size > 0) append("  ·  ").append(formatBytes(f.size))
                    }) }, onClick = {
                        onPick(f.id)
                        expanded = false
                    })
                }
            }
        }
    }
}

/** Item 136: name, folder, size and free space for a single download. */
@Composable
private fun SingleDownloadFields(p: PendingDownload, onChange: (PendingDownload) -> Unit) {
    val prefsDir = remember { com.shekh.bddm.BDDMApp.instance.prefs.downloadDirFile() }
    val folders = remember {
        DownloadNames.folderChoices(
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS),
            prefsDir,
        )
    }
    val folder = p.dir.ifBlank { prefsDir.absolutePath }
    val auto = if (p.kind == PendingDownload.Kind.File) p.fileName.ifBlank { p.title } else p.title
    var name by remember(p.url) { mutableStateOf(p.customName.ifBlank { auto }) }
    LaunchedEffect(auto) { if (p.customName.isBlank()) name = auto }
    val free = remember(folder) { DownloadNames.freeBytes(java.io.File(folder)) }
    val size = pendingSize(p)
    if (p.subtitle.isNotBlank() && p.subtitle != p.url) {
        Text(p.subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp))
    }
    PreDownloadFields(
        name = name,
        onName = { typed ->
            name = typed
            val custom = when {
                typed.isBlank() || typed == auto -> ""
                p.kind == PendingDownload.Kind.Video -> typed
                else -> DownloadNames.forFile(typed, p.fileName)
            }
            onChange(p.copy(customName = custom))
        },
        size = size,
        sizeIsEstimate = p.kind == PendingDownload.Kind.Video,
        folder = folder,
        folders = folders,
        onFolder = { path -> onChange(p.copy(dir = if (path == prefsDir.absolutePath) "" else path)) },
        freeBytes = free,
        nameLabel = if (p.kind == PendingDownload.Kind.Video) "Video name" else "File name",
    )
    QualityPicker(p) { q -> onChange(p.copy(qualityId = q)) }
}

/** Where a finished engine download lives on the phone. */
internal fun finishedPath(job: Job): String =
    RenamedFiles.pathFor(job.id)?.takeIf { java.io.File(it).exists() } ?: try { EngineHolder.engine?.filePath(job.id) } catch (_: Exception) { null }?.takeIf { it.isNotBlank() }
        ?: java.io.File(job.dir, job.name).absolutePath
