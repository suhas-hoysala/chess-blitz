package com.chessblitz

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutionException

/** Best-effort, persistent diagnostics. Never let a logging failure stop an import. */
internal class AnalysisDiagnostics(dataDirectory: Path, filename: String, private val maxBytes: Long = 5 * 1024 * 1024L) {
    val file: Path = dataDirectory.resolve("logs").resolve(filename).toAbsolutePath().normalize()
    @Volatile var lastFailure: String? = null
        private set
    @Volatile var writeFailure: String? = null
        private set

    @Synchronized
    fun info(message: String): String = append("INFO", message)

    @Synchronized
    fun error(context: String, error: Throwable): String {
        val report = "$context\n${describe(error)}"
        return append("ERROR", report).also { lastFailure = it }
    }

    private fun append(level: String, message: String): String {
        val line = "[${OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)}] [$level] ${redact(message)}"
        try {
            Files.createDirectories(file.parent)
            if (Files.exists(file) && Files.size(file) + line.toByteArray(Charsets.UTF_8).size + 1 > maxBytes) {
                Files.move(file, file.resolveSibling("${file.fileName}.1"), StandardCopyOption.REPLACE_EXISTING)
            }
            Files.writeString(file, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            writeFailure = null
        } catch (e: Exception) {
            // Keep diagnostics available in the UI/terminal even on a read-only data directory.
            writeFailure = "Could not write log file $file: ${redact(e.message.orEmpty())}"
        }
        return line
    }

    companion object {
        // Credentials may appear in exception messages from HTTP/JDBC libraries.
        // Keep URLs usable for diagnosis but never retain userinfo or query values.
        private val urlCredentials = Regex("(?i)((?:jdbc:)?(?:postgres(?:ql)?|https?)://)[^\\s/@]+(?:@)")
        private val urlQuery = Regex("(?i)((?:jdbc:)?(?:postgres(?:ql)?|https?)://[^\\s?]+)\\?[^\\s]+")
        private val namedSecret = Regex("(?i)\\b(password|passwd|postgres_password|token|auth_token|firebase_auth_token|api_key|authorization)(\\s*[:=]\\s*)(?:Bearer\\s+)?(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)")
        fun redact(message: String): String = message
            .replace(urlCredentials) { "${it.groupValues[1]}[REDACTED]@" }
            .replace(urlQuery) { "${it.groupValues[1]}?[REDACTED]" }
            .replace(namedSecret) { "${it.groupValues[1]}${it.groupValues[2]}[REDACTED]" }

        /** SwingWorker wraps the exception that actually matters in ExecutionException. */
        fun unwrap(error: Throwable): Throwable {
            var current = error
            while (current is ExecutionException && current.cause != null) current = current.cause!!
            return current
        }

        fun describe(error: Throwable): String = StringWriter().also { writer ->
            unwrap(error).printStackTrace(PrintWriter(writer))
        }.toString().trimEnd()
    }
}

/** Keep successful non-engine checks even when a position cannot be searched. */
internal fun analyzeWithRecovery(
    game: ChessGame,
    player: String,
    conditions: Set<PuzzleCondition>,
    analyze: (ChessGame, String, Set<PuzzleCondition>) -> GameAnalysisResult,
    onFailure: (String, Throwable) -> Unit,
): GameAnalysisResult = try {
    analyze(game, player, conditions)
} catch (e: StockfishSearchException) {
    val tactical = conditions.intersect(PuzzleCondition.tactical)
    onFailure(
        "Stockfish could not finish game ${game.id} (${game.white} vs ${game.black}). " +
            "Engine-dependent conditions remain pending; continuing with other conditions and games.",
        e,
    )
    if (tactical.isEmpty()) GameAnalysisResult(game, player, emptyList(), emptyList())
    else analyze(game, player, tactical)
}
