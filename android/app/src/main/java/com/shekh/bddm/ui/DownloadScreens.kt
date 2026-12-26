package com.shekh.bddm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.data.*

@Composable
fun DownloadListScreen(
    snap: Snap,
    filter: String,
    onFilter: (String) -> Unit,
    onOpen: (Job) -> Unit,
    onAdd: () -> Unit,
) {
    val c = BDDMTheme.colors
    // Item 210: the top search bar was removed, so the list is filtered only by the chips.
    val filtered = remember(snap, filter) {
        snap.jobs.filter { j ->
            when (filter) {
                "Active" -> j.status == "Downloading" || j.status == "Queued"
                "Completed" -> j.status == "Done"
                "Error" -> j.status == "Error"
                else -> true
            }
        }
    }
    val later by LaterStore.items.collectAsState()
    val allVideo by VideoJobs.jobs.collectAsState()
    val videos = remember(allVideo, filter) {
        allVideo.filter { v ->
            when (filter) {
                "Active" -> v.active
                "Completed" -> v.status == "Done"
                "Error" -> v.status == "Error" || v.status == "Cancelled"
                else -> true
            }
        }
    }
    // Item 166: videos and regular files share one list, newest first by when they were added.
    val merged = remember(videos, filtered) { mergeDownloadsByStarted(videos, filtered) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    val activeTotal = remember(snap, allVideo) {
        snap.jobs.count { it.status == "Downloading" || it.status == "Queued" } + allVideo.count { it.active }
    }
    val totalCount = snap.jobs.size + allVideo.size

    Column(Modifier.fillMaxSize().background(c.page)) {
        // Branded top header
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(11.dp))
                    .background(c.accentContainer)
                    .border(1.dp, c.accentBorder, RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.ArrowDownward, null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("BDDM", style = MaterialTheme.typography.titleLarge, color = c.text)
                val subtitle = when {
                    activeTotal > 0 -> "$activeTotal active  ·  $totalCount total"
                    totalCount > 0 -> "$totalCount ${if (totalCount == 1) "download" else "downloads"}"
                    else -> "Download Manager"
                }
                Text(subtitle, style = MaterialTheme.typography.bodySmall.merge(TabularNumeralStyle), color = c.textSecondary)
            }
            // Item 192: clear every finished download off the list in one tap (files stay on the phone).
            val finishedCount = remember(snap, allVideo) { ClearFinished.count(snap.jobs, allVideo) }
            var confirmClear by remember { mutableStateOf(false) }
            if (finishedCount > 0) {
                Surface(
                    onClick = { confirmClear = true },
                    shape = RoundedCornerShape(99.dp),
                    color = c.surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, c.border),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.CleaningServices, null, tint = c.textSecondary, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear finished", style = MaterialTheme.typography.labelMedium, color = c.text)
                    }
                }
            }
            if (confirmClear) {
                AlertDialog(
                    onDismissRequest = { confirmClear = false },
                    containerColor = c.surface,
                    icon = { Icon(Icons.Outlined.CleaningServices, null, tint = c.accent) },
                    title = { Text("Clear finished downloads?", color = c.text) },
                    text = {
                        Text(
                            if (finishedCount == 1) "The finished download will be removed from the list. The file saved on your phone stays."
                            else "All $finishedCount finished downloads will be removed from the list. Files saved on your phone stay.",
                            color = c.textSecondary,
                        )
                    },
                    shape = RoundedCornerShape(22.dp),
                    confirmButton = {
                        Button(
                            onClick = {
                                confirmClear = false
                                ClearFinished.clearNow(snap.jobs, VideoJobs.jobs.value)
                            },
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("Clear") }
                    },
                    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
                )
            }
        }

        // Item 194: a new version found by the automatic check (also shown when notifications are off).
        val update by UpdateChecker.banner.collectAsState()
        update?.let { u ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = c.accentContainer,
                border = androidx.compose.foundation.BorderStroke(1.dp, c.accentBorder),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            ) {
                Column(Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.SystemUpdate, null, tint = c.onAccentContainer, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("BDDM ${u.version} is available", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = c.onAccentContainer)
                            Text("Tap Update to download and install it.", fontSize = 12.sp, color = c.onAccentContainer.copy(alpha = 0.85f))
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

        // Item 210: the search bar above the filter chips was removed at the user's request.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val counts = listOf(
                "All" to totalCount,
                "Active" to activeTotal,
                "Completed" to (snap.done + allVideo.count { it.status == "Done" }),
                "Error" to (snap.error + allVideo.count { it.status == "Error" || it.status == "Cancelled" }),
            )
            counts.forEach { (name, n) ->
                val selected = filter == name
                Surface(
                    onClick = { onFilter(name) },
                    shape = RoundedCornerShape(99.dp),
                    color = if (selected) c.accent else c.surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) c.accent else c.border),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            name,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) c.onAccent else c.textSecondary,
                        )
                        Box(
                            Modifier.clip(RoundedCornerShape(99.dp))
                                .background(if (selected) c.onAccent.copy(alpha = 0.22f) else c.neutral)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(
                                "$n",
                                style = TabularNumeralStyle,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) c.onAccent else c.textSecondary,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Live Stats Row
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val vActive = allVideo.filter { it.status == "Downloading" }
            val totalSpeed = snap.speed + vActive.sumOf { it.speed }
            val vEta = vActive.maxOfOrNull { it.eta } ?: -1L
            StatCard("Speed", formatSpeed(totalSpeed), Icons.Outlined.Speed, c.accent, Modifier.weight(1f))
            StatCard("Time left", formatEta(maxOf(snap.eta, vEta)), Icons.Outlined.Schedule, c.violet, Modifier.weight(1f))
            StatCard("Upload", formatSpeed(snap.upload), Icons.Outlined.Upload, c.success, Modifier.weight(1f))
        }

        Spacer(Modifier.height(10.dp))

        Box(Modifier.weight(1f)) {
            if (filtered.isEmpty() && later.isEmpty() && videos.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape)
                            .background(c.accentContainer)
                            .border(1.dp, c.accentBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Download, null, tint = c.accent, modifier = Modifier.size(30.dp))
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        if (filter == "All") "No downloads yet" else "No $filter downloads",
                        style = MaterialTheme.typography.titleMedium,
                        color = c.text,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Tap + to paste a link, or share one to BDDM.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, top = 2.dp, end = 16.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (later.isNotEmpty() && (filter == "All" || filter == "Active")) {
                        items(later, key = { "later-" + it.url }) { item ->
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
                onClick = { onAdd() },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp),
                containerColor = c.accent,
                contentColor = c.onAccent,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp, pressedElevation = 6.dp),
            ) { Icon(Icons.Default.Add, "Add download") }
        }
    }
}

