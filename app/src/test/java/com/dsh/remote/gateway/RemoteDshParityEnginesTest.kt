package com.dsh.remote.gateway

import com.dsh.remote.antigravity.AntigravitySessionSummary
import com.dsh.remote.antigravity.mergeAntigravitySessionsWithOverlay
import com.dsh.remote.codex.CodexThreadSummary
import com.dsh.remote.codex.mergeCodexThreadsWithOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RemoteDshParityEnginesTest {

    @Test
    fun `RemoteStreamDisplayPump seeds history settled without typewriter replay`() {
        val pump = RemoteStreamDisplayPump()
        pump.seedSettled("m1", "已完成的完整历史回复")
        assertFalse(pump.hasPendingWork())
        assertEquals("已完成的完整历史回复", pump.visibleTextFor("m1", "已完成的完整历史回复"))
    }

    @Test
    fun `RemoteStreamDisplayPump extracts prefix tail deltas and drains smoothly`() {
        val pump = RemoteStreamDisplayPump(settleTimeoutMs = 800L, charsPerFrameBase = 3)
        pump.seedSettled("m1", "Hello")
        pump.pushFullText("m1", "Hello world!", isRunning = true)
        assertTrue(pump.hasPendingWork())

        // 第一帧最多吐出 3 个新增字符（"Hello" + " wo"）
        val f1 = pump.stepFrame(nowMs = 1_000L)
        assertTrue(f1.changed)
        assertEquals("Hello wo", f1.visibleText)
        assertTrue(f1.hasMoreWork)

        // 继续推进直到全部吐空
        var latest = f1
        var guard = 0
        while (latest.hasMoreWork && guard++ < 20) {
            latest = pump.stepFrame(nowMs = 1_000L + guard * 16L)
        }
        assertEquals("Hello world!", latest.visibleText)
        assertFalse(latest.hasMoreWork)
    }

    @Test
    fun `RemoteStreamDisplayPump snaps immediately on non-prefix rewrite and resets cleanly`() {
        val pump = RemoteStreamDisplayPump(charsPerFrameBase = 2)
        pump.pushDelta("m1", "原始文本很长很长很长")
        assertTrue(pump.hasPendingWork())

        // 服务端改写为非前缀文本 → 立即对齐
        pump.pushFullText("m1", "改写后正文", isRunning = true)
        assertEquals("改写后正文", pump.visibleTextFor("m1", "改写后正文"))

        // 切换会话 reset 后不串台
        pump.reset()
        assertNull(pump.activeTargetId())
        assertFalse(pump.hasPendingWork())
    }

    @Test
    fun `RemoteStreamDisplayPump force-settles after 800ms safety timeout`() {
        val pump = RemoteStreamDisplayPump(settleTimeoutMs = 800L, charsPerFrameBase = 2)
        val longText = "A".repeat(120)
        pump.pushDelta("m1", longText)
        pump.markRunFinished(nowMs = 10_000L)

        // 未到 800ms 时仍按匀速吐字
        val mid = pump.stepFrame(nowMs = 10_016L)
        assertFalse(mid.settled)
        assertTrue(mid.visibleText.length < longText.length)

        // 超过 800ms 兜底强制放空，绝不截断尾字
        val done = pump.stepFrame(nowMs = 10_850L)
        assertTrue(done.settled)
        assertEquals(longText, done.visibleText)
        assertFalse(done.hasMoreWork)
    }

    @Test
    fun `RemoteSessionMemoryLru evicts least-recently-used session per host`() {
        val lru = RemoteSessionMemoryLru<String>(maxEntriesPerHost = 2)
        lru.put("h1", "s1", "one")
        lru.put("h1", "s2", "two")
        // 访问 s1 使其变为最近使用
        assertEquals("one", lru.get("h1", "s1"))
        lru.put("h1", "s3", "three")

        assertEquals(2, lru.sizeForHost("h1"))
        assertNotNull(lru.get("h1", "s1"))
        assertNull(lru.get("h1", "s2"))
        assertEquals("three", lru.get("h1", "s3"))
    }

    @Test
    fun `evictExcessSessionFiles keeps newest enc json files`() {
        val dir = Files.createTempDirectory("quay-lru-test").toFile()
        try {
            val f1 = File(dir, "s1.enc.json").apply { writeText("1"); setLastModified(1_000L) }
            val f2 = File(dir, "s2.enc.json").apply { writeText("2"); setLastModified(2_000L) }
            val f3 = File(dir, "s3.enc.json").apply { writeText("3"); setLastModified(3_000L) }
            evictExcessSessionFiles(dir, maxFiles = 2)
            assertFalse(f1.exists())
            assertTrue(f2.exists())
            assertTrue(f3.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `Antigravity and Codex LocalFirstOverlay mergers suppress stale snapshots and guard rollbacks`() {
        val agyRaw = listOf(
            AntigravitySessionSummary(id = "a1", cwd = "/w", title = "旧标题", updatedAt = 100L, pinned = false, archived = false),
            AntigravitySessionSummary(id = "a2", cwd = "/w", title = "待删", updatedAt = 90L),
        )
        val agyMerged = mergeAntigravitySessionsWithOverlay(
            host = agyRaw,
            pinned = mapOf("a1" to true),
            titles = mapOf("a1" to "新标题"),
            archived = mapOf("a1" to true),
            deletedIds = setOf("a2"),
        )
        assertEquals(1, agyMerged.size)
        assertEquals("a1", agyMerged[0].id)
        assertEquals("新标题", agyMerged[0].title)
        assertTrue(agyMerged[0].pinned)
        assertTrue(agyMerged[0].archived)

        val codexRaw = listOf(
            CodexThreadSummary(id = "c1", preview = "old", cwd = "/w", updatedAt = 100L, model = null, status = "idle"),
            CodexThreadSummary(id = "c2", preview = "del", cwd = "/w", updatedAt = 80L, model = null, status = "idle"),
        )
        val codexMerged = mergeCodexThreadsWithOverlay(
            host = codexRaw,
            pinned = mapOf("c1" to true),
            titles = mapOf("c1" to "renamed"),
            archived = mapOf("c1" to true),
            deletedIds = setOf("c2"),
        )
        assertEquals(1, codexMerged.size)
        assertEquals("renamed", codexMerged[0].preview)
        assertTrue(codexMerged[0].pinned)
        assertTrue(codexMerged[0].archived)

        // 代次并发语义：旧 RPC 失败 clear(oldSeq) 不覆盖用户后一次点击
        val overlay = LocalFirstOverlay<String, Boolean>()
        val seq1 = overlay.put("a1", true)
        val seq2 = overlay.put("a1", false)
        overlay.clear("a1", seq1)
        assertEquals(false, overlay.snapshot()["a1"])
        overlay.clear("a1", seq2)
        assertTrue(overlay.isEmpty())
    }

    @Test
    fun `RemoteLatencyMetrics formats compact diagnostic summary`() {
        val m = RemoteLatencyMetrics(
            lastSessionOpenMs = 2L,
            lastSessionOpenFromCache = true,
            lastFirstTokenMs = 145L,
            prewarmedCount = 3,
        )
        assertEquals("切会话 2ms（热缓存命中） · 首字 145ms · 已预热 3 个会话", m.formatSummary())
    }
}
