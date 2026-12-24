package com.dsh.remote.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteAttachmentHelperTest {

    @Test
    fun `sanitizeFileName strips paths unsafe chars and preserves extension`() {
        assertEquals("report_final_.pdf", RemoteAttachmentHelper.sanitizeFileName("../../dir/report final!.pdf"))
        assertEquals("需求文档_v2.docx", RemoteAttachmentHelper.sanitizeFileName("需求文档 v2.docx"))
        assertEquals("file.bin", RemoteAttachmentHelper.sanitizeFileName("   "))
        assertEquals("secret.env", RemoteAttachmentHelper.sanitizeFileName(".secret.env"))

        val longName = "a".repeat(140) + ".tar.gz"
        val sanitized = RemoteAttachmentHelper.sanitizeFileName(longName)
        assertTrue(sanitized.length <= 100)
        assertTrue(sanitized.endsWith(".gz"))
    }

    @Test
    fun `dataUrl roundtrip encodes and decodes image bytes`() {
        val raw = byteArrayOf(1, 2, 3, 4, 5, 127, -128)
        val url = RemoteAttachmentHelper.buildDataUrl("image/png", raw)
        assertTrue(url.startsWith("data:image/png;base64,"))
        assertArrayEquals(raw, RemoteAttachmentHelper.decodeDataUrl(url))
        assertNull(RemoteAttachmentHelper.decodeDataUrl("https://example.com/a.png"))
        assertNull(RemoteAttachmentHelper.decodeDataUrl("data:text/plain,hello"))
    }

    @Test
    fun `composePromptText combines user text and uploaded file paths`() {
        val image = RemoteAttachmentPayload(
            id = "img-1",
            isImage = true,
            name = "shot.jpg",
            mediaType = "image/jpeg",
            bytes = byteArrayOf(1, 2, 3),
        )
        val doc = RemoteAttachmentPayload(
            id = "file-1",
            isImage = false,
            name = "spec.pdf",
            mediaType = "application/pdf",
            bytes = ByteArray(2048),
            remotePath = "/home/ubuntu/.quay-codex/attachments/1_spec.pdf",
        )

        assertEquals("请帮我看看", RemoteAttachmentHelper.composePromptText("请帮我看看", listOf(image)))
        assertEquals("", RemoteAttachmentHelper.composePromptText("   ", listOf(image)))

        val fileOnly = RemoteAttachmentHelper.composePromptText("", listOf(doc))
        assertTrue(fileOnly.contains("spec.pdf"))
        assertTrue(fileOnly.contains("2 KB"))
        assertTrue(fileOnly.contains("/home/ubuntu/.quay-codex/attachments/1_spec.pdf"))

        val combined = RemoteAttachmentHelper.composePromptText("总结一下", listOf(image, doc))
        assertTrue(combined.startsWith("总结一下\n\n[附件文件: spec.pdf"))
    }

    @Test
    fun `toMessageAttachments exposes inline image bytes and file metadata`() {
        val imgBytes = byteArrayOf(10, 20, 30)
        val img = RemoteAttachmentPayload("i1", true, "pic.jpg", "image/jpeg", imgBytes)
        val file = RemoteAttachmentPayload("f1", false, "data.csv", "text/csv", ByteArray(512), "/tmp/data.csv")

        val mapped = RemoteAttachmentHelper.toMessageAttachments(listOf(img, file))
        assertEquals(2, mapped.size)
        assertTrue(mapped[0].isImage)
        assertArrayEquals(imgBytes, RemoteAttachmentHelper.loadInlineAttachmentBytes(mapped[0]))
        assertFalse(mapped[1].isImage)
        assertEquals("/tmp/data.csv", mapped[1].inlineRef)
        assertNull(RemoteAttachmentHelper.loadInlineAttachmentBytes(mapped[1]))
    }
}