private data class FileBadgeSpec(val icon: ImageVector, val fg: Color, val bg: Color)

@Composable
private fun fileBadgeFor(name: String, isVideo: Boolean = false): FileBadgeSpec {
    val c = BDDMTheme.colors
    if (isVideo) return FileBadgeSpec(Icons.Outlined.Movie, c.violet, c.violetBg)
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "ts" -> FileBadgeSpec(Icons.Outlined.Movie, c.violet, c.violetBg)
        "mp3", "m4a", "flac", "wav", "ogg", "aac", "opus" -> FileBadgeSpec(Icons.Outlined.MusicNote, c.rose, c.roseBg)
        "jpg", "jpeg", "png", "webp", "gif", "svg", "heic", "avif" -> FileBadgeSpec(Icons.Outlined.Image, c.teal, c.tealBg)
        "zip", "rar", "7z", "tar", "gz", "xz", "bz2" -> FileBadgeSpec(Icons.Outlined.FolderZip, c.warningFg, c.warningBg)
        "apk", "xapk", "apks" -> FileBadgeSpec(Icons.Outlined.Android, c.successFg, c.successBg)
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub" -> FileBadgeSpec(Icons.Outlined.Description, c.onAccentContainer, c.accentContainer)
        else -> FileBadgeSpec(Icons.Outlined.InsertDriveFile, c.textSecondary, c.neutral)
    }
}

