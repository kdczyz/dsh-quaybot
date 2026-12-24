package com.dsh.remote.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 产物下载进度换算、文件名清洗与可打开判定等纯逻辑的回归测试。 */
class DownloadFormatTest {

    @Test
    fun `fraction 在未知总长时返回 null`() {
        assertNull(DownloadFormat.fraction(0L, 0L))
        assertNull(DownloadFormat.fraction(1024L, -1L))
    }

    @Test
    fun `fraction 归一化并裁剪到 0 到 1`() {
        assertEquals(0f, DownloadFormat.fraction(0L, 100L)!!, 0.0001f)
        assertEquals(0.5f, DownloadFormat.fraction(50L, 100L)!!, 0.0001f)
        assertEquals(1f, DownloadFormat.fraction(500L, 100L)!!, 0.0001f)
    }

    @Test
    fun `percent 与 percentText`() {
        assertEquals(33, DownloadFormat.percent(1L, 3L))
        assertEquals(100, DownloadFormat.percent(9L, 9L))
        assertNull(DownloadFormat.percent(10L, 0L))
        assertEquals("下载中…", DownloadFormat.percentText(10L, 0L))
        assertEquals("50%", DownloadFormat.percentText(50L, 100L))
    }

    @Test
    fun `sizeProgressText 区分已知与未知总长`() {
        assertEquals("1.0 KB / 2.0 KB", DownloadFormat.sizeProgressText(1024L, 2048L))
        assertEquals("1.0 KB", DownloadFormat.sizeProgressText(1024L, 0L))
    }

    @Test
    fun `formatBytes 覆盖 B KB MB GB`() {
        assertEquals("512 B", DownloadFormat.formatBytes(512L))
        assertEquals("1.0 KB", DownloadFormat.formatBytes(1024L))
        assertEquals("1.5 MB", DownloadFormat.formatBytes(1024L * 1024L * 3 / 2))
        assertEquals("2.00 GB", DownloadFormat.formatBytes(1024L * 1024L * 1024L * 2))
    }

    @Test
    fun `sanitizeFileName 替换非法字符并保留中文`() {
        assertEquals("a_b_c.txt", DownloadFormat.sanitizeFileName("a/b:c.txt"))
        assertEquals("项目_报告.pdf", DownloadFormat.sanitizeFileName("项目/报告.pdf"))
        assertEquals("download.bin", DownloadFormat.sanitizeFileName("   "))
        assertEquals("report.md", DownloadFormat.sanitizeFileName("../report.md"))
    }

    @Test
    fun `withSuffix 保留扩展名`() {
        assertEquals("report_1.md", DownloadFormat.withSuffix("report.md", "1"))
        assertEquals("README_2", DownloadFormat.withSuffix("README", "2"))
        assertEquals("report.md", DownloadFormat.withSuffix("report.md", ""))
    }

    @Test
    fun `ensureExtension 仅在缺少扩展名时补齐`() {
        assertEquals("clip.mp4", DownloadFormat.ensureExtension("clip", "video/mp4"))
        assertEquals("shot.jpg", DownloadFormat.ensureExtension("shot", "image/jpeg; charset=binary"))
        assertEquals("notes.md", DownloadFormat.ensureExtension("notes", "text/markdown"))
        assertEquals("report.pdf", DownloadFormat.ensureExtension("report.pdf", "application/octet-stream"))
        assertEquals("blob", DownloadFormat.ensureExtension("blob", "application/octet-stream"))
    }

    @Test
    fun `isImage 同时识别 MIME 与扩展名`() {
        assertTrue(DownloadFormat.isImage("image/png", "a.bin"))
        assertTrue(DownloadFormat.isImage("application/octet-stream", "a.WEBP"))
        assertFalse(DownloadFormat.isImage("application/pdf", "a.pdf"))
    }

    @Test
    fun `DownloadTaskState 派生状态`() {
        val running = DownloadTaskState(key = "artifact:x", fileName = "a.bin", bytesReceived = 50L, bytesTotal = 100L)
        assertTrue(running.isRunning)
        assertFalse(running.isFinished)
        assertEquals("50%", running.percentText)

        val saved = SavedDownload(location = "下载/a.bin", uriString = "content://x", fileName = "a.bin", mimeType = "application/octet-stream", sizeBytes = 100L)
        val done = running.copy(phase = DownloadPhase.DONE, saved = saved)
        assertTrue(done.isFinished)
        assertFalse(done.isRunning)

        val unopenable = running.copy(phase = DownloadPhase.DONE, saved = saved.copy(uriString = ""))
        assertFalse(unopenable.isFinished)
    }

    @Test
    fun `打开文件时使用明确且稳定的查看器 MIME`() {
        assertEquals("application/vnd.android.package-archive", DownloadFormat.viewMime("QuayBot.apk", "application/octet-stream"))
        assertEquals("text/plain", DownloadFormat.viewMime("README.md", ""))
        assertEquals("application/zip", DownloadFormat.viewMime("bundle.zip", ""))
        assertEquals("application/pdf", DownloadFormat.viewMime("report.bin", "application/pdf; charset=binary"))
    }

