package com.chessblitz

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StockfishProvisionerTest {
    @Test
    fun `uses a configured stockfish path without querying releases`() {
        val directory = Files.createTempDirectory("stockfish-configured")
        val executable = directory.resolve("stockfish")
        Files.writeString(executable, "#!/bin/sh\nexit 0\n")
        executable.toFile().setExecutable(true)
        val provider = object : StockfishReleaseProvider {
            override fun latestRelease(): StockfishRelease = error("release API must not be called")
            override fun download(asset: StockfishAsset, destination: Path) = error("download must not be called")
        }

        val resolved = StockfishProvisioner(provider, "Linux", "x86_64")
            .ensureAvailable(executable.toString(), directory.resolve("data"), directory.resolve(".env"))

        assertEquals(executable.toAbsolutePath().normalize(), resolved)
    }

    @Test
    fun `reuses a cached Stockfish installation without network access`() {
        val directory = Files.createTempDirectory("stockfish-cached")
        val executable = directory.resolve("engines/stockfish-cached/stockfish")
        Files.createDirectories(executable.parent)
        Files.writeString(
            executable,
            "#!/bin/sh\nwhile IFS= read -r command; do [ \"${'$'}command\" = uci ] && echo uciok; [ \"${'$'}command\" = quit ] && exit 0; done\n",
        )
        executable.toFile().setExecutable(true)
        val provider = object : StockfishReleaseProvider {
            override fun latestRelease(): StockfishRelease = error("cached install should avoid network access")
            override fun download(asset: StockfishAsset, destination: Path) = error("cached install should avoid download")
        }

        val resolved = StockfishProvisioner(provider, "Linux", "x86_64")
            .ensureAvailable(null, directory, directory.resolve(".env"))

        assertEquals(executable.toAbsolutePath().normalize(), resolved)
    }

    @Test
    fun `downloads probes and configures a platform engine when no path is set`() {
        val directory = Files.createTempDirectory("stockfish-provision")
        val archive = createFakeEngineArchive(directory)
        val provider = object : StockfishReleaseProvider {
            override fun latestRelease() = StockfishRelease(
                "test-release",
                listOf(StockfishAsset("stockfish-windows-x86-64-universal.zip", "https://github.com/test.zip", "unused", Files.size(archive))),
            )

            override fun download(asset: StockfishAsset, destination: Path) {
                Files.copy(archive, destination)
            }
        }
        val envFile = directory.resolve(".env")
        Files.writeString(envFile, "# local settings\nSTOCKFISH_PATH=\nAPP_DATA_DIR=\nSTOCKFISH_PATH=/old/path\n")
        val provisioner = StockfishProvisioner(provider, osName = "Windows 11", architecture = "amd64")

        val executable = provisioner.ensureAvailable(null, directory.resolve("data"), envFile)

        assertTrue(Files.isExecutable(executable))
        val envLines = Files.readAllLines(envFile)
        assertEquals(1, envLines.count { it.startsWith("STOCKFISH_PATH=") })
        assertEquals(executable.toAbsolutePath().normalize().toString(), AppConfig.load(envFile, emptyMap()).stockfishPath)
    }

    @Test
    fun `maps supported desktop platforms to official assets`() {
        val provisioner = StockfishProvisioner(
            releases = object : StockfishReleaseProvider {
                override fun latestRelease() = error("not called")
                override fun download(asset: StockfishAsset, destination: Path) = error("not called")
            },
            osName = "macOS",
            architecture = "aarch64",
        )

        assertEquals("stockfish-macos-universal.tar.gz", provisioner.assetNameFor("Mac OS X", "aarch64"))
        assertEquals("stockfish-linux-arm64-universal.tar.gz", provisioner.assetNameFor("Linux", "aarch64"))
        assertEquals("stockfish-windows-x86-64-universal.zip", provisioner.assetNameFor("Windows 11", "amd64"))
        assertFailsWith<IllegalStateException> {
            provisioner.assetNameFor("FreeBSD", "x86_64")
        }
    }

    @Test
    fun `rejects zip path traversal`() {
        val directory = Files.createTempDirectory("stockfish-traversal")
        val archive = directory.resolve("bad.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry("../outside"))
            zip.write("unsafe".toByteArray())
            zip.closeEntry()
        }
        val provider = object : StockfishReleaseProvider {
            override fun latestRelease() = StockfishRelease(
                "bad-release",
                listOf(StockfishAsset("stockfish-windows-x86-64-universal.zip", "https://github.com/test.zip", "unused", Files.size(archive))),
            )

            override fun download(asset: StockfishAsset, destination: Path) {
                Files.copy(archive, destination)
            }
        }

        assertFailsWith<IllegalArgumentException> {
            StockfishProvisioner(provider, "Windows 11", "amd64")
                .ensureAvailable(null, directory.resolve("data"), directory.resolve(".env"))
        }
        assertTrue(!Files.exists(directory.resolve("outside")))
    }

    private fun createFakeEngineArchive(directory: Path): Path {
        val archive = directory.resolve("fake-engine.zip")
        val engineScript = """
            #!/bin/sh
            while IFS= read -r command; do
              case "${'$'}command" in
                uci) echo "uciok" ;;
                quit) exit 0 ;;
              esac
            done
        """.trimIndent()
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry("stockfish/stockfish.exe"))
            zip.write(engineScript.toByteArray())
            zip.closeEntry()
        }
        return archive
    }
}
