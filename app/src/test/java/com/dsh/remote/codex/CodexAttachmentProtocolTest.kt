package com.dsh.remote.codex

import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexAttachmentProtocolTest {

    @Test
    fun `buildCodexTurnInput emits text image data url and remote file note`() {
        val imgBytes = byteArrayOf(7, 8, 9, 10)
        val img = RemoteAttachmentPayload(
            id = "img-1",
            isImage = true,
            name = "photo.jpg",
            mediaType = "image/jpeg",
            bytes = imgBytes,
        )
        val localImg = RemoteAttachmentPayload(
            id = "img-2",
            isImage = true,
            name = "remote.png",
            mediaType = "image/png",
            bytes = ByteArray(0),
            remotePath = "/home/ubuntu/remote.png",
        )
        val pdf = RemoteAttachmentPayload(
            id = "file-1",
            isImage = false,
            name = "notes.txt",
            mediaType = "text/plain",
            bytes = "hello".toByteArray(),
            remotePath = "/home/ubuntu/.quay-codex/attachments/1_notes.txt",
        )

        val input = buildCodexTurnInput("分析附件", listOf(img, localImg, pdf))
        assertEquals(3, input.size)

        val textBlock = input[0].jsonObject
        assertEquals("text", textBlock["type"]?.jsonPrimitive?.content)
        val text = textBlock["text"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(text.contains("分析附件"))
        assertTrue(text.contains("/home/ubuntu/.quay-codex/attachments/1_notes.txt"))

        val imageBlock = input[1].jsonObject
        assertEquals("image", imageBlock["type"]?.jsonPrimitive?.content)
        val url = imageBlock["url"]?.jsonPrimitive?.content.orEmpty()
        assertArrayEquals(imgBytes, RemoteAttachmentHelper.decodeDataUrl(url))

        val localBlock = input[2].jsonObject
        assertEquals("localImage", localBlock["type"]?.jsonPrimitive?.content)
        assertEquals("/home/ubuntu/remote.png", localBlock["path"]?.jsonPrimitive?.content)
    }

    @Test
    fun `parseCodexUserContent extracts text and image attachments`() {
        val imgBytes = byteArrayOf(1, 3, 5, 7)
        val dataUrl = RemoteAttachmentHelper.buildDataUrl("image/jpeg", imgBytes)
        val item: JsonObject = buildJsonObject {
            put("id", "u1")
            put("type", "userMessage")
            put(
                "content",
                buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", "看下这张图")
                    })
                    add(buildJsonObject {
                        put("type", "image")
                        put("url", dataUrl)
                    })
                    add(buildJsonObject {
                        put("type", "localImage")
                        put("path", "/tmp/screen.png")
                    })
                },
            )
        }

        val (text, attachments) = parseCodexUserContent(item)
        assertEquals("看下这张图", text)
        assertEquals(2, attachments.size)
        assertTrue(attachments[0].isImage)
        assertEquals(imgBytes.size.toLong(), attachments[0].bytes)
        assertArrayEquals(imgBytes, RemoteAttachmentHelper.loadInlineAttachmentBytes(attachments[0]))
        assertEquals("screen.png", attachments[1].name)
        assertEquals("/tmp/screen.png", attachments[1].inlineRef)
    }
}
