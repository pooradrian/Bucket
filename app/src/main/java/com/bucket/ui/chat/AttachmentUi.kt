package com.bucket.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.bucket.chat.AudioRecorder
import com.bucket.data.transfer.Attachment
import com.bucket.data.transfer.AttachmentStore
import com.bucket.ui.home.pressable
import com.bucket.ui.theme.Bucket
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_PENDING = 8
private const val MAX_IMAGE_DIM = 1600
private const val MAX_RECORD_MS = 300_000L

private fun kindIcon(kind: String): String = when (kind) {
    "image" -> "▣"
    "audio" -> "♪"
    else -> "▤"
}

private fun describeAttachment(att: Attachment): String =
    att.durationMs?.let { AttachmentStore.formatDuration(it) } ?: AttachmentStore.formatBytes(att.size)

internal class AttachmentComposerState(
    val store: AttachmentStore,
    private val context: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val onPickImagesLaunch: () -> Unit,
    private val onTakePhotoLaunch: (Uri) -> Unit,
    private val onPickFilesLaunch: () -> Unit,
    private val onRequestMicLaunch: () -> Unit,
) {
    var pending by mutableStateOf<List<Attachment>>(emptyList())
        private set
    var menuOpen by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var elapsedMs by mutableLongStateOf(0L)
    var error by mutableStateOf<String?>(null)

    private val recorder = AudioRecorder(context)
    var cameraFile: File? = null
        private set

    fun dismissError() {
        error = null
    }

    fun openImagePicker() {
        menuOpen = false
        if (pending.size >= MAX_PENDING) {
            error = "Up to $MAX_PENDING attachments per message."
            return
        }
        onPickImagesLaunch()
    }

    fun openCamera() {
        menuOpen = false
        if (pending.size >= MAX_PENDING) {
            error = "Up to $MAX_PENDING attachments per message."
            return
        }
        try {
            val file = File.createTempFile("cam_", ".jpg", context.cacheDir)
            cameraFile?.delete()
            cameraFile = file
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            onTakePhotoLaunch(uri)
        } catch (e: Exception) {
            error = e.message ?: "Could not open camera."
        }
    }

    fun openFilePicker() {
        menuOpen = false
        if (pending.size >= MAX_PENDING) {
            error = "Up to $MAX_PENDING attachments per message."
            return
        }
        onPickFilesLaunch()
    }

    fun startVoice() {
        menuOpen = false
        if (pending.size >= MAX_PENDING) {
            error = "Up to $MAX_PENDING attachments per message."
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            beginRecording()
        } else {
            onRequestMicLaunch()
        }
    }

    fun onMicPermissionResult(granted: Boolean) {
        if (granted) beginRecording() else error = "Microphone permission was denied."
    }

    private fun beginRecording() {
        try {
            recorder.start()
            recording = true
            elapsedMs = 0L
        } catch (e: Exception) {
            error = e.message ?: "Could not start recording."
        }
    }

    fun cancelRecording() {
        if (!recording) return
        recording = false
        elapsedMs = 0L
        recorder.cancel()
    }

    fun finishRecording() {
        if (!recording || busy) return
        recording = false
        busy = true
        scope.launch {
            try {
                val recorded = withContext(Dispatchers.IO) { recorder.stop() }
                try {
                    val b64 = withContext(Dispatchers.IO) {
                        Base64.encodeToString(recorded.file.readBytes(), Base64.NO_WRAP)
                    }
                    val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(Date())
                    val att = withContext(Dispatchers.IO) {
                        store.save("audio", "voice-$stamp.wav", "audio/wav", b64, recorded.durationMs)
                    }
                    pending = (pending + att).take(MAX_PENDING)
                } finally {
                    recorded.file.delete()
                }
            } catch (e: Exception) {
                error = e.message ?: "Could not save voice recording."
            } finally {
                busy = false
                elapsedMs = 0L
            }
        }
    }

    fun handlePickedImages(uris: List<Uri>) {
        val room = MAX_PENDING - pending.size
        val slice = uris.take(room.coerceAtLeast(0))
        if (slice.isEmpty()) return
        busy = true
        scope.launch {
            val added = mutableListOf<Attachment>()
            try {
                withContext(Dispatchers.IO) {
                    for (uri in slice) {
                        added += saveScaledImage(context, store, uri)
                    }
                }
                pending = (pending + added).take(MAX_PENDING)
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { store.delete(added) }
                error = e.message ?: "Could not attach image."
            } finally {
                busy = false
            }
        }
    }

    fun handleCameraResult(success: Boolean) {
        val file = cameraFile
        cameraFile = null
        if (!success || file == null || !file.exists()) {
            file?.delete()
            return
        }
        busy = true
        scope.launch {
            try {
                val att = withContext(Dispatchers.IO) {
                    saveScaledImage(context, store, Uri.fromFile(file), fallbackName = "photo.jpg")
                }
                pending = (pending + att).take(MAX_PENDING)
            } catch (e: Exception) {
                error = e.message ?: "Could not save photo."
            } finally {
                file.delete()
                busy = false
            }
        }
    }

    fun handlePickedFiles(uris: List<Uri>) {
        val room = MAX_PENDING - pending.size
        val slice = uris.take(room.coerceAtLeast(0))
        if (slice.isEmpty()) return
        busy = true
        scope.launch {
            val added = mutableListOf<Attachment>()
            try {
                withContext(Dispatchers.IO) {
                    for (uri in slice) {
                        added += saveDocument(context, store, uri)
                    }
                }
                pending = (pending + added).take(MAX_PENDING)
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { store.delete(added) }
                error = e.message ?: "Could not attach file."
            } finally {
                busy = false
            }
        }
    }

    fun removePending(id: String) {
        val target = pending.filter { it.id == id }
        pending = pending.filter { it.id != id }
        if (target.isNotEmpty()) {
            scope.launch(Dispatchers.IO) { store.delete(target) }
        }
    }

    fun takePending(): List<Attachment> {
        val out = pending
        pending = emptyList()
        return out
    }

    fun dispose() {
        recorder.cancel()
        cameraFile?.delete()
        cameraFile = null
        val leftover = pending
        pending = emptyList()
        if (leftover.isNotEmpty()) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { store.delete(leftover) }
        }
    }
}

