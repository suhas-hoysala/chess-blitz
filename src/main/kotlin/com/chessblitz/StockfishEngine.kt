package com.chessblitz

import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

interface AnalysisEngine {
    fun analyze(fen: String, depth: Int = 10): EngineResult
}

/** A search failed even after restarting the process. The game must remain pending. */
class StockfishSearchException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

class StockfishEngine(
    configuredPath: String? = null,
    private val searchTimeout: Duration = Duration.ofSeconds(90),
    private val onDiagnostic: (String) -> Unit = {},
) : AnalysisEngine, AutoCloseable {
    init {
        require(!searchTimeout.isZero && !searchTimeout.isNegative) { "Stockfish timeout must be positive." }
    }

    @Volatile
    private var configuredPath: String? = configuredPath
    private var session: Session? = null

    // Every process owns its queue and reader. A dying process can never deliver a
    // late bestmove into the newly started engine's search.
    private sealed interface Event {
        data class Line(val text: String) : Event
        data class End(val reason: String) : Event
    }

    private class Session(val process: Process) {
        val writer = BufferedWriter(OutputStreamWriter(process.outputStream))
        val output = LinkedBlockingQueue<Event>()
        val recent = ArrayDeque<String>()

        fun record(line: String) {
            recent.addLast(line.take(1000))
            while (recent.size > 12) recent.removeFirst()
        }

        fun tail() = recent.joinToString("\n").ifBlank { "(no engine output)" }

        fun send(command: String) {
            writer.write(command)
            writer.newLine()
            writer.flush()
        }
    }

    fun configureExecutablePath(path: String) {
        val executable = Path.of(path).toAbsolutePath().normalize()
        require(Files.isRegularFile(executable) && Files.isExecutable(executable)) {
            "STOCKFISH_PATH does not point to an executable file: $executable"
        }
        configuredPath = executable.toString()
    }

    @Synchronized
    override fun analyze(fen: String, depth: Int): EngineResult {
        val requestedDepth = depth.coerceIn(1, 24)
        var firstFailure: StockfishSearchException? = null
        repeat(2) { attempt ->
            // Retry at the original requested depth, with a longer budget. Do not
            // quietly substitute a lower-depth result and mark conditions tested.
            val timeout = if (attempt == 0) searchTimeout else searchTimeout.multipliedBy(2)
            val active = ensureStarted() // startup/config errors remain fatal and actionable
            try {
                return search(active, fen, requestedDepth, timeout)
            } catch (e: InterruptedException) {
                discard(active)
                Thread.currentThread().interrupt()
                throw e
            } catch (e: StockfishSearchException) {
                discard(active)
                if (attempt == 0) {
                    firstFailure = e
                    onDiagnostic("Stockfish search failed; engine stopped. Retrying at depth $requestedDepth with a ${timeout.multipliedBy(2).toMillis() / 1000.0}s budget.\n${e.message}")
                } else {
                    e.addSuppressed(firstFailure!!)
                    throw e
                }
            }
        }
        error("Unreachable")
    }

    private fun search(active: Session, fen: String, depth: Int, timeout: Duration): EngineResult {
        active.recent.clear()
        val start = System.nanoTime()
        val deadline = start + timeout.toNanos()
        var mateIn: Int? = null
        var centipawns: Int? = null
        var pv: List<String> = emptyList()
        fun failure(reason: String, cause: Throwable? = null) = StockfishSearchException(
            "Stockfish $reason (depth $depth, budget ${timeout.toMillis() / 1000.0}s).\nFEN: $fen\nRecent UCI output:\n${active.tail()}", cause,
        )
        try {
            active.send("position fen $fen")
            active.send("go depth $depth")
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw failure("analysis timed out")
                when (val event = active.output.poll(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(250)), TimeUnit.NANOSECONDS)) {
                    null -> if (!active.process.isAlive) throw failure("exited during analysis (exit ${active.process.exitValue()})")
                    is Event.End -> throw failure(event.reason)
                    is Event.Line -> {
                        val line = event.text
                        active.record(line)
                        if (line.startsWith("info ")) {
                            val tokens = line.split(Regex("\\s+"))
                            val scoreIndex = tokens.indexOf("score")
                            if (scoreIndex >= 0 && scoreIndex + 2 < tokens.size) {
                                when (tokens[scoreIndex + 1]) {
                                    "mate" -> { mateIn = tokens[scoreIndex + 2].toIntOrNull(); centipawns = null }
                                    "cp" -> { centipawns = tokens[scoreIndex + 2].toIntOrNull(); mateIn = null }
                                }
                                val pvIndex = tokens.indexOf("pv")
                                pv = if (pvIndex >= 0 && pvIndex < tokens.lastIndex) tokens.drop(pvIndex + 1) else emptyList()
                            }
                        }
                        if (line.startsWith("bestmove ")) {
                            val bestMove = line.split(Regex("\\s+")).getOrNull(1)
                                ?.takeIf { it != "(none)" && it != "0000" }
                                ?: throw failure("found no legal move for this position")
                            if (mateIn == null && centipawns == null) throw failure("returned a best move without an evaluation")
                            return EngineResult(bestMove, mateIn, centipawns, pv)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw failure("I/O failed: ${e.message}", e)
        }
    }

    @Synchronized
    override fun close() {
        session?.let(::discard)
    }

    private fun discard(active: Session) {
        if (session === active) session = null
        // Stop even if the engine is wedged, rather than waiting for bestmove or
        // reusing it. Never wait for a blocked stdin write during cleanup.
        active.process.destroy()
        try {
            if (!active.process.waitFor(1, TimeUnit.SECONDS)) {
                active.process.destroyForcibly()
                active.process.waitFor(1, TimeUnit.SECONDS)
            }
        } catch (e: InterruptedException) {
            active.process.destroyForcibly()
            Thread.currentThread().interrupt()
        }
        runCatching { active.writer.close() }
    }

    private fun ensureStarted(): Session {
        session?.takeIf { it.process.isAlive }?.let { return it }
        session?.let(::discard)
        val executable = resolveExecutable()
        val launched = try {
            ProcessBuilder(processCommand(executable)).redirectErrorStream(true).start()
        } catch (e: Exception) {
            throw IllegalStateException("Could not start Stockfish at '$executable': ${e.message}", e)
        }
        val active = Session(launched)
        session = active
        Thread({
            try {
                launched.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { active.output.offer(Event.Line(it)) }
                }
                active.output.offer(Event.End("closed its output (engine exited)"))
            } catch (e: IOException) {
                active.output.offer(Event.End("output reader failed: ${e.message}"))
            }
        }, "stockfish-output").apply { isDaemon = true; start() }
        try {
            active.send("uci")
            await(active, "uciok")
            active.send("setoption name Threads value 1")
            active.send("setoption name Hash value 32")
            active.send("isready")
            await(active, "readyok")
            return active
        } catch (e: InterruptedException) {
            discard(active)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            discard(active)
            throw IllegalStateException("Stockfish initialization failed at '$executable': ${e.message}\nRecent UCI output:\n${active.tail()}", e)
        }
    }

    private fun resolveExecutable(): Path {
        if (!configuredPath.isNullOrBlank()) {
            val configured = Path.of(configuredPath).toAbsolutePath().normalize()
            if (!Files.isRegularFile(configured) || !Files.isExecutable(configured)) {
                throw IllegalStateException("STOCKFISH_PATH does not point to an executable file: $configured")
            }
            return configured
        }
        val executable = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator)
            .asSequence().map { Path.of(it).resolve("stockfish") }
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
        } else listOf(executable.toString())
    }

    private fun await(active: Session, expected: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) error("Stockfish did not respond with $expected.")
            when (val event = active.output.poll(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(250)), TimeUnit.NANOSECONDS)) {
                null -> if (!active.process.isAlive) error("Stockfish exited during initialization (exit ${active.process.exitValue()}).")
                is Event.End -> error(event.reason)
                is Event.Line -> {
                    active.record(event.text)
                    if (event.text == expected) return
                }
            }
        }
    }
}
