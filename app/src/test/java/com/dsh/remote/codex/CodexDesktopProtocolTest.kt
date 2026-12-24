package com.dsh.remote.codex

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexDesktopProtocolTest {

    @Test
    fun `parseUnifiedDiffArtifacts splits multi-file git diff cleanly`() {
        val diff = """
            diff --git a/src/Main.kt b/src/Main.kt
            index 111..222 100644
            --- a/src/Main.kt
            +++ b/src/Main.kt
            @@ -1 +1 @@
            -old
            +new
            diff --git a/README.md b/README.md
            --- a/README.md
            +++ b/README.md
            @@ -1 +1 @@
            -a
            +b
        """.trimIndent()
        val arts = parseUnifiedDiffArtifacts(diff)
        assertEquals(2, arts.size)
        assertEquals("src/Main.kt", arts[0].path)
        assertTrue(arts[0].diff.contains("+new"))
        assertEquals("README.md", arts[1].path)
        assertTrue(arts[1].diff.contains("+b"))
    }

    @Test
    fun `toThreadSummary extracts status name and archived flag`() {
        val raw = buildJsonObject {
            put("id", "thr-123")
            put("name", "Desktop Sync Thread")
            put("cwd", "/home/ubuntu/Desktop/Quay")
            put("updatedAt", 1766491000L)
            put("model", "gpt-5.4")
            put("status", buildJsonObject { put("type", "active") })
        }
        val summary = raw.toThreadSummary(archivedOverride = false)!!
        assertEquals("thr-123", summary.id)
        assertEquals("Desktop Sync Thread", summary.preview)
        assertEquals("active", summary.status)
        assertEquals("gpt-5.4", summary.model)
    }
}
