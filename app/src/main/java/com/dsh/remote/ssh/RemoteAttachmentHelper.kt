package com.dsh.remote.ssh

import com.dsh.remote.gateway.MessageAttachment
import java.util.Base64
import java.util.Locale

/**
 * 远程 CLI（Codex / Antigravity）待发送或随消息附带的附件载体。
 *
 * - 图片：[bytes] 为压缩后的 JPEG/PNG/WebP/GIF 原始字节，可直接转为 base64 / data URL 随请求发送；
 * - 文件：先通过 SSH 上传至远端宿主机目录，[remotePath] 保存远端绝对路径，提示词中附上元数据与路径供远端 Agent 读取。
 */
data class RemoteAttachmentPayload(
    val id: String,
    val isImage: Boolean,
    val name: String,
    val mediaType: String,
    val bytes: ByteArray,
    val remotePath: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RemoteAttachmentPayload) return false
        return id == other.id &&
            isImage == other.isImage &&
            name == other.name &&
            mediaType == other.mediaType &&
            remotePath == other.remotePath &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + isImage.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + mediaType.hashCode()
        result = 31 * result + (remotePath?.hashCode() ?: 0)
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

internal object RemoteAttachmentHelper {
    const val MAX_UPLOAD_BYTES: Int = 25 * 1024 * 1024

    /**
     * 把任意本地文件名规范化为可安全落在 POSIX 文件系统的单段文件名（无路径分隔符、无控制字符、保留扩展名）。
     */
    fun sanitizeFileName(raw: String): String {
        val trimmed = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        if (trimmed.isBlank()) return "file.bin"
        val cleaned = trimmed
            .replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
            .replace(Regex("_+"), "_")
            .trimStart('.')
            .trim('_')
        if (cleaned.isBlank()) return "file.bin"
        if (cleaned.length <= 100) return cleaned
        val dot = cleaned.lastIndexOf('.')
        return if (dot in 1 until cleaned.length && cleaned.length - dot <= 16) {
            val ext = cleaned.substring(dot)
            val stem = cleaned.substring(0, (100 - ext.length).coerceAtLeast(1)).trimEnd('_', '.')
            (if (stem.isBlank()) "file" else stem) + ext
        } else {
            cleaned.take(100)
        }
    }

    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> "${((bytes + 512L) / 1024L).coerceAtLeast(1L)} KB"
        else -> "$bytes B"
    }

    fun buildDataUrl(mediaType: String, bytes: ByteArray): String {
        val mime = mediaType.ifBlank { "image/jpeg" }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        return "data:$mime;base64,$encoded"
    }

    fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    /** 解码 `data:<mime>;base64,<data>` 形态的内联图片字节；非 data URL 返回 null。 */
    fun decodeDataUrl(ref: String): ByteArray? {
        if (!ref.startsWith("data:", ignoreCase = true)) return null
        val comma = ref.indexOf(',')
        if (comma < 0 || comma + 1 >= ref.length) return null
        val header = ref.substring(0, comma)
        if (!header.contains(";base64", ignoreCase = true)) return null
        return runCatching { Base64.getDecoder().decode(ref.substring(comma + 1)) }.getOrNull()
    }

    /** 把已上传到远端的非图片附件整理为供远程 CLI Agent 直接读取的说明块。 */
    fun buildFileReferencePrompt(files: List<RemoteAttachmentPayload>): String {
        if (files.isEmpty()) return ""
        return files.joinToString("\n") { file ->
            val path = file.remotePath.orEmpty().trim()
            val meta = buildString {
                append(formatSize(file.bytes.size.toLong()))
                if (file.mediaType.isNotBlank()) append(", ").append(file.mediaType)
            }
            if (path.isNotBlank()) {
                "[附件文件: ${file.name} ($meta)]\n远端路径: $path"
            } else {
                "[附件文件: ${file.name} ($meta)]"
            }
        }
    }

    /** 合并用户输入文本与远端文件引用块，保证仅发附件或图文混发都有清晰上下文。 */
    fun composePromptText(userText: String, attachments: List<RemoteAttachmentPayload>): String {
        val text = userText.trim()
        val fileNote = buildFileReferencePrompt(attachments.filterNot { it.isImage })
        return when {
            text.isNotEmpty() && fileNote.isNotEmpty() -> "$text\n\n$fileNote"
            text.isNotEmpty() -> text
            fileNote.isNotEmpty() -> fileNote
            else -> ""
        }
    }

    /** 转为统一气泡渲染用的 [MessageAttachment] 列表（保留内联图片字节与文件元数据）。 */
    fun toMessageAttachments(attachments: List<RemoteAttachmentPayload>): List<MessageAttachment> =
        attachments.map { att ->
            if (att.isImage) {
                MessageAttachment(
                    isImage = true,
                    name = att.name,
                    mediaType = att.mediaType.ifBlank { "image/jpeg" },
                    bytes = att.bytes.size.toLong(),
                    inlineRef = buildDataUrl(att.mediaType, att.bytes),
                )
            } else {
                MessageAttachment(
                    isImage = false,
                    name = att.name,
                    mediaType = att.mediaType,
                    bytes = att.bytes.size.toLong(),
                    inlineRef = att.remotePath.orEmpty(),
                )
            }
        }

    /** 生成气泡/历史记录回显用的简洁文本（保留用户原始文字；仅传图片且无文字时留空交由缩略图渲染）。 */
    fun displayTextForBubble(userText: String, attachments: List<RemoteAttachmentPayload>): String {
        val trimmed = userText.trim()
        if (trimmed.isNotEmpty()) return trimmed
        return if (attachments.isNotEmpty()) "" else ""
    }

    /** 供 `UserBubble.loadAttachmentBytes` 读取内联 data URL 图片字节。 */
    fun loadInlineAttachmentBytes(attachment: MessageAttachment): ByteArray? =
        if (attachment.isImage) decodeDataUrl(attachment.inlineRef) else null

    /** 上传附件到远端指定子目录（相对于 `$HOME`），返回远端实际绝对路径。 */
    suspend fun uploadToRemote(
        session: SshSession,
        subdir: String,
        fileName: String,
        bytes: ByteArray,
        prefix: String = System.currentTimeMillis().toString(),
    ): String {
        if (bytes.isEmpty()) throw IllegalArgumentException("文件内容为空")
        if (bytes.size > MAX_UPLOAD_BYTES) {
            throw IllegalArgumentException("文件过大（上限 ${formatSize(MAX_UPLOAD_BYTES.toLong())}）")
        }
        val safeName = sanitizeFileName(fileName)
        val safePrefix = prefix.replace(Regex("[^A-Za-z0-9_-]"), "").take(24).ifBlank {
            System.currentTimeMillis().toString()
        }
        val finalName = "${safePrefix}_$safeName"
        return session.uploadFile(subdir, finalName, bytes)
    }
}
