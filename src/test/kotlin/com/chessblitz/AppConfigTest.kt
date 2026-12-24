package com.chessblitz

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppConfigTest {
    @Test
    fun `defaults to sampling archive strata across the year`() {
        val directory = Files.createTempDirectory("chessblitz-config")

        val config = AppConfig.load(
            directory.resolve(".env"),
            emptyMap(),
        )

        assertEquals(12, config.archivesToImport)
    }

    @Test
    fun `reads env file and lets process environment override it`() {
        val directory = Files.createTempDirectory("chessblitz-config")
        val envFile = directory.resolve(".env")
        Files.writeString(
            envFile,
            """
                # comment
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
        assertEquals(2, config.archivesToImport)
        assertEquals(41L, config.samplingSeed)
        assertEquals(33, config.puzzleTargetCount)
        assertEquals(directory, config.dataDirectory)
        assertNull(config.firebaseDatabaseUrl)
    }
}
