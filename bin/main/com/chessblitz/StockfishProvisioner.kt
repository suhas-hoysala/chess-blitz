package com.chessblitz

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class StockfishAsset(val name: String, val url: String, val sha256: String, val size: Long)
data class StockfishRelease(val tag: String, val assets: List<StockfishAsset>)

interface StockfishReleaseProvider {
    fun latestRelease(): StockfishRelease
    fun download(asset: StockfishAsset, destination: Path)
}

class GitHubStockfishReleaseProvider(
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build(),
    private val mapper: ObjectMapper = ObjectMapper(),
) : StockfishReleaseProvider {
    override fun latestRelease(): StockfishRelease {
        val body = get("https://api.github.com/repos/official-stockfish/Stockfish/releases/latest")
        val release = mapper.readTree(body)
        val tag = release.path("tag_name").asText()
        require(tag.matches(Regex("[A-Za-z0-9._-]{1,80}"))) { "Stockfish release API returned an invalid release tag." }
        val assets = release.path("assets").mapNotNull { item ->
            val name = item.path("name").asText()
            val url = item.path("browser_download_url").asText()
            val digest = item.path("digest").asText()
            val size = item.path("size").asLong()
            if (name.isBlank() || url.isBlank() || size <= 0) return@mapNotNull null
            val sha256 = digest.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
                ?.takeIf { it.matches(Regex("[a-fA-F0-9]{64}")) }
                ?: return@mapNotNull null
            StockfishAsset(name, url, sha256, size)
        }
        return StockfishRelease(tag, assets)
    }

    override fun download(asset: StockfishAsset, destination: Path) {
        val uri = URI.create(asset.url)
        require(uri.scheme == "https" && uri.host == "github.com" &&
            uri.path.startsWith("/official-stockfish/Stockfish/releases/download/")) {
            "Refusing Stockfish download URL outside the official GitHub release repository."
        }
        require(asset.size in 1..MAX_DOWNLOAD_BYTES) { "Stockfish archive size is outside the allowed limit." }
        val request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofMinutes(5))
            .header("Accept", "application/octet-stream")
            .header("User-Agent", "ChessBlitz/0.1 Stockfish installer")
            .GET()
            .build()
        val temporary = destination.resolveSibling("${destination.fileName}.download")
        try {
            val response = http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            response.body().use { input ->
                if (response.statusCode() !in 200..299) {
                    throw IllegalStateException("Stockfish download failed (${response.statusCode()}).")
                }
                val finalHost = response.uri().host.orEmpty()
                require(response.uri().scheme == "https" &&
                    (finalHost == "github.com" || finalHost.endsWith(".githubusercontent.com"))) {
                    "Stockfish download redirected outside GitHub's release CDN."
                }
                Files.newOutputStream(temporary).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= MAX_DOWNLOAD_BYTES && size <= asset.size) {
                            "Stockfish archive exceeded its published size."
                        }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(size == asset.size) { "Stockfish archive size mismatch (expected ${asset.size}, received $size)." }
            val actualDigest = digest.digest().joinToString("") { "%02x".format(it) }
            require(actualDigest.equals(asset.sha256, ignoreCase = true)) { "Stockfish archive SHA-256 verification failed." }
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun get(url: String): String {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "ChessBlitz/0.1 Stockfish installer")
            .GET()
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("Could not query the official Stockfish release API (${response.statusCode()}).")
        }
        return response.body()
    }

    private companion object {
        const val MAX_DOWNLOAD_BYTES = 250L * 1024 * 1024
    }
}

