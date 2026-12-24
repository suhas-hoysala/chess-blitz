package com.chessblitz

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class StockfishEngineTest {
    @Test
    fun `speaks UCI and extracts the best move and mate score`() {
        val executable = Files.createTempFile("fake-stockfish", ".sh")
        Files.writeString(
            executable,
            """
                #!/bin/sh
                while IFS= read -r command; do
                  case "${'$'}command" in
                    uci) echo "uciok" ;;
                    isready) echo "readyok" ;;
                    "setoption name Threads value 1"|"setoption name Hash value 32") ;;
                    "go depth "*) echo "info depth 10 score mate 2 pv b6a6 a8b8 a6b7"; echo "bestmove b6a6" ;;
                    quit) exit 0 ;;
                  esac
                done
            """.trimIndent(),
        )
        check(executable.toFile().setExecutable(true))

        StockfishEngine(executable.toString()).use { engine ->
            val result = engine.analyze("mate-in-two", depth = 10)

            assertEquals("b6a6", result.bestMove)
            assertEquals(2, result.mateIn)
            assertEquals(listOf("b6a6", "a8b8", "a6b7"), result.principalVariation)
        }
    }
}
