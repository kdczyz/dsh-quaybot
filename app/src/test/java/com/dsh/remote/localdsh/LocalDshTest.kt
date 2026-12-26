package com.dsh.remote.localdsh

import com.dsh.remote.gateway.ConnectionKind
import com.dsh.remote.gateway.GatewayEntry
import com.dsh.remote.gateway.GatewayRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

class LocalDshTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `paths abi detection and mirror mapping`() {
        val root = tmp.newFolder("app")
        val arm = LocalDshPaths(root, root, root, listOf("arm64-v8a", "armeabi-v7a"))
        assertTrue(arm.isAbiSupported)
        assertEquals("arm64-v8a", arm.primaryAbi)
        assertEquals("arm64", arm.ubuntuArch)
        assertEquals("arm64", arm.nodeArch)

        val x64 = LocalDshPaths(root, root, root, listOf("x86_64"))
        assertTrue(x64.isAbiSupported)
        assertEquals("x86_64", x64.primaryAbi)
        assertEquals("amd64", x64.ubuntuArch)
        assertEquals("x64", x64.nodeArch)

        val arm32 = LocalDshPaths(root, root, root, listOf("armeabi-v7a"))
        assertFalse(arm32.isAbiSupported)

        // 插件管理器依赖的 pnpm 必须落在容器 PATH（/usr/local/bin）与全局 node_modules 中
        assertEquals(File(arm.rootfsDir, "usr/local/bin/pnpm"), arm.pnpmBinHostFile)
        assertEquals(
            File(arm.rootfsDir, "usr/local/lib/node_modules/pnpm/bin/pnpm.cjs"),
            arm.pnpmEntryJsHostFile,
        )