@Composable
internal fun rememberAttachmentComposer(store: AttachmentStore): AttachmentComposerState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stateRef by remember { mutableStateOf<AttachmentComposerState?>(null) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        stateRef?.handlePickedImages(uris)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        stateRef?.handleCameraResult(ok)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        stateRef?.handlePickedFiles(uris)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        stateRef?.onMicPermissionResult(granted)
    }

    val state = remember(store, context) {
        AttachmentComposerState(
            store = store,
            context = context,
            scope = scope,
            onPickImagesLaunch = {
                imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onTakePhotoLaunch = { uri -> cameraLauncher.launch(uri) },
            onPickFilesLaunch = { filePicker.launch(arrayOf("*/*")) },
            onRequestMicLaunch = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
        )
    }
    stateRef = state

    LaunchedEffect(state.recording) {
        if (!state.recording) return@LaunchedEffect
        val startedAt = System.currentTimeMillis()
        while (state.recording) {
            val elapsed = System.currentTimeMillis() - startedAt
            state.elapsedMs = elapsed
            if (elapsed >= MAX_RECORD_MS) {
                state.finishRecording()
                break
            }
            delay(250)
        }
    }

    DisposableEffect(state) {
        onDispose { state.dispose() }
    }

    return state
}

private fun queryMeta(context: Context, uri: Uri): Pair<String?, Long?> {
    if (uri.scheme == "file") {
        val f = uri.path?.let(::File)
        return f?.name to f?.length()
    }
    var name: String? = null
    var size: Long? = null
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
        }
    }
    return name to size
}