    @Test
    fun `speedText 按字节速率输出可读文案`() {
        assertEquals("", DownloadFormat.speedText(null))
        assertEquals("", DownloadFormat.speedText(0L))
        assertEquals("512 B/s", DownloadFormat.speedText(512L))
        assertEquals("1.5 MB/s", DownloadFormat.speedText(1024L * 1024L * 3 / 2))
    }

    @Test
    fun `etaText 按时长输出中文倒计时`() {
        assertEquals("", DownloadFormat.etaText(null))
        assertEquals("", DownloadFormat.etaText(-1L))
        assertEquals("不足 1 秒", DownloadFormat.etaText(0L))
        assertEquals("45 秒", DownloadFormat.etaText(45L))
        assertEquals("3 分 20 秒", DownloadFormat.etaText(200L))
        assertEquals("5 分", DownloadFormat.etaText(300L))
        assertEquals("1 小时 5 分", DownloadFormat.etaText(3900L))
        assertEquals("2 小时", DownloadFormat.etaText(7200L))
    }

    @Test
    fun `DownloadRateEstimator 用滑动窗口算速度并推算剩余时间`() {
        val est = DownloadRateEstimator(windowMs = 2_000L, minWindowMs = 400L)
        // 首个样本窗口不足，速度未知
        assertEquals(null to null, est.onProgress(0L, 1_000L, 0L))
        // 1 秒内收 500B → 约 500B/s；剩余 500B → 约 1 秒
        val (speed, eta) = est.onProgress(500L, 1_000L, 1_000L)
        assertTrue(speed != null && speed in 480L..520L)
        assertEquals(1L, eta!!)
    }

    @Test
    fun `progressDetailText 拼百分比 大小 速度与剩余时间`() {
        val running = DownloadTaskState(
            key = "artifact:x", fileName = "a.bin",
            bytesReceived = 50L, bytesTotal = 100L,
            speedBps = 1024L, etaSeconds = 12L,
        )
        assertEquals("50% · 50 B / 100 B · 1.0 KB/s · 剩余 12 秒", running.progressDetailText)
        // 总长未知也显示估算百分比，但不显示 ETA（无法准确推算）
        val unknown = running.copy(bytesTotal = 0L, speedBps = 1024L, etaSeconds = null)
        assertEquals("0% · 50 B · 1.0 KB/s", unknown.progressDetailText)
        // 完成态固定 100%
        val saved = SavedDownload("下载/a.bin", "content://x", "a.bin", "application/octet-stream", 100L)
        val done = running.copy(
            phase = DownloadPhase.DONE, saved = saved,
            bytesReceived = 100L, bytesTotal = 100L,
        )
        assertEquals("100% · 100 B / 100 B · 1.0 KB/s · 剩余 12 秒", done.progressDetailText)
    }

    @Test
    fun `progressDetailText 过滤无效速度并在保存阶段给出提示`() {
        val zeroSpeed = DownloadTaskState(
            key = "presented:/tmp/a.apk",
            fileName = "a.apk",
            bytesReceived = 50L,
            bytesTotal = 100L,
            speedBps = 0L,
            etaSeconds = -1L,
        )
        assertEquals("50% · 50 B / 100 B", zeroSpeed.progressDetailText)

        val saving = zeroSpeed.copy(
            phase = DownloadPhase.SAVING,
            bytesReceived = 100L,
            speedBps = 1024L,
            etaSeconds = 0L,
        )
        assertEquals("100% · 100 B / 100 B · 正在保存…", saving.progressDetailText)
    }

    @Test
    fun `DownloadRateEstimator 在字节回退时重置滑动窗口`() {
        val est = DownloadRateEstimator(windowMs = 2_000L, minWindowMs = 400L)
        est.onProgress(0L, 1_000L, 0L)
        val (s1, _) = est.onProgress(500L, 1_000L, 1_000L)
        assertTrue(s1 != null && s1 > 0L)

        // 回落通道重新从 0 开始下载
        assertEquals(null to null, est.onProgress(0L, 1_000L, 1_200L))
        val (s2, eta2) = est.onProgress(200L, 1_000L, 2_200L)
        assertTrue("s2=$s2", s2 != null && s2 in 180L..220L)
        assertEquals(4L, eta2!!)
    }

    @Test
    fun `UnknownTotalProgress 单调增长且趋近但不到 100`() {
        assertEquals(0, UnknownTotalProgress.estimatePercent(0L))
        val p1 = UnknownTotalProgress.estimatePercent(256L * 1024L)
        val p2 = UnknownTotalProgress.estimatePercent(1024L * 1024L)
        val p3 = UnknownTotalProgress.estimatePercent(10L * 1024L * 1024L)
        assertTrue("p1=$p1 p2=$p2", p1 < p2)
        assertTrue("p2=$p2 p3=$p3", p2 < p3)
        assertTrue("p3=$p3", p3 in 90..99)
        assertEquals(50, UnknownTotalProgress.estimatePercent(1024L * 1024L))
    }

    @Test
    fun `下载任务键保持稳定`() {
        assertEquals("artifact:abc", artifactDownloadKey(" abc "))
        assertEquals("presented:/tmp/报告.pdf", presentedDownloadKey("/tmp/报告.pdf"))
        assertEquals("bundle", BUNDLE_DOWNLOAD_KEY)
    }
}
