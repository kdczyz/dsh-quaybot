package com.dsh.remote.feedback

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * 本机反馈服务器的持久化存储：每条反馈一行 JSON（JSONL），只写入 App 私有目录。
 */
class LocalFeedbackStore(private val file: File) {
    private val lock = Any()

    fun append(entry: FeedbackEntry) {
        synchronized(lock) {
            file.parentFile?.mkdirs()
            file.appendText(FeedbackRules.json.encodeToString(entry) + "\n", Charsets.UTF_8)
        }
    }

    fun readAll(): List<FeedbackEntry> = synchronized(lock) {
        if (!file.isFile) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull { line ->
            if (line.isBlank()) null
            else runCatching { FeedbackRules.json.decodeFromString<FeedbackEntry>(line) }.getOrNull()
        }
    }
}
