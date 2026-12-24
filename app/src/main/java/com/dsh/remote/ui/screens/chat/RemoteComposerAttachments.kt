package com.dsh.remote.ui.screens.chat

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import com.dsh.remote.ui.screens.CameraTakePictureContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * 远程 CLI（Codex / Antigravity）共用的输入栏附件暂存器。
 *
 * - 图片（相册 / 拍照）：后台按 EXIF 校正方向并压缩至长边 ≤1568px JPEG，立即可发；
 * - 文件：通过 [uploadRemote] 经 SSH 二进制流上传至远端宿主机目录，支持失败重试与外部打开预览。
 */
internal class RemoteComposerAttachmentState(
    private val context: Context,
    private val scope: CoroutineScope,
    private val uploadRemote: suspend (fileName: String, bytes: ByteArray) -> String,
    private val onNotice: (String) -> Unit,
) {
    private data class Staged(
        val ui: PendingComposerAttachment,
        val payload: RemoteAttachmentPayload,
    )

    private val staged = mutableListOf<Staged>()
    var pendingAttachments by mutableStateOf<List<PendingComposerAttachment>>(emptyList())
        private set

    private fun publish() {
        pendingAttachments = staged.map { it.ui }
    }

    fun hasReadyAttachments(): Boolean = staged.any { it.ui.status == AttachmentUploadStatus.READY }

    fun canSendAttachments(): Boolean =
        staged.isNotEmpty() &&
            staged.none { it.ui.status == AttachmentUploadStatus.UPLOADING || it.ui.status == AttachmentUploadStatus.ERROR }

    /** 取出当前已就绪附件并清空待发送队列（发送时调用）。 */
    fun consumeReadyAttachments(): List<RemoteAttachmentPayload> {
        val out = staged
            .filter { it.ui.status == AttachmentUploadStatus.READY }
            .map { it.payload }
        staged.clear()
        publish()
        return out
    }

    fun createCameraOutputUri(): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "shot_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    fun addImageFromUri(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val loaded = readCompressedImage(context, uri)
            withContext(Dispatchers.Main) {
                if (loaded == null) {
                    onNotice("读取图片失败")
                    return@withContext
                }
                val id = "img-${UUID.randomUUID()}"
                val payload = RemoteAttachmentPayload(
                    id = id,
                    isImage = true,
                    name = loaded.name,
                    mediaType = loaded.mediaType,
                    bytes = loaded.bytes,
                )
                val ui = PendingComposerAttachment(
                    id = id,
                    isImage = true,
                    name = loaded.name,
                    mediaType = loaded.mediaType,
                    sizeBytes = loaded.bytes.size.toLong(),
                    previewBytes = loaded.bytes,
                    status = AttachmentUploadStatus.READY,
                )
                staged.add(Staged(ui = ui, payload = payload))
                publish()
            }
        }
    }

    fun addFileFromUri(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            if (mime.startsWith("image/")) {
                addImageFromUri(uri)
                return@launch
            }
            val raw = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (raw == null || raw.isEmpty()) {
                withContext(Dispatchers.Main) { onNotice("读取文件失败或文件为空") }
                return@launch
            }
            if (raw.size > RemoteAttachmentHelper.MAX_UPLOAD_BYTES) {
                withContext(Dispatchers.Main) {
                    onNotice("文件过大（上限 ${RemoteAttachmentHelper.formatSize(RemoteAttachmentHelper.MAX_UPLOAD_BYTES.toLong())}）")
                }
                return@launch
            }
            val displayName = resolveDisplayName(context, uri) ?: "file_${System.currentTimeMillis()}"
            val id = "file-${UUID.randomUUID()}"
            val payload = RemoteAttachmentPayload(
                id = id,
                isImage = false,
                name = displayName,
                mediaType = mime,
                bytes = raw,
            )
            withContext(Dispatchers.Main) {
                staged.add(
                    Staged(
                        ui = PendingComposerAttachment(
                            id = id,
                            isImage = false,
                            name = displayName,
                            mediaType = mime,
                            sizeBytes = raw.size.toLong(),
                            status = AttachmentUploadStatus.UPLOADING,
                        ),
                        payload = payload,
                    ),
                )
                publish()
            }
            uploadStagedFile(id, displayName, raw)
        }
    }

    fun retry(id: String) {
        val idx = staged.indexOfFirst { it.ui.id == id }
        if (idx < 0) return
        val cur = staged[idx]
        if (cur.payload.isImage) return
        staged[idx] = cur.copy(
            ui = cur.ui.copy(status = AttachmentUploadStatus.UPLOADING, errorMessage = null),
        )
        publish()
        scope.launch(Dispatchers.IO) {
            uploadStagedFile(id, cur.payload.name, cur.payload.bytes)
        }
    }

    fun remove(id: String) {
        if (staged.removeAll { it.ui.id == id }) {
            publish()
        }
    }

    fun openExternal(id: String) {
        val entry = staged.firstOrNull { it.ui.id == id } ?: return
        val bytes = entry.payload.bytes
        if (bytes.isEmpty()) {
            onNotice("附件内容尚未就绪，请稍后重试")
            return
        }
        val name = entry.ui.name.ifBlank { if (entry.ui.isImage) "image.jpg" else "attachment.bin" }
        val mime = entry.ui.mediaType.ifBlank {
            if (entry.ui.isImage) "image/jpeg" else "application/octet-stream"
        }
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, "preview").apply { mkdirs() }
                val safe = RemoteAttachmentHelper.sanitizeFileName(name)
                val target = File(dir, safe)
                target.writeBytes(bytes)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(view, "打开附件").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }.onFailure { err ->
                withContext(Dispatchers.Main) {
                    onNotice("无法打开附件：${err.message ?: err.javaClass.simpleName}")
                }
            }
        }
    }

    private suspend fun uploadStagedFile(id: String, name: String, bytes: ByteArray) {
        val result = runCatching { uploadRemote(name, bytes) }
        withContext(Dispatchers.Main) {
            val idx = staged.indexOfFirst { it.ui.id == id }
            if (idx < 0) return@withContext
            val cur = staged[idx]
            result.onSuccess { remotePath ->
                staged[idx] = cur.copy(
                    ui = cur.ui.copy(status = AttachmentUploadStatus.READY, errorMessage = null),
                    payload = cur.payload.copy(remotePath = remotePath),
                )
            }.onFailure { err ->
                val msg = err.message ?: "上传失败"
                staged[idx] = cur.copy(
                    ui = cur.ui.copy(status = AttachmentUploadStatus.ERROR, errorMessage = msg),
                )
                onNotice("上传附件失败：$msg")
            }
            publish()
        }
    }
}