private fun saveScaledImage(
    context: Context,
    store: AttachmentStore,
    uri: Uri,
    fallbackName: String = "image.jpg",
): Attachment {
    val (queriedName, _) = queryMeta(context, uri)
    val name = (queriedName ?: fallbackName).substringBeforeLast('.') + ".jpg"

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("Could not decode image.")

    var sample = 1
    while (bounds.outWidth / sample > MAX_IMAGE_DIM * 2 || bounds.outHeight / sample > MAX_IMAGE_DIM * 2) {
        sample *= 2
    }
    val decoded = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: error("Could not decode image.")

    val orientation = runCatching {
        context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

    val rotated = rotateBitmap(decoded, orientation)
    val scaled = scaleBitmap(rotated, MAX_IMAGE_DIM)
    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
    if (scaled !== rotated) scaled.recycle()
    if (rotated !== decoded) rotated.recycle()
    decoded.recycle()

    val bytes = out.toByteArray()
    if (bytes.size > AttachmentStore.MAX_BYTES) {
        error("$name is ${AttachmentStore.formatBytes(bytes.size.toLong())}; the limit is ${AttachmentStore.formatBytes(AttachmentStore.MAX_BYTES)}.")
    }
    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
    return store.save("image", name, "image/jpeg", b64, null)
}

private fun rotateBitmap(bmp: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        else -> return bmp
    }
    return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
}

