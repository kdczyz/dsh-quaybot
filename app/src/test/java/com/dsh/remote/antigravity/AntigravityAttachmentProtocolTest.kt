package com.dsh.remote.antigravity

import com.dsh.remote.ssh.RemoteAttachmentHelper
import com.dsh.remote.ssh.RemoteAttachmentPayload
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AntigravityAttachmentProtocolTest {

    @Test
    fun `buildAntigravityPromptBlocks emits ACP text and base64 image blocks`() {
        val imgBytes = byteArrayOf(11, 22, 33, 44)
        val img = RemoteAttachmentPayload(
            id = "img-1",
            isImage = true,
            name = "cam.jpg",
            mediaType = "image/jpeg",
            bytes = imgBytes,
        )
        val doc = RemoteAttachmentPayload(
            id = "file-1",
            isImage = false,
            name = "report.pdf",
            mediaType = "application/pdf",
            bytes = ByteArray(1024),
            remotePath = "/home/ubuntu/.quay-antigravity/attachments/1_report.pdf",
        )

        val blocks = buildAntigravityPromptBlocks("请总结", listOf(img, doc))
        assertEquals(2, blocks.size)

        val textBlock = blocks[0].jsonObject
        assertEquals("text", textBlock["type"]?.jsonPrimitive?.content)
        val text = textBlock["text"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(text.contains("请总结"))
        assertTrue(text.contains("/home/ubuntu/.quay-antigravity/attachments/1_report.pdf"))

        val imageBlock = blocks[1].jsonObject
        assertEquals("image", imageBlock["type"]?.jsonPrimitive?.content)
        assertEquals("image/jpeg", imageBlock["mimeType"]?.jsonPrimitive?.content)
        val decoded = Base64.getDecoder().decode(imageBlock["data"]?.jsonPrimitive?.content.orEmpty())
        assertArrayEquals(imgBytes, decoded)
    }

    @Test
    fun `parseAntigravityUserChunkAttachment handles image and ignores text chunks`() {
        val raw = byteArrayOf(4, 5, 6, 7)
        val b64 = Base64.getEncoder().encodeToString(raw)
        val imgUpdate = buildJsonObject {
            put(
                "content",
                buildJsonObject {
                    put("type", "image")
                    put("mimeType", "image/png")
                    put("data", b64)
                },
            )
        }
        val textUpdate = buildJsonObject {
            put(
                "content",
                buildJsonObject {
                    put("type", "text")
                    put("text", "hello")
                },
            )
        }

        val parsed = parseAntigravityUserChunkAttachment(imgUpdate)
        assertNotNull(parsed)
        assertTrue(parsed!!.isImage)
        assertEquals("image/png", parsed.mediaType)
        assertEquals(raw.size.toLong(), parsed.bytes)
        assertArrayEquals(raw, RemoteAttachmentHelper.loadInlineAttachmentBytes(parsed))
        assertNull(parseAntigravityUserChunkAttachment(textUpdate))
    }
}