internal class RemoteComposerAttachmentHandle(
    val state: RemoteComposerAttachmentState,
    val launchAlbum: () -> Unit,
    val launchCamera: () -> Unit,
    val launchFiles: () -> Unit,
)

@Composable
internal fun rememberRemoteComposerAttachments(
    key: Any?,
    uploadRemote: suspend (fileName: String, bytes: ByteArray) -> String,
): RemoteComposerAttachmentHandle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uploadRef = rememberUpdatedState(uploadRemote)
    val notice: (String) -> Unit = remember(context) {
        { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    }
    val state = remember(key) {
        RemoteComposerAttachmentState(
            context = context.applicationContext,
            scope = scope,
            uploadRemote = { name, bytes -> uploadRef.value(name, bytes) },
            onNotice = notice,
        )
    }

    var cameraOutputUri by remember(key) { mutableStateOf<Uri?>(null) }

    val pickAlbumLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(5),
    ) { uris ->
        uris.forEach { state.addImageFromUri(it) }
    }
    val pickFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        uris.forEach { state.addFileFromUri(it) }
    }
    val takeCameraPhotoLauncher = rememberLauncherForActivityResult(
        CameraTakePictureContract(),
    ) { ok ->
        val u = cameraOutputUri
        cameraOutputUri = null
        if (ok && u != null) state.addImageFromUri(u)
    }

    val launchCameraCapture: () -> Unit = remember(state, context, takeCameraPhotoLauncher) {
        {
            if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
                notice("当前设备没有可用的相机")
            } else {
                runCatching {
                    val u = state.createCameraOutputUri()
                    cameraOutputUri = u
                    takeCameraPhotoLauncher.launch(u)
                }.onFailure { e ->
                    cameraOutputUri = null
                    notice(
                        when (e) {
                            is ActivityNotFoundException -> "未找到可用的相机应用"
                            is SecurityException -> "需要相机权限才能拍照"
                            else -> "打开相机失败：${e.message ?: e.javaClass.simpleName}"
                        },
                    )
                }
            }
            Unit
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            notice("未授予相机权限，请在系统设置中允许使用相机")
        }
    }

    val launchAlbum = remember(pickAlbumLauncher) {
        {
            pickAlbumLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }
    }
    val launchFiles = remember(pickFilesLauncher) {
        { pickFilesLauncher.launch(arrayOf("*/*")) }
    }
    val launchCamera: () -> Unit = remember(context, launchCameraCapture, cameraPermissionLauncher) {
        {
            val cameraGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED
            if (cameraGranted) {
                launchCameraCapture()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    return remember(state, launchAlbum, launchCamera, launchFiles) {
        RemoteComposerAttachmentHandle(
            state = state,
            launchAlbum = launchAlbum,
            launchCamera = launchCamera,
            launchFiles = launchFiles,
        )
    }
}

private data class CompressedImage(
    val name: String,
    val mediaType: String,
    val bytes: ByteArray,
)

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)?.takeIf { it.isNotBlank() }
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}

private fun readCompressedImage(context: Context, uri: Uri): CompressedImage? {
    return runCatching {
        val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
        if (raw.isEmpty()) return null
        val name = resolveDisplayName(context, uri) ?: "图片.jpg"
        val compressed = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            var sample = 1
            val maxSide = maxOf(opts.outWidth, opts.outHeight)
            while (maxSide / sample > 1568) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts) ?: return@runCatching raw
            val rotated = rotateBitmapIfNeeded(decoded, raw)
            val out = ByteArrayOutputStream()
            rotated.compress(Bitmap.CompressFormat.JPEG, 82, out)
            if (rotated !== decoded) decoded.recycle()
            rotated.recycle()
            out.toByteArray()
        }.getOrDefault(raw)
        val finalMime = if (compressed === raw) {
            when (mime.lowercase()) {
                "image/png", "image/jpeg", "image/webp", "image/gif" -> mime.lowercase()
                else -> "image/jpeg"
            }
        } else {
            "image/jpeg"
        }
        CompressedImage(name = name, mediaType = finalMime, bytes = compressed)
    }.getOrNull()
}

private fun rotateBitmapIfNeeded(bitmap: Bitmap, raw: ByteArray): Bitmap {
    val orientation = runCatching {
        ExifInterface(ByteArrayInputStream(raw)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> return bitmap
    }
    val matrix = Matrix().apply { postRotate(degrees) }
    return runCatching {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.getOrDefault(bitmap)
}
