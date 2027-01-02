package com.chessblitz

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppConfigTest {
    @Test
    fun `defaults to all available archives`() {
        val directory = Files.createTempDirectory("chessblitz-config")

        val config = AppConfig.load(
            directory.resolve(".env"),
            emptyMap(),
        )

        assertNull(config.archivesToImport)
        assertEquals(90L, config.stockfishTimeoutSeconds)
    }

    @Test
    fun `reads env file and lets process environment override it`() {
        val directory = Files.createTempDirectory("chessblitz-config")
        val envFile = directory.resolve(".env")
        Files.writeString(
            envFile,
            """
                # comment
                STOCKFISH_TIMEOUT_SECONDS=120
                STOCKFISH_PATH='/custom/stockfish'
                ARCHIVES_TO_IMPORT=2
                GAME_SAMPLE_SEED=41
                PUZZLE_TARGET_COUNT=33
            """.trimIndent(),
        )

        val config = AppConfig.load(
            envFile,
            mapOf("APP_DATA_DIR" to directory.toString()),
        )

        assertEquals("/custom/stockfish", config.stockfishPath)
        assertEquals(120L, config.stockfishTimeoutSeconds)
        assertEquals(180L, AppConfig.load(envFile, mapOf("STOCKFISH_TIMEOUT_SECONDS" to "180")).stockfishTimeoutSeconds)
        kotlin.test.assertFails { AppConfig.load(envFile, mapOf("STOCKFISH_TIMEOUT_SECONDS" to "0")) }
        assertEquals(2, config.archivesToImport)
        assertEquals(41L, config.samplingSeed)
        assertEquals(33, config.puzzleTargetCount)
        assertEquals(directory, config.dataDirectory)
        assertNull(config.firebaseDatabaseUrl)
        assertNull(AppConfig.load(envFile, mapOf("ARCHIVES_TO_IMPORT" to "all")).archivesToImport)
        assertEquals(150, AppConfig.load(envFile, mapOf("ARCHIVES_TO_IMPORT" to "150")).archivesToImport)
    }
}