        // BOT 插件安装到本机 DSH 默认启动的 web profile 中
        assertEquals(File(arm.dshHomeDir, "profiles/web"), arm.dshWebProfileDir)
        assertEquals(File(arm.dshWebProfileDir, "node_modules/dsh-quay-bot"), arm.botPluginDirHostFile)
        assertNull(LocalDshInstaller.readInstalledBotPluginVersion(arm))
        arm.botPluginPackageJsonHostFile.apply {
            parentFile?.mkdirs()
            writeText("""{"name":"dsh-quay-bot","version":"1.0.29"}""")
        }
        assertEquals("1.0.29", LocalDshInstaller.readInstalledBotPluginVersion(arm))
    }

    @Test
    fun `bot plugin install command targets latest npm version in web profile`() {
        val cmd = LocalDshInstaller.buildBotPluginInstallCommand(
            dshEntry = "/usr/local/bin/dsh",
            registry = "https://registry.npmmirror.com",
        )
        assertEquals("/usr/local/bin/node", cmd[0])
        assertEquals("/usr/local/bin/dsh", cmd[1])
        assertTrue(cmd.containsAll(listOf("plugin", "--profile", "web", "add", "dsh-quay-bot@latest")))
        assertTrue(cmd.contains("--registry=https://registry.npmmirror.com"))
        val pinned = LocalDshInstaller.buildBotPluginInstallCommand(
            dshEntry = "/usr/local/bin/dsh",
            registry = "https://registry.npmjs.org",
            packageSpec = "dsh-quay-bot@1.0.29",
        )
        assertTrue(pinned.contains("dsh-quay-bot@1.0.29"))
        assertEquals(4, LocalDshInstallStep.INSTALLING_BOT_PLUGIN.index)
        assertEquals(5, LocalDshInstallStep.VERIFYING.index)
    }

    @Test
    fun `managed installation detection requires proot libs, sh, node and dsh`() {
        val files = tmp.newFolder("files")
        val cache = tmp.newFolder("cache")
        val libs = tmp.newFolder("libs")
        val paths = LocalDshPaths(files, cache, libs, listOf("arm64-v8a"))

        assertFalse(LocalDshEnvironment.isManagedInstalled(paths))

        listOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so").forEach {
            File(libs, it).writeText("elf")
        }
        assertTrue(paths.hasNativeProotAssets())
        assertFalse(LocalDshEnvironment.isManagedInstalled(paths))

        // 仅有残缺文件但缺少完成标记时，不应误判为已安装
        File(paths.rootfsDir, "bin/sh").apply { parentFile?.mkdirs(); writeText("#!/bin/sh") }
        paths.nodeBinaryHostFile.apply { parentFile?.mkdirs(); writeText("node") }
        paths.dshEntryJsHostFile.apply { parentFile?.mkdirs(); writeText("console.log('dsh')") }
        assertFalse(LocalDshEnvironment.isManagedInstalled(paths))

        // 补齐全部阶段完成标记与 meta.json 后才视为完整安装
        paths.stateDir.mkdirs()
        paths.rootfsReadyMarker.writeText("24.04.5")
        paths.nodeReadyMarker.writeText("v24.24.0")
        paths.dshReadyMarker.writeText("1")
        LocalDshMeta.write(paths.metaFile, LocalDshMeta(nodeVersion = "v24.24.0", dshVersion = "0.2.2-rc.5"))
        assertTrue(LocalDshEnvironment.isManagedInstalled(paths))

        paths.dshPackageJsonHostFile.apply {
            parentFile?.mkdirs()
            writeText("""{"name":"@deepseek-ai/dsh","version":"0.2.2-rc.5"}""")
        }
        assertEquals("0.2.2-rc.5", LocalDshEnvironment.readInstalledDshVersion(paths))
    }

    @Test
    fun `startup failure summary preserves top root cause lines before pending list`() {
        val root = tmp.newFolder("diag")
        val paths = LocalDshPaths(root, root, root, listOf("arm64-v8a"))
        val logs = mutableListOf(
            "启动命令: node /usr/local/bin/dsh web --host 127.0.0.1 --port 3080 --no-open",
            "dsh: startup failed — required plugins did not start:",
            "  webserver: Error: EACCES permission denied",
        )
        for (i in 1..30) logs += "  pending-plugin-$i    connection"
        val summary = LocalDshRuntime.formatStartupFailureSummary(paths, 1, logs)
        assertTrue(summary.contains("webserver: Error: EACCES permission denied"))
        assertTrue(summary.contains("另有"))
    }

    @Test
    fun `meta roundtrip persists fields cleanly`() {
        val metaFile = File(tmp.newFolder("state"), "meta.json")
        val meta = LocalDshMeta(
            installedAt = 1700000000000L,
            abi = "arm64-v8a",
            ubuntuVersion = "24.04.5",
            nodeVersion = "v24.24.0",
            dshVersion = "0.2.2-rc.5",
            preferredPort = 3080,
        )
        LocalDshMeta.write(metaFile, meta)
        assertEquals(meta, LocalDshMeta.read(metaFile))
    }

    @Test
    fun `parseLaunchEndpoint parses plain and ansi colored dsh web output`() {
        val ep1 = LocalDshRuntime.parseLaunchEndpoint("dsh web listening on http://127.0.0.1:45123/?token=abc_XYZ-99")
        assertNotNull(ep1)
        assertEquals(45123, ep1!!.port)
        assertEquals("abc_XYZ-99", ep1.token)
        assertEquals("http://127.0.0.1:45123", ep1.baseUrl)
        assertEquals("127.0.0.1:45123", ep1.authority)

        val ep2 = LocalDshRuntime.parseLaunchEndpoint("\u001B[32mReady:\u001B[0m http://127.0.0.1:3080/?token=tok123456\u001B[0m")
        assertNotNull(ep2)
        assertEquals(3080, ep2!!.port)
        assertEquals("tok123456", ep2.token)

        assertNull(LocalDshRuntime.parseLaunchEndpoint("starting server..."))
        assertNull(LocalDshRuntime.parseLaunchEndpoint("http://127.0.0.1:3080/no-token"))
    }

    @Test
    fun `tar gz extractor handles strip components, pax headers, files and rejects traversal`() = runBlocking {
        assertEquals("bin/node", TarGzExtractor.normalizeEntryPath("node-v24/bin/node", stripComponents = 1))
        assertNull(TarGzExtractor.normalizeEntryPath("node-v24/", stripComponents = 1))
        assertEquals("etc/hosts", TarGzExtractor.normalizeEntryPath("./etc/hosts", stripComponents = 0))

        val pax = TarGzExtractor.parsePaxHeaders("25 path=top/bin/long.txt\n")
        assertEquals("top/bin/long.txt", pax["path"])

        var threw = false
        try {
            TarGzExtractor.normalizeEntryPath("../evil/file", stripComponents = 0)
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("expected path traversal rejection", threw)

        val archive = File(tmp.root, "sample.tar.gz")
        FileOutputStream(archive).use { fos ->
            GZIPOutputStream(fos).use { gzos ->
                writeTarEntry(gzos, "top/bin/hello.txt", '0', "hello-dsh".toByteArray(), 0b111101101)
                // 结束双零块
                gzos.write(ByteArray(1024))
            }
        }
        val dest = tmp.newFolder("extracted")
        TarGzExtractor.extract(archive, dest, stripComponents = 1)
        val out = File(dest, "bin/hello.txt")
        assertTrue(out.isFile)
        assertEquals("hello-dsh", out.readText())
    }

    @Test
    fun `gateway registry serializes LOCAL entry cleanly`() {
        val reg = GatewayRegistry(
            listOf(
                GatewayEntry(
                    id = "local-1",
                    kind = ConnectionKind.LOCAL,
                    name = "本机 DSH",
                    url = "http://127.0.0.1:3080",
                    localDshPort = 3080,
                    localDshMode = "managed",
                ),
            ),
        )
        val back = GatewayRegistry.decode(reg.encode())
        assertEquals(1, back.entries.size)
        val entry = back.entries.single()
        assertEquals(ConnectionKind.LOCAL, entry.kind)
        assertEquals(3080, entry.localDshPort)
        assertEquals("managed", entry.localDshMode)
    }

    @Test
    fun `power save mode defaults to keeping local dsh alive on exit`() {
        assertFalse(LocalDshPrefs.shouldStopOnAppExit(false))
        assertTrue(LocalDshPrefs.shouldStopOnAppExit(true))
    }

    @Test
    fun `bundle mirror candidates prioritize custom mirror then china mirrors then github`() {
        val urls = LocalDshBundle.candidateUrlsForAsset(
            fileName = "local-dsh-engine-arm64-v8a.tar.gz",
            customMirrorBase = "https://cdn.example.com/dsh/",
        )
        assertEquals("https://cdn.example.com/dsh/local-dsh-engine-arm64-v8a.tar.gz", urls.first())
        assertTrue(urls.any { it.startsWith("https://gh-proxy.com/https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/") })
        assertEquals(
            "https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/local-dsh-engine-arm64-v8a.tar.gz",
            urls.last(),
        )

        val templated = LocalDshBundle.candidateUrlsForAsset(
            fileName = "manifest.json",
            customMirrorBase = "https://proxy.my.dev/?target={url}",
        )
        assertEquals(
            "https://proxy.my.dev/?target=https://github.com/kdczyz/dshphone/releases/download/local-dsh-latest/manifest.json",
            templated.first(),
        )
    }

    @Test
    fun `bundle manifest parsing, sha256 verification and semver compare`() {
        val raw = """
            {
              "schemaVersion": 1,
              "dshVersion": "0.3.0-rc.1",
              "baseVersion": "ubuntu24.04.5-v24.24.0",
              "ubuntuVersion": "24.04.5",
              "nodeVersion": "v24.24.0",
              "abis": {
                "arm64-v8a": {
                  "base": { "file": "local-dsh-base-arm64-v8a.tar.gz", "sha256": "aaa", "size": 100 },
                  "engine": { "file": "local-dsh-engine-arm64-v8a.tar.gz", "sha256": "bbb", "size": 200 }
                }
              }
            }
        """.trimIndent()
        val m = LocalDshBundle.parseManifest(raw)
        assertNotNull(m)
        assertEquals("0.3.0-rc.1", m!!.dshVersion)
        assertEquals("local-dsh-engine-arm64-v8a.tar.gz", m.abis["arm64-v8a"]?.engine?.file)

        val f = File(tmp.root, "hash-test.bin").apply { writeText("quaybot-dsh") }
        val digest = LocalDshBundle.sha256Hex(f)
        assertEquals(64, digest.length)
        assertTrue(LocalDshBundle.verifySha256(f, digest))
        assertFalse(LocalDshBundle.verifySha256(f, "0".repeat(64)))

        assertTrue(LocalDshBundle.isNewerVersion("0.3.0-rc.1", "0.2.2-rc.5"))
        assertTrue(LocalDshBundle.isNewerVersion("0.3.0", "0.3.0-rc.1"))
        assertFalse(LocalDshBundle.isNewerVersion("0.2.2-rc.5", "0.2.2-rc.5"))
        assertFalse(LocalDshBundle.isNewerVersion("0.2.2-rc.1", "0.2.2-rc.5"))
    }

    @Test
    fun `device permissions snapshot counts core and runtime grants accurately`() {
        val empty = com.dsh.remote.device.DevicePermissionsSnapshot(exactAlarmAllowed = false)
        assertEquals(0, empty.coreGrantedCount)
        assertEquals(0, empty.runtimeGrantedCount)
        assertEquals(16, empty.totalCount)

        val partial = com.dsh.remote.device.DevicePermissionsSnapshot(
            accessibilityEnabled = true,
            allFilesAccess = true,
            ignoreBatteryOptimizations = true,
            exactAlarmAllowed = true,
            cameraGranted = true,
            microphoneGranted = true,
        )
        assertEquals(4, partial.coreGrantedCount)
        assertEquals(2, partial.runtimeGrantedCount)
        assertEquals(6, partial.totalGrantedCount)
    }

    private fun writeTarEntry(os: OutputStream, name: String, type: Char, payload: ByteArray, mode: Int) {
        val header = ByteArray(512)
        name.toByteArray(Charsets.UTF_8).copyInto(header, 0)
        String.format("%07o\u0000", mode).toByteArray(Charsets.US_ASCII).copyInto(header, 100)
        "0000000\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 108)
        "0000000\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 116)
        String.format("%011o\u0000", payload.size).toByteArray(Charsets.US_ASCII).copyInto(header, 124)
        "00000000000\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 136)
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = type.code.toByte()
        "ustar\u000000".toByteArray(Charsets.US_ASCII).copyInto(header, 257)
        val sum = header.sumOf { it.toInt() and 0xFF }
        String.format("%06o\u0000 ", sum).toByteArray(Charsets.US_ASCII).copyInto(header, 148)
        os.write(header)
        os.write(payload)
        val pad = (512 - (payload.size % 512)) % 512
        if (pad > 0) os.write(ByteArray(pad))
    }
}
