package com.dsh.remote.codex

import com.dsh.remote.ui.screens.codex.buildCodexFolders
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexWorkspaceFoldersTest {

    private fun thread(
        id: String,
        cwd: String,
        updatedAt: Long = 100L,
        projectId: String? = null,
    ) = CodexThreadSummary(
        id = id,
        preview = id,
        cwd = cwd,
        updatedAt = updatedAt,
        model = null,
        projectId = projectId,
        status = "idle",
    )

    @Test
    fun `codex folders merge path variants and disambiguate same basename`() {
        val threads = listOf(
            thread("a", "file:///home/ubuntu/Desktop/Quay/"),
            thread("b", "~/Desktop/Quay"),
            thread("c", "/home/ubuntu/Desktop/Quay"),
            thread("d", "/home/ubuntu/Downloads/Quay"),
        )
        val folders = buildCodexFolders(
            threads = threads,
            projects = emptyList(),
            activeThreadId = null,
            running = false,
            runningThreadIds = emptySet(),
            pinnedThreadIds = emptySet(),
            collapsed = emptySet(),
            home = "/home/ubuntu",
        )
        val desktop = folders.firstOrNull { it.id == "cwd:/home/ubuntu/Desktop/Quay" }
        assertEquals(3, desktop?.sessions?.size)
        val names = folders.map { it.name }.toSet()
        // 同名不同目录已消歧
        assertEquals(2, folders.size)
        assertEquals(setOf("Quay · Desktop", "Quay · Downloads"), names)
    }

    @Test
    fun `codex project matching handles normalized root prefix`() {
        val projects = listOf(
            CodexProject(id = "p1", name = "Quay 项目", roots = listOf("file:///home/ubuntu/Desktop/Quay/")),
        )
        val threads = listOf(
            thread("a", "/home/ubuntu/Desktop/Quay/sub"),
            thread("b", "/home/ubuntu/Desktop/Quay-other"),
        )
        val folders = buildCodexFolders(
            threads = threads,
            projects = projects,
            activeThreadId = null,
            running = false,
            runningThreadIds = emptySet(),
            pinnedThreadIds = emptySet(),
            collapsed = emptySet(),
            home = "/home/ubuntu",
        )
        val projectFolder = folders.first { it.id == "project:p1" }
        assertEquals(1, projectFolder.sessions.size)
        assertEquals("a", projectFolder.sessions.first().id)
    }
}
