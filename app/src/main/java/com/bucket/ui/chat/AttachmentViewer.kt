package com.bucket.ui.chat

import android.graphics.BitmapFactory
import android.media.MediaPlayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bucket.data.transfer.Attachment
import com.bucket.data.transfer.AttachmentStore
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_PREVIEW_CHARS = 16_000

@Composable
internal fun AttachmentViewer(
    attachments: List<Attachment>,
    initialIndex: Int,
    store: AttachmentStore,
    onDelete: (String) -> Unit,
    onClose: () -> Unit,
) {
    if (attachments.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val safeInitial = initialIndex.coerceIn(0, attachments.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { attachments.size })
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(attachments.size) {
        if (attachments.isEmpty()) onClose()
        else if (pagerState.currentPage >= attachments.size) pagerState.scrollToPage(attachments.lastIndex)
    }

    val current = attachments.getOrNull(pagerState.currentPage)
    val c = Bucket.colors

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .safeDrawingPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(Modifier.pressable(onClose).padding(8.dp)) {
                    Text("✕", color = Color.White, fontSize = 18.sp)
                }
                if (attachments.size > 1) {
                    Text(
                        "${pagerState.currentPage + 1} / ${attachments.size}",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                    )
                } else {
                    Spacer(Modifier.size(1.dp))
                }
                if (current != null) {
                    val confirming = confirmDeleteId == current.id
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        Modifier
                            .clip(shape)
                            .background(if (confirming) c.danger else Color.Transparent)
                            .border(1.dp, c.danger, shape)
                            .pressable {
                                if (confirming) {
                                    confirmDeleteId = null
                                    onDelete(current.id)
                                } else {
                                    confirmDeleteId = current.id
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            if (confirming) "Confirm" else "Delete",
                            color = if (confirming) Color.White else c.danger,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { page ->
                val att = attachments[page]
                when (att.kind) {
                    "image" -> ImagePage(att, store)
                    "audio" -> AudioPage(att, store, isActive = page == pagerState.currentPage)
                    else -> FilePage(att, store)
                }
            }
        }
    }
}

@Composable
private fun ImagePage(att: Attachment, store: AttachmentStore) {
    val bitmap by produceState<ImageBitmap?>(null, att.id) {
        value = withContext(Dispatchers.IO) {
            val raw = store.loadBytes(att.id) ?: return@withContext null
            BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
        }
    }
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = att.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text("Image unavailable", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
            }
        }
        Text(
            "${att.name} · ${AttachmentStore.formatBytes(att.size)}",
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun AudioPage(att: Attachment, store: AttachmentStore, isActive: Boolean) {
    val context = LocalContext.current
    val c = Bucket.colors
    var playing by remember(att.id) { mutableStateOf(false) }
    var player by remember(att.id) { mutableStateOf<MediaPlayer?>(null) }
    var tempFile by remember(att.id) { mutableStateOf<File?>(null) }
    var loadError by remember(att.id) { mutableStateOf<String?>(null) }

    fun stopPlayback() {
        playing = false
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        tempFile?.delete()
        tempFile = null
    }

    LaunchedEffect(isActive) {
        if (!isActive && playing) stopPlayback()
    }

    DisposableEffect(att.id) {
        onDispose { stopPlayback() }
    }

    fun togglePlay() {
        if (playing) {
            stopPlayback()
            return
        }
        val bytes = store.loadBytes(att.id)
        if (bytes == null) {
            loadError = "Audio unavailable."
            return
        }
        try {
            val ext = AttachmentStore.audioFormat(att).ifEmpty { "wav" }
            val file = File.createTempFile("play_", ".$ext", context.cacheDir)
            file.writeBytes(bytes)
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { stopPlayback() }
                prepare()
                start()
            }
            tempFile = file
            player = mp
            playing = true
            loadError = null
        } catch (e: Exception) {
            stopPlayback()
            loadError = e.message ?: "Could not play audio."
        }
    }

    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("♪", color = c.accent, fontSize = 36.sp)
            Text(att.name, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                att.durationMs?.let { "${AttachmentStore.formatDuration(it)} · ${AttachmentStore.formatBytes(att.size)}" }
                    ?: AttachmentStore.formatBytes(att.size),
                color = c.textMuted,
                fontSize = 13.sp,
            )
            loadError?.let { Text(it, color = c.danger, fontSize = 12.sp) }
            Box(
                Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.accent)
                    .pressable(::togglePlay)
                    .padding(horizontal = 24.dp, vertical = 10.dp),
            ) {
                Text(if (playing) "Stop" else "Play", color = c.bgPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FilePage(att: Attachment, store: AttachmentStore) {
    val c = Bucket.colors
    val preview by produceState<String?>(null, att.id) {
        if (!AttachmentStore.isTextLike(att)) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val raw = store.loadBytes(att.id)?.toString(Charsets.UTF_8) ?: return@withContext null
            if (raw.length > MAX_PREVIEW_CHARS) "${raw.take(MAX_PREVIEW_CHARS)}\n[truncated]" else raw
        }
    }
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(c.bgSecondary)
                .border(1.dp, c.borderPrimary, shape)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("▤", color = c.accent, fontSize = 32.sp)
            Text(att.name, color = c.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                "${att.mime.ifEmpty { "application/octet-stream" }} · ${AttachmentStore.formatBytes(att.size)}",
                color = c.textMuted,
                fontSize = 12.sp,
            )
            val text = preview
            if (text != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.bgPrimary)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    Text(text, color = c.textSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