private fun scaleBitmap(bmp: Bitmap, maxDim: Int): Bitmap {
    val w = bmp.width
    val h = bmp.height
    if (w <= maxDim && h <= maxDim) return bmp
    val ratio = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
    return Bitmap.createScaledBitmap(bmp, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
}

private fun saveDocument(context: Context, store: AttachmentStore, uri: Uri): Attachment {
    val (queriedName, queriedSize) = queryMeta(context, uri)
    val name = queriedName ?: "file"
    if (queriedSize != null && queriedSize > AttachmentStore.MAX_BYTES) {
        error("$name is ${AttachmentStore.formatBytes(queriedSize)}; the limit is ${AttachmentStore.formatBytes(AttachmentStore.MAX_BYTES)}.")
    }
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Could not read $name.")
    if (bytes.size > AttachmentStore.MAX_BYTES) {
        error("$name is ${AttachmentStore.formatBytes(bytes.size.toLong())}; the limit is ${AttachmentStore.formatBytes(AttachmentStore.MAX_BYTES)}.")
    }
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
    return store.save(AttachmentStore.kindForMime(mime, name), name, mime, b64, null)
}

@Composable
internal fun AttachmentThumb(
    att: Attachment,
    store: AttachmentStore,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val c = Bucket.colors
    val bitmap by produceState<ImageBitmap?>(null, att.id) {
        value = withContext(Dispatchers.IO) {
            val raw = store.loadBytes(att.id) ?: return@withContext null
            BitmapFactory.decodeByteArray(raw, 0, raw.size)?.asImageBitmap()
        }
    }
    val shape = RoundedCornerShape(8.dp)
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = att.name,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(shape),
        )
    } else {
        Box(
            modifier = modifier.size(size).clip(shape).background(c.bgPrimary),
            contentAlignment = Alignment.Center,
        ) {
            Text(kindIcon(att.kind), color = c.textMuted, fontSize = 16.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AttachmentList(
    attachments: List<Attachment>,
    store: AttachmentStore,
    textColor: Color,
    onPressItem: ((Int) -> Unit)?,
) {
    if (attachments.isEmpty()) return
    val images = attachments.filter { it.kind == "image" }
    val others = attachments.filter { it.kind != "image" }
    Column(Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (images.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                images.forEach { att ->
                    val idx = attachments.indexOf(att)
                    AttachmentThumb(
                        att = att,
                        store = store,
                        size = 88.dp,
                        modifier = if (onPressItem != null) Modifier.pressable { onPressItem(idx) } else Modifier,
                    )
                }
            }
        }
        others.forEach { att ->
            val idx = attachments.indexOf(att)
            Text(
                text = "${kindIcon(att.kind)} ${att.name} · ${describeAttachment(att)}",
                color = textColor.copy(alpha = 0.85f),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (onPressItem != null) Modifier.pressable { onPressItem(idx) } else Modifier,
            )
        }
    }
}

@Composable
internal fun PendingAttachmentsRow(
    items: List<Attachment>,
    busy: Boolean,
    store: AttachmentStore,
    onRemove: (String) -> Unit,
) {
    if (items.isEmpty() && !busy) return
    val c = Bucket.colors
    val rule = c.borderPrimary
    Row(
        Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { att ->
            Row(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.bgPrimary)
                    .border(1.dp, c.borderPrimary, RoundedCornerShape(10.dp))
                    .padding(start = 4.dp, top = 4.dp, bottom = 4.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (att.kind == "image") {
                    AttachmentThumb(att, store, 44.dp)
                } else {
                    Text(kindIcon(att.kind), fontSize = 22.sp, modifier = Modifier.padding(horizontal = 6.dp), color = c.textPrimary)
                }
                Column(Modifier.padding(start = 8.dp).widthIn(max = 120.dp)) {
                    Text(att.name, color = c.textPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(describeAttachment(att), color = c.textMuted, fontSize = 11.sp, maxLines = 1)
                }
                Text(
                    "✕",
                    color = c.danger,
                    fontSize = 16.sp,
                    modifier = Modifier.padding(start = 8.dp).pressable { onRemove(att.id) },
                )
            }
        }
        if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
        }
    }
}

@Composable
internal fun AttachMenuOverlay(
    visible: Boolean,
    bottomOffset: Dp,
    onClose: () -> Unit,
    onImage: () -> Unit,
    onCamera: () -> Unit,
    onFile: () -> Unit,
    onVoice: () -> Unit,
) {
    if (!visible) return
    BackHandler(onBack = onClose)
    val c = Bucket.colors
    val entries = listOf(
        Triple("▣", "Image", onImage),
        Triple("◎", "Camera", onCamera),
        Triple("▤", "File", onFile),
        Triple("♪", "Voice", onVoice),
    )
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(50f)
            .pressable(onClose),
        contentAlignment = Alignment.BottomStart,
    ) {
        val shape = RoundedCornerShape(14.dp)
        Column(
            Modifier
                .padding(start = 16.dp, bottom = bottomOffset)
                .widthIn(min = 170.dp)
                .shadow(8.dp, shape)
                .clip(shape)
                .background(c.bgPrimary)
                .border(1.dp, c.borderPrimary, shape)
                .pressable {}
                .padding(vertical = 6.dp),
        ) {
            entries.forEach { (icon, label, action) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pressable(action)
                        .padding(vertical = 12.dp, horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(icon, color = c.accent, fontSize = 18.sp, modifier = Modifier.width(28.dp))
                    Text(label, color = c.textPrimary, fontSize = 15.sp, modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
    }
}

@Composable
internal fun RecordingBar(
    elapsedMs: Long,
    onCancel: () -> Unit,
    onAttach: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Bucket.colors
    Row(
        modifier.heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "Cancel",
            color = c.danger,
            fontSize = 14.sp,
            modifier = Modifier.pressable(onCancel).padding(8.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("● ", color = c.danger, fontSize = 15.sp)
            Text(AttachmentStore.formatDuration(elapsedMs), color = c.textPrimary, fontSize = 15.sp)
        }
        Box(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(c.accent)
                .pressable(onAttach)
                .padding(vertical = 8.dp, horizontal = 14.dp),
        ) {
            Text("Attach", color = c.bgPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
