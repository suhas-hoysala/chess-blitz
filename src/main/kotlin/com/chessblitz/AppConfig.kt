package com.chessblitz

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

data class AppConfig(
    val stockfishPath: String? = null,
    val dataDirectory: Path = Paths.get(System.getProperty("user.home"), ".chessblitz"),
    val firebaseDatabaseUrl: String? = null,
    val firebaseAuthToken: String? = null,
    val archivesToImport: Int? = null,
    val samplingSeed: Long = 20261129L,
    val puzzleTargetCount: Int = 20,
    val postgres: PostgresConfig? = null,
    val defaultSources: List<String> = PuzzleSources.defaults,
    val puzzleApiUrl: String? = null,
    val stockfishTimeoutSeconds: Long = 90,
) {
    companion object {
        fun load(
            envFile: Path = Paths.get(".env"),
            environment: Map<String, String> = System.getenv(),
        ): AppConfig {
            val fileValues = if (Files.isRegularFile(envFile)) {
                Files.readAllLines(envFile)
                    .mapNotNull(::parseEnvLine)
                    .toMap()
            } else {
                emptyMap()
            }
            val values = fileValues + environment
            fun value(name: String): String? = values[name]?.trim()?.takeIf(String::isNotEmpty)

            // An unset value or "all" scans the complete archive. Positive values are
            // an optional, explicit sampling preference, not a puzzle catalog ceiling.
            val archives = value("ARCHIVES_TO_IMPORT")?.takeUnless { it.equals("all", true) }?.let {
                it.toIntOrNull()?.takeIf { count -> count > 0 }
                    ?: error("ARCHIVES_TO_IMPORT must be all or a positive integer.")
            }
            val seed = value("GAME_SAMPLE_SEED")?.toLongOrNull() ?: 20261129L
            val puzzleTarget = value("PUZZLE_TARGET_COUNT")?.toIntOrNull()?.coerceIn(1, 100) ?: 20
            val timeout = value("STOCKFISH_TIMEOUT_SECONDS")?.let {
                it.toLongOrNull()?.takeIf { seconds -> seconds in 1..600 }
                    ?: error("STOCKFISH_TIMEOUT_SECONDS must be an integer from 1 to 600.")
            } ?: 90L
            return AppConfig(
                stockfishPath = value("STOCKFISH_PATH"),
                stockfishTimeoutSeconds = timeout,
                dataDirectory = value("APP_DATA_DIR")?.let(Paths::get)
                    ?: Paths.get(System.getProperty("user.home"), ".chessblitz"),
                firebaseDatabaseUrl = value("FIREBASE_DATABASE_URL")?.trimEnd('/'),
                firebaseAuthToken = value("FIREBASE_AUTH_TOKEN"),
                archivesToImport = archives,
                samplingSeed = seed,
                puzzleTargetCount = puzzleTarget,
                postgres = PostgresConfig.from(values),
                defaultSources = value("PUZZLE_SOURCE_USERNAMES")?.let(PuzzleSources::parse)?.takeIf { it.isNotEmpty() } ?: PuzzleSources.defaults,
                puzzleApiUrl = value("PUZZLE_API_URL"),
            )
        }

        private fun parseEnvLine(line: String): Pair<String, String>? {
            val clean = line.trim()
            if (clean.isEmpty() || clean.startsWith("#")) return null
            val split = clean.indexOf('=')
            if (split <= 0) return null
            val key = clean.substring(0, split).trim()
            val rawValue = clean.substring(split + 1).trim()
            val value = rawValue.removeSurrounding("\"").removeSurrounding("'")
            return key to value
        }
    }
}
