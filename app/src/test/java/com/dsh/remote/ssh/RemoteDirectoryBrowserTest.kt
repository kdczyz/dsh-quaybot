package com.dsh.remote.ssh

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteDirectoryBrowserTest {

    @Test
    fun `buildCrumbs builds root and nested path segments`() {
        val rootCrumbs = RemoteDirectoryBrowser.buildCrumbs("/")
        assertEquals(1, rootCrumbs.size)
        assertEquals("/", rootCrumbs[0].path)

        val nested = RemoteDirectoryBrowser.buildCrumbs("/home/ubuntu/Desktop/Quay")
        assertEquals(
            listOf("/", "/home", "/home/ubuntu", "/home/ubuntu/Desktop", "/home/ubuntu/Desktop/Quay"),
            nested.map { it.path },
        )
        assertEquals(
            listOf("/", "home", "ubuntu", "Desktop", "Quay"),
            nested.map { it.name },
        )
    }
}