class StockfishProvisioner(
    private val releases: StockfishReleaseProvider = GitHubStockfishReleaseProvider(),
    private val osName: String = System.getProperty("os.name"),
    private val architecture: String = System.getProperty("os.arch"),
) {
    fun ensureAvailable(
        configuredPath: String?,
        dataDirectory: Path,
        envFile: Path = Path.of(".env"),
        onProgress: (String) -> Unit = {},
    ): Path {
        onProgress("Checking configured Stockfish path…")
        if (!configuredPath.isNullOrBlank()) return validateExecutable(Path.of(configuredPath))
        findOnPath()?.let { found ->
            if (isUciEngine(found)) {
                writeStockfishPath(envFile, found)
                return found
            }
        }

        findCachedEngine(dataDirectory.resolve("engines"))?.let { cached ->
            writeStockfishPath(envFile, cached)
            return cached
        }

        onProgress("Checking the official Stockfish release API…")
        val release = releases.latestRelease()
        val assetName = assetNameFor(osName, architecture)
        val asset = release.assets.firstOrNull { it.name == assetName }
            ?: throw IllegalStateException("Stockfish release ${release.tag} has no supported asset named $assetName.")
        val safeTag = release.tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val installDirectory = dataDirectory.resolve("engines").resolve("stockfish-$safeTag")
        val alreadyInstalled = findEngine(installDirectory)
        if (alreadyInstalled != null && isUciEngine(alreadyInstalled)) {
            writeStockfishPath(envFile, alreadyInstalled)
            return alreadyInstalled
        }

        val enginesDirectory = dataDirectory.resolve("engines")
        Files.createDirectories(enginesDirectory)
        val staging = Files.createTempDirectory(enginesDirectory, ".stockfish-install-")
        try {
            val archive = staging.resolve(asset.name)
            onProgress("Downloading ${asset.name} (${asset.size / 1_000_000} MB); this first-run setup may take a few minutes…")
            releases.download(asset, archive)
            val payload = staging.resolve("payload")
            Files.createDirectories(payload)
            onProgress("Verifying and extracting the Stockfish release…")
            extractArchive(archive, payload)
            val executable = findEngine(payload)
                ?: throw IllegalStateException("Official Stockfish archive contained no recognizable engine executable.")
            executable.toFile().setExecutable(true, true)
            if (!isUciEngine(executable)) {
                throw IllegalStateException("Downloaded executable did not respond as a Stockfish UCI engine.")
            }

            onProgress("Installing Stockfish and updating STOCKFISH_PATH in .env…")
            if (Files.exists(installDirectory)) deleteTree(installDirectory)
            try {
                Files.move(payload, installDirectory, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(payload, installDirectory)
            }
            val installed = installDirectory.resolve(payload.relativize(executable))
            writeStockfishPath(envFile, installed)
            return installed
        } finally {
            deleteTree(staging)
        }
    }

    fun assetNameFor(osName: String, architecture: String): String {
        val os = osName.lowercase()
        val arch = architecture.lowercase()
        return when {
            os.contains("mac") || os.contains("darwin") ->
                "stockfish-macos-universal.tar.gz"
            os.contains("linux") && arch in setOf("aarch64", "arm64") ->
                "stockfish-linux-arm64-universal.tar.gz"
            os.contains("linux") && arch in setOf("x86_64", "amd64") ->
                "stockfish-linux-x86-64-universal.tar.gz"
            (os.contains("windows") || os.startsWith("win")) && arch in setOf("x86_64", "amd64") ->
                "stockfish-windows-x86-64-universal.zip"
            (os.contains("windows") || os.startsWith("win")) && arch in setOf("aarch64", "arm64") ->
                "stockfish-windows-arm64-universal.zip"
            else -> throw IllegalStateException("Automatic Stockfish installation is unsupported for $osName/$architecture.")
        }
    }

    private fun validateExecutable(path: Path): Path {
        val executable = path.toAbsolutePath().normalize()
        require(Files.isRegularFile(executable) && Files.isExecutable(executable)) {
            "STOCKFISH_PATH does not point to an executable file: $executable"
        }
        return executable
    }

    private fun findOnPath(): Path? {
        val executableName = if (osName.lowercase().contains("win")) "stockfish.exe" else "stockfish"
        return System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator)
            .asSequence()
            .filter(String::isNotBlank)
            .map { Path.of(it).resolve(executableName) }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
            ?.toAbsolutePath()
            ?.normalize()
    }

    private fun findEngine(root: Path): Path? {
        if (!Files.isDirectory(root)) return null
        return Files.walk(root).use { paths ->
            paths.filter(Files::isRegularFile)
                .filter { path ->
                    val name = path.fileName.toString().lowercase()
                    name.startsWith("stockfish") &&
                        !name.endsWith(".nnue") &&
                        !name.endsWith(".txt") &&
                        (!osName.lowercase().contains("win") || name.endsWith(".exe"))
                }
                .sorted()
                .findFirst()
                .orElse(null)
        }
    }

    private fun findCachedEngine(root: Path): Path? {
        if (!Files.isDirectory(root)) return null
        val candidates = Files.list(root).use { paths ->
            paths.filter(Files::isDirectory)
                .sorted(compareByDescending<Path> { Files.getLastModifiedTime(it).toMillis() })
                .toList()
        }
        return candidates.asSequence()
            .mapNotNull(::findEngine)
            .firstOrNull(::isUciEngine)
    }

    private fun isUciEngine(path: Path): Boolean {
        val process = try {
            ProcessBuilder(path.toString()).redirectErrorStream(true).start()
        } catch (_: Exception) {
            return false
        }
        val lines = LinkedBlockingQueue<String>()
        Thread({
            process.inputStream.bufferedReader().useLines { it.forEach(lines::offer) }
        }, "stockfish-probe").apply { isDaemon = true; start() }
        return try {
            process.outputStream.bufferedWriter().use { writer ->
                writer.write("uci\n")
                writer.flush()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                var ready = false
                while (System.nanoTime() < deadline) {
                    if (lines.poll(250, TimeUnit.MILLISECONDS) == "uciok") {
                        ready = true
                        break
                    }
                    if (!process.isAlive) break
                }
                writer.write("quit\n")
                writer.flush()
                ready
            }
        } catch (_: Exception) {
            false
        } finally {
            process.destroy()
            if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    private fun extractArchive(archive: Path, destination: Path) {
        when {
            archive.fileName.toString().endsWith(".zip") -> extractZip(archive, destination)
            archive.fileName.toString().endsWith(".tar.gz") -> extractTarGz(archive, destination)
            else -> throw IllegalStateException("Unsupported official Stockfish archive format.")
        }
    }

    private fun extractZip(archive: Path, destination: Path) {
        var totalBytes = 0L
        ZipInputStream(BufferedInputStream(Files.newInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = safeTarget(destination, entry.name)
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { output ->
                        totalBytes += copyBounded(zip, output, MAX_UNPACKED_BYTES - totalBytes)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun extractTarGz(archive: Path, destination: Path) {
        var totalBytes = 0L
        GZIPInputStream(BufferedInputStream(Files.newInputStream(archive))).use { input ->
            val header = ByteArray(TAR_BLOCK_SIZE)
            while (readBlock(input, header)) {
                if (header.all { it == 0.toByte() }) break
                val name = tarString(header, 0, 100)
                val prefix = tarString(header, 345, 155)
                val pathName = if (prefix.isBlank()) name else "$prefix/$name"
                val size = tarOctal(header, 124, 12)
                require(size >= 0 && size <= MAX_UNPACKED_BYTES - totalBytes) {
                    "Stockfish archive has an invalid or oversized entry."
                }
                val type = header[156].toInt().toChar()
                val target = safeTarget(destination, pathName)
                when (type) {
                    '0', '\u0000' -> {
                        require(size <= MAX_UNPACKED_BYTES - totalBytes) { "Stockfish archive exceeds the extraction limit." }
                        Files.createDirectories(target.parent)
                        Files.newOutputStream(target).use { output ->
                            copyExactly(input, output, size)
                        }
                        totalBytes += size
                    }
                    '5' -> Files.createDirectories(target)
                    else -> {
                        require(type != '2' && type != '1') { "Stockfish archive contains an unsupported link entry." }
                        skipExactly(input, size)
                    }
                }
                val padding = (TAR_BLOCK_SIZE - (size % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE
                if (padding > 0) skipExactly(input, padding)
            }
        }
    }

    private fun safeTarget(root: Path, entryName: String): Path {
        require(entryName.isNotBlank() && !entryName.startsWith('/') && !entryName.startsWith('\\')) {
            "Stockfish archive contains an unsafe path."
        }
        val normalizedRoot = root.toAbsolutePath().normalize()
        val target = normalizedRoot.resolve(entryName.replace('\\', '/')).normalize()
        require(target.startsWith(normalizedRoot)) { "Stockfish archive contains a path traversal entry." }
        return target
    }

    private fun copyBounded(input: InputStream, output: java.io.OutputStream, remaining: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= remaining) { "Stockfish archive exceeds the extraction limit." }
            output.write(buffer, 0, count)
        }
        return total
    }

    private fun copyExactly(input: InputStream, output: java.io.OutputStream, size: Long) {
        var remaining = size
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) throw IllegalStateException("Stockfish archive ended unexpectedly.")
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun skipExactly(input: InputStream, size: Long) {
        var remaining = size
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) remaining -= skipped
            else {
                if (input.read() < 0) throw IllegalStateException("Stockfish archive ended unexpectedly.")
                remaining--
            }
        }
    }

    private fun readBlock(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) {
                if (offset == 0) return false
                throw IllegalStateException("Stockfish tar archive ended unexpectedly.")
            }
            offset += count
        }
        return true
    }

    private fun tarString(bytes: ByteArray, offset: Int, length: Int): String =
        bytes.copyOfRange(offset, offset + length).takeWhile { it != 0.toByte() }
            .toByteArray().toString(StandardCharsets.UTF_8)

    private fun tarOctal(bytes: ByteArray, offset: Int, length: Int): Long {
        val text = tarString(bytes, offset, length).trim().trim('\u0000')
        return text.ifBlank { "0" }.toLongOrNull(8)
            ?: throw IllegalStateException("Stockfish archive has an invalid tar entry size.")
    }

    private fun writeStockfishPath(envFile: Path, executable: Path) {
        val absolutePath = executable.toAbsolutePath().normalize().toString()
        val existing = if (Files.exists(envFile)) Files.readString(envFile) else ""
        val lines = existing.lines().toMutableList()
        val value = "STOCKFISH_PATH=\"${absolutePath.replace("\\", "/").replace("\"", "\\\"")}\""
        val matching = lines.indices.filter { lines[it].trimStart().startsWith("STOCKFISH_PATH=") }
        if (matching.isNotEmpty()) {
            lines[matching.first()] = value
            matching.drop(1).asReversed().forEach(lines::removeAt)
        } else {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += ""
            lines += value
        }
        Files.createDirectories(envFile.toAbsolutePath().parent)
        val temporary = envFile.resolveSibling("${envFile.fileName}.tmp")
        Files.writeString(temporary, lines.joinToString("\n").trimEnd() + "\n")
        try {
            Files.move(temporary, envFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, envFile, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    private companion object {
        const val TAR_BLOCK_SIZE = 512
        const val MAX_UNPACKED_BYTES = 500L * 1024 * 1024
    }
}