@Composable
private fun FileIconBadge(name: String, isVideo: Boolean = false) {
    val spec = fileBadgeFor(name, isVideo)
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(spec.bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(spec.icon, null, tint = spec.fg, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun CardActionChip(label: String, primary: Boolean = false, onClick: () -> Unit) {
    val c = BDDMTheme.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (primary) c.accentContainer else Color.Transparent,
        border = if (primary) androidx.compose.foundation.BorderStroke(1.dp, c.accentBorder) else null,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) c.onAccentContainer else c.textSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun LaterCard(item: PendingDownload, onStart: () -> Unit, onRemove: () -> Unit) {
    val c = BDDMTheme.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileIconBadge(item.title.ifBlank { item.url }, isVideo = item.kind == PendingDownload.Kind.Video)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.title.ifBlank { item.url },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusBadge("Later")
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    item.subtitle.ifBlank { item.url },
                    fontSize = 12.sp,
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            CardActionChip("Remove", onClick = onRemove)
            CardActionChip("Start", primary = true, onClick = onStart)
        }
    }
}

@Composable
private fun VideoJobCard(
    v: VideoJob, onCancel: () -> Unit, onRetry: () -> Unit, onRemove: () -> Unit, onOpenFile: () -> Unit = {},
    onRename: (String) -> String? = { null },
) {
    val c = BDDMTheme.colors
    val done = v.status == "Done" && v.file.isNotBlank()
    var showDetails by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    val failed = v.status == "Error" || v.status == "Cancelled"
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(16.dp))
            .clickable(enabled = done, onClick = onOpenFile)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileIconBadge(v.title.ifBlank { v.file }, isVideo = true)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        v.title.ifBlank { v.url },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusBadge(if (v.status == "Cancelled") "Error" else v.status)
                }
                Spacer(Modifier.height(4.dp))
                val meta = VideoMeta.text(v)
                Text(
                    meta,
                    style = TabularNumeralStyle,
                    fontSize = 12.sp,
                    color = if (v.status == "Error") c.dangerFg else c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        // Item 180: while merging, the bar follows the merge when ffmpeg reports it.
        val mergingKnown = v.active && MergeStatus.isMerging(v.message) && v.mergePercent >= 0f
        if (v.active && v.percent <= 0f && !mergingKnown) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                color = c.accent,
                trackColor = c.neutral,
                strokeCap = StrokeCap.Round,
            )
        } else {
            LinearProgressIndicator(
                progress = { ((if (mergingKnown) v.mergePercent else v.percent) / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                color = when {
                    v.status == "Done" -> c.success
                    v.status == "Paused" -> c.warning
                    failed -> c.danger
                    else -> c.accent
                },
                trackColor = c.neutral,
                strokeCap = StrokeCap.Round,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
            // Item 208: Telegram Web downloads can be paused and resumed from the saved position.
            val tg = v.format == com.shekh.bddm.data.TelegramStream.FORMAT
            if (v.active && tg) CardActionChip("Pause") { com.shekh.bddm.browser.TelegramDownloads.pause(v.id) }
            if (v.active) CardActionChip("Cancel", onClick = onCancel)
            else {
                if (tg && v.status == "Paused") CardActionChip("Resume", primary = true, onClick = onRetry)
                // Bug 156: the card still shows the short last line; the full yt-dlp/ffmpeg error is behind Show details.
                if (failed && v.errorDetail.isNotBlank()) CardActionChip("Show details") { showDetails = true }
                if (failed) CardActionChip(VideoMeta.retryLabel(v), primary = true, onClick = onRetry)
                CardActionChip("Remove", onClick = onRemove)
                if (done) CardActionChip("Rename") { showRename = true }
                if (done) CardActionChip("Open", primary = true, onClick = onOpenFile)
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
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("Error details", color = c.text) },
            text = {
                Text(
                    v.errorDetail,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = c.textSecondary,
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
private fun StatCard(label: String, value: String, icon: ImageVector? = null, tint: Color = BDDMTheme.colors.accent, modifier: Modifier = Modifier) {
    val c = BDDMTheme.colors
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(14.dp))
            .padding(horizontal = 11.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (icon != null) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(13.dp))
            }
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = c.muted, maxLines = 1)
        }
        Spacer(Modifier.height(3.dp))
        Text(
            value,
            style = TabularNumeralStyle,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = c.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun JobCard(job: Job, onClick: () -> Unit, onDetails: (() -> Unit)? = null, onRename: ((String) -> String?)? = null) {
    val c = BDDMTheme.colors
    var showRename by remember { mutableStateOf(false) }
    val shownName = RenamedFiles.displayName(job)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileIconBadge(shownName.ifBlank { job.url })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        shownName.ifBlank { job.url },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusBadge(job.status)
                }
                Spacer(Modifier.height(4.dp))
                val meta = buildString {
                    append(formatBytes(job.done))
                    if (job.size > 0) append(" / ").append(formatBytes(job.size))
                    if (job.status == "Downloading") append("  ·  ").append(formatSpeed(job.speed)).append("  ·  ").append(formatEta(job.eta))
                    if (job.status == "Error" && job.error.isNotBlank()) append("  ·  ").append(job.error)
                }
                Text(
                    meta,
                    style = TabularNumeralStyle,
                    fontSize = 12.sp,
                    color = if (job.status == "Error") c.dangerFg else c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        if (job.segs != null && job.segs.segs.size >= 2) {
            PartBar(job.segs)
        } else {
            val p = if (job.size > 0) (job.done.toFloat() / job.size).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(
                progress = { p },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                color = when (job.status) {
                    "Done" -> c.success
                    "Paused" -> c.warning
                    "Error" -> c.danger
                    else -> c.accent
                },
                trackColor = c.neutral,
                strokeCap = StrokeCap.Round,
            )
        }
        if (onDetails != null) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                CardActionChip("Details", onClick = onDetails)
                if (onRename != null) CardActionChip("Rename") { showRename = true }
                CardActionChip("Open", primary = true, onClick = onClick)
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
    val c = BDDMTheme.colors
    Row(Modifier.fillMaxWidth().height(7.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        segs.segs.forEach { s ->
            val w = s.w.coerceAtLeast(1)
            val frac = (s.done.toFloat() / w).coerceIn(0f, 1f)
            val color = when (s.state) {
                "done" -> c.success
                "active" -> c.accent
                "retry" -> c.warning
                else -> c.neutral
            }
            Box(Modifier.weight(w.toFloat()).fillMaxHeight().clip(RoundedCornerShape(99.dp)).background(c.neutral)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(frac).clip(RoundedCornerShape(99.dp)).background(color))
            }
        }
    }
}

@Composable
fun StatusBadge(status: String) {
    val c = BDDMTheme.colors
    val (fg, bg, bd, dot) = when (status) {
        "Downloading", "Queued", "Merging" -> QuadColor(c.onAccentContainer, c.accentContainer, c.accentBorder, c.accent)
        "Done" -> QuadColor(c.successFg, c.successBg, c.successBorder, c.success)
        "Error", "Cancelled" -> QuadColor(c.dangerFg, c.dangerBg, c.dangerBorder, c.danger)
        "Paused" -> QuadColor(c.warningFg, c.warningBg, c.warningBorder, c.warning)
        else -> QuadColor(c.textSecondary, c.neutral, c.border, c.muted)
    }
    Row(
        Modifier.clip(RoundedCornerShape(99.dp))
            .background(bg)
            .border(1.dp, bd, RoundedCornerShape(99.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
        Text(status, color = fg, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

private data class QuadColor(val fg: Color, val bg: Color, val bd: Color, val dot: Color)

@Composable
fun DetailScreen(job: Job, onBack: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onDelete: (Boolean) -> Unit) {
    val c = BDDMTheme.colors
    var confirm by remember { mutableStateOf(false) }
    var linkDialog by remember { mutableStateOf(false) }
    var newLink by remember { mutableStateOf("") }
    var linkMsg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(c.page)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = c.text) }
            Text("Download details", style = MaterialTheme.typography.titleLarge, color = c.text)
        }
        Column(
            Modifier.padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(c.surface)
                .border(1.dp, c.border, RoundedCornerShape(18.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FileIconBadge(RenamedFiles.displayName(job))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            RenamedFiles.displayName(job),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            color = c.text,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        StatusBadge(job.status)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(job.url, fontSize = 12.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatCard("Speed", formatSpeed(job.speed), Icons.Outlined.Speed, c.accent, Modifier.weight(1f))
                StatCard("Time left", formatEta(job.eta), Icons.Outlined.Schedule, c.violet, Modifier.weight(1f))
                val pct = if (job.size > 0) "${(job.done * 100 / job.size)}%" else "—"
                StatCard("Progress", pct, Icons.Outlined.DonutLarge, c.success, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            if (job.segs != null) PartBar(job.segs) else {
                val p = if (job.size > 0) (job.done.toFloat() / job.size).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(
                    progress = { p },
                    modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(99.dp)),
                    color = if (job.status == "Done") c.success else c.accent,
                    trackColor = c.neutral,
                    strokeCap = StrokeCap.Round,
                )
            }
            Text(
                "${formatBytes(job.done)} / ${formatBytes(job.size)}" +
                    if (job.segs != null) "  ·  ${job.segs.active} active, ${job.segs.finished} done, ${job.segs.retrying} retrying" else "",
                style = TabularNumeralStyle,
                fontSize = 12.sp,
                color = c.textSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (job.error.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = c.dangerBg,
                    border = androidx.compose.foundation.BorderStroke(1.dp, c.dangerBorder),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                ) {
                    Text(job.error, color = c.dangerFg, fontSize = 13.sp, modifier = Modifier.padding(10.dp))
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (job.status == "Downloading" || job.status == "Queued") {
                    OutlinedButton(onClick = onPause, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) { Text("Pause") }
                } else if (job.status != "Done") {
                    Button(onClick = onResume, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) { Text("Resume") }
                }
                OutlinedButton(
                    onClick = { confirm = true },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = c.dangerFg),
                    modifier = Modifier.weight(1f),
                ) { Text("Delete") }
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
                if (linkMsg.isNotBlank()) Text(linkMsg, fontSize = 12.sp, color = c.textSecondary)
            }
        }
    }
    if (linkDialog) {
        AlertDialog(
            onDismissRequest = { linkDialog = false },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("Change link", color = c.text) },
            text = {
                Column {
                    Text("Paste a fresh link for the same file. Downloaded parts are kept when the size matches.", fontSize = 13.sp, color = c.textSecondary)
                    OutlinedTextField(
                        value = newLink,
                        onValueChange = { newLink = it },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        linkDialog = false
                        linkMsg = try { EngineHolder.engine?.updateURL(job.id, newLink.trim()); EngineHolder.engine?.resume(job.id); EngineHolder.refresh(); "Link updated." }
                            catch (e: Exception) { e.message ?: "Could not change the link." }
                    },
                    shape = RoundedCornerShape(12.dp),
                ) { Text("Save and resume") }
            },
            dismissButton = { TextButton(onClick = { linkDialog = false }) { Text("Cancel") } },
        )
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = c.surface,
            shape = RoundedCornerShape(22.dp),
            title = { Text("Delete download?", color = c.text) },
            text = { Text("Also delete the file from the device?", color = c.textSecondary) },
            confirmButton = {
                Button(
                    onClick = { confirm = false; onDelete(true) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.danger, contentColor = Color.White),
                ) { Text("Delete file") }
            },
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
    val c = BDDMTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).navigationBarsPadding()) {
            Text(if (items.size == 1) "Download with BDDM" else "${items.size} downloads", style = MaterialTheme.typography.titleLarge, color = c.text)
            Spacer(Modifier.height(10.dp))
            if (items.size == 1) {
                // Item 136: one item gets the full pre-download dialog.
                SingleDownloadFields(items[0]) { onChange(listOf(it)) }
                Spacer(Modifier.height(14.dp))
            } else items.forEachIndexed { i, p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = p.selected, onCheckedChange = { checked ->
                        onChange(items.toMutableList().also { it[i] = p.copy(selected = checked) })
                    })
                    Column(Modifier.weight(1f)) {
                        Text(p.title, fontWeight = FontWeight.SemiBold, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(p.subtitle.ifBlank { p.url }, fontSize = 12.sp, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        QualityPicker(p) { q -> onChange(items.toMutableList().also { it[i] = p.copy(qualityId = q) }) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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
    val c = BDDMTheme.colors
    if (p.loading && p.formats.isEmpty()) {
        Text("Reading available qualities…", fontSize = 12.sp, color = c.textSecondary)
    }
    if (p.formats.isNotEmpty()) {
        var expanded by remember { mutableStateOf(false) }
        val selected = p.formats.firstOrNull { it.id == p.qualityId } ?: p.formats.first()
        Box {
            TextButton(onClick = { expanded = true }) { Text(selected.label) }
            DropdownMenu(expanded, { expanded = false }) {
                p.formats.forEach { f ->
                    DropdownMenuItem(text = {
                        Text(
                            buildString {
                                append(f.label)
                                if (f.size > 0) append("  ·  ").append(formatBytes(f.size))
                            },
                            style = TabularNumeralStyle,
                        )
                    }, onClick = {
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
        Text(
            p.subtitle,
            fontSize = 12.sp,
            color = BDDMTheme.colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp),
        )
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
