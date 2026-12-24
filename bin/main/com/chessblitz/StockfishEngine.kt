package com.chessblitz

import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

interface AnalysisEngine {
    fun analyze(fen: String, depth: Int = 10): EngineResult
}

class StockfishEngine(configuredPath: String? = null) : AnalysisEngine, AutoCloseable {
    @Volatile
    private var configuredPath: String? = configuredPath
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val output = LinkedBlockingQueue<String>()

    fun configureExecutablePath(path: String) {
        val executable = Path.of(path).toAbsolutePath().normalize()
        require(Files.isRegularFile(executable) && Files.isExecutable(executable)) {
            "STOCKFISH_PATH does not point to an executable file: $executable"
        }
        configuredPath = executable.toString()
    }

    @Synchronized
    override fun analyze(fen: String, depth: Int): EngineResult {
        ensureStarted()
        output.clear()
        send("position fen $fen")
        send("go depth ${depth.coerceIn(1, 24)}")

        var mateIn: Int? = null
        var centipawns: Int? = null
        var pv: List<String> = emptyList()
        val deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos()
        while (System.nanoTime() < deadline) {
            val line = output.poll(250, TimeUnit.MILLISECONDS) ?: continue
            if (line.startsWith("info ")) {
                val tokens = line.split(Regex("\\s+"))
                val scoreIndex = tokens.indexOf("score")
                if (scoreIndex >= 0 && scoreIndex + 2 < tokens.size) {
                    when (tokens[scoreIndex + 1]) {
                        "mate" -> mateIn = tokens[scoreIndex + 2].toIntOrNull()
                        "cp" -> centipawns = tokens[scoreIndex + 2].toIntOrNull()
                    }
                    val pvIndex = tokens.indexOf("pv")
                    if (pvIndex >= 0 && pvIndex < tokens.lastIndex) pv = tokens.drop(pvIndex + 1)
                }
            }
            if (line.startsWith("bestmove ")) {
                val bestMove = line.split(Regex("\\s+")).getOrNull(1)
                    ?.takeIf { it != "(none)" }
                    ?: throw IllegalStateException("Stockfish found no legal move for this position.")
                return EngineResult(bestMove, mateIn, centipawns, pv)
            }
        }
        throw IllegalStateException("Stockfish analysis timed out after 45 seconds.")
    }

    @Synchronized
    override fun close() {
        process?.let {
            runCatching { send("quit") }
            it.destroy()
            if (!it.waitFor(2, TimeUnit.SECONDS)) it.destroyForcibly()
        }
        process = null
        writer = null
        output.clear()
    }

    private fun ensureStarted() {
        if (process?.isAlive == true) return
        val executable = resolveExecutable()
        val launched = try {
            ProcessBuilder(processCommand(executable))
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            throw IllegalStateException("Could not start Stockfish at '$executable': ${e.message}", e)
        }
        process = launched
        writer = BufferedWriter(OutputStreamWriter(launched.outputStream))
        Thread({
            launched.inputStream.bufferedReader().useLines { lines -> lines.forEach(output::offer) }
        }, "stockfish-output").apply {
            isDaemon = true
            start()
        }
        send("uci")
        await("uciok", 10)
        send("setoption name Threads value 1")
        send("setoption name Hash value 32")
        send("isready")
        await("readyok", 10)
    }

    private fun resolveExecutable(): Path {
        if (!configuredPath.isNullOrBlank()) {
            val configured = Path.of(configuredPath).toAbsolutePath().normalize()
            if (!Files.isRegularFile(configured) || !Files.isExecutable(configured)) {
                throw IllegalStateException("STOCKFISH_PATH does not point to an executable file: $configured")
            }
            return configured
        }
        val path = System.getenv("PATH").orEmpty().split(System.getenv("PATH_SEPARATOR") ?: java.io.File.pathSeparator)
        val executable = path.asSequence()
            .map { Path.of(it).resolve("stockfish") }
            .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
        return executable ?: throw IllegalStateException(
            "Stockfish is not configured. Install Stockfish and set STOCKFISH_PATH in .env.",
        )
    }

    private fun processCommand(executable: Path): List<String> {
        val nice = Path.of("/usr/bin/nice")
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        return if (!isWindows && Files.isExecutable(nice)) {
            listOf(nice.toString(), "-n", "10", executable.toString())
        } else {
            listOf(executable.toString())
        }
    }

    private fun send(command: String) {
        val outputWriter = writer ?: throw IllegalStateException("Stockfish process is not running.")
        outputWriter.write(command)
        outputWriter.newLine()
        outputWriter.flush()
    }

    private fun await(expected: String, seconds: Long) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            val line = output.poll(250, TimeUnit.MILLISECONDS)
            if (line == expected) return
            if (process?.isAlive != true) throw IllegalStateException("Stockfish exited during initialization.")
        }
        throw IllegalStateException("Stockfish did not respond with $expected.")
    }
}
