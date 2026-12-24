package com.dsh.remote.antigravity

import com.dsh.remote.ui.screens.antigravity.buildAntigravityFolders
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityWorkspaceNormalizationTest {

    @Test
    fun `normalizeAntigravityCwd unifies file uri tilde trailing and duplicate slashes`() {
        assertEquals("/home/ubuntu/Desktop/Quay", normalizeAntigravityCwd("file:///home/ubuntu/Desktop/Quay"))
        assertEquals("/home/ubuntu/Desktop/Quay", normalizeAntigravityCwd("file:///home/ubuntu/Desktop/Quay/"))
        assertEquals("/home/ubuntu/Desktop/Quay", normalizeAntigravityCwd("/home/ubuntu//Desktop/Quay//"))
        assertEquals("/home/ubuntu/Desktop/Quay", normalizeAntigravityCwd("~/Desktop/Quay/", "/home/ubuntu"))
        assertEquals("/home/ubuntu/Desktop/Quay with space", normalizeAntigravityCwd("file:///home/ubuntu/Desktop/Quay%20with%20space"))
        assertEquals("C:/Users/me/Quay", normalizeAntigravityCwd("file:///C:/Users/me/Quay/"))
        assertEquals("/", normalizeAntigravityCwd("/"))
        assertEquals("", normalizeAntigravityCwd("   "))
        assertEquals("~/Desktop/Quay", normalizeAntigravityCwd("~/Desktop/Quay/"))
    }

    @Test
    fun `primaryWorkspaceCwd prefers git root over home and attached folders`() {
        val home = "/home/ubuntu"
        val workspaces = listOf(
            buildJsonObject {
                put("workspaceFolderAbsoluteUri", "file:///home/ubuntu/Desktop/public-bot")
                put("repository", buildJsonObject {})
            },
            buildJsonObject {
                put("workspaceFolderAbsoluteUri", "file:///home/ubuntu")
                put("repository", buildJsonObject {})
            },
            buildJsonObject {
                put("workspaceFolderAbsoluteUri", "file:///home/ubuntu/Desktop/Quay")
                put("gitRootAbsoluteUri", "file:///home/ubuntu/Desktop/Quay")
                put("repository", buildJsonObject { put("computedName", "kdczyz/dsh-quaybot") })
            },
        )
        assertEquals("/home/ubuntu/Desktop/Quay", primaryWorkspaceCwd(workspaces, home))

        val noGit = workspaces.take(2)
        assertEquals("/home/ubuntu/Desktop/public-bot", primaryWorkspaceCwd(noGit, home))

        val homeOnly = listOf(
            buildJsonObject { put("workspaceFolderAbsoluteUri", "file:///home/ubuntu") },
        )
        assertEquals("/home/ubuntu", primaryWorkspaceCwd(homeOnly, home))
    }

    @Test
    fun `trajectoryMetadataCwd reads single trajectory metadata workspaces`() {
        val response = buildJsonObject {
            put("trajectory", buildJsonObject {
                put("metadata", buildJsonObject {
                    put("workspaces", buildJsonArray {
                        add(buildJsonObject { put("workspaceFolderAbsoluteUri", "file:///home/ubuntu") })
                        add(buildJsonObject {
                            put("workspaceFolderAbsoluteUri", "file:///home/ubuntu/Desktop/Quay")
                            put("gitRootAbsoluteUri", "file:///home/ubuntu/Desktop/Quay")
                        })
                    })
                })
            })
        }
        assertEquals("/home/ubuntu/Desktop/Quay", trajectoryMetadataCwd(response, "/home/ubuntu"))

        val uriOnly = buildJsonObject {
            put("trajectory", buildJsonObject {
                put("metadata", buildJsonObject {
                    put("workspaceUris", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("file:///home/ubuntu/Desktop/Quay/"))
                    })
                })
            })
        }
        assertEquals("/home/ubuntu/Desktop/Quay", trajectoryMetadataCwd(uriOnly, "/home/ubuntu"))
    }

    @Test
    fun `buildAntigravityFolders merges uri tilde slash variants into one folder`() {
        val sessions = listOf(
            AntigravitySessionSummary(
                id = "s1",
                cwd = "/home/ubuntu/Desktop/Quay",
                title = "桌面会话",
                updatedAt = 300L,
            ),
            AntigravitySessionSummary(
                id = "s2",
                cwd = "file:///home/ubuntu/Desktop/Quay/",
                title = "远程会话",
                updatedAt = 200L,
            ),
            AntigravitySessionSummary(
                id = "s3",
                cwd = "~/Desktop/Quay//",
                title = "CLI 会话",
                updatedAt = 100L,
            ),
        )
        val folders = buildAntigravityFolders(
            sessions = sessions,
            activeSessionId = null,
            running = false,
            runningSessionIds = emptySet(),
            collapsed = emptySet(),
            home = "/home/ubuntu",
        )
        val quayFolders = folders.filter { it.name == "Quay" }
        assertEquals(1, quayFolders.size)
        assertEquals(3, quayFolders.first().sessions.size)
        assertEquals("cwd:/home/ubuntu/Desktop/Quay", quayFolders.first().id)
    }

    @Test
    fun `buildAntigravityFolders disambiguates different directories sharing basename`() {
        val sessions = listOf(
            AntigravitySessionSummary(
                id = "a1",
                cwd = "/home/ubuntu/Desktop/Quay",
                title = "桌面",
                updatedAt = 300L,
            ),
            AntigravitySessionSummary(
                id = "a2",
                cwd = "/home/ubuntu/Downloads/Quay",
                title = "下载副本",
                updatedAt = 200L,
            ),
        )
        val folders = buildAntigravityFolders(
            sessions = sessions,
            activeSessionId = null,
            running = false,
            runningSessionIds = emptySet(),
            collapsed = emptySet(),
            home = "/home/ubuntu",
        )
        assertEquals(2, folders.size)
        val names = folders.map { it.name }.toSet()
        assertTrue(names.contains("Desktop/Quay"))
        assertTrue(names.contains("Downloads/Quay"))
    }
}
