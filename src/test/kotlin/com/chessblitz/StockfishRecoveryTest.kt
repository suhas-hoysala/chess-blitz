package com.chessblitz

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class StockfishRecoveryTest {
    @TempDir lateinit var directory: Path

    private fun fake(search: String): Path {
        val executable = directory.resolve("stockfish")
        val script = """
            #!/bin/sh
            countFile="${directory.resolve("launches")}"
            count=0
            if [ -f "${'$'}countFile" ]; then read -r count < "${'$'}countFile"; fi
            count=${'$'}((count + 1))
            echo "${'$'}count" > "${'$'}countFile"
            while IFS= read -r command; do
              case "${'$'}command" in
                uci) echo "uciok";;
                isready) echo "readyok";;
                "go depth "*) SEARCH_COMMAND ;;
                quit) exit 0;;
              esac
            done
        """.trimIndent().replace("SEARCH_COMMAND", search)
        Files.writeString(executable, script)
        check(executable.toFile().setExecutable(true))
        return executable
    }

    private fun launches() = Files.readString(directory.resolve("launches")).trim().toInt()

    @Test fun `timeout kills first engine and retries at same depth without stale output`() {
        val path = fake("""
            if [ "${'$'}count" -eq 1 ]; then
              echo "info depth 7 score mate 2 pv h2h4"
            else
              echo "info depth 12 score cp 17 pv e2e4"
              echo "bestmove e2e4"
            fi
        """.trimIndent())
        val log = mutableListOf<String>()
        StockfishEngine(path.toString(), Duration.ofMillis(350), log::add).use { engine ->
            val result = engine.analyze("test-fen", 12)
            assertEquals("e2e4", result.bestMove)
            assertEquals(17, result.centipawns)
            assertNull(result.mateIn)
            assertEquals(2, launches())
            assertEquals(1, log.size)
            assertContains(log.single(), "depth 12")
            assertContains(log.single(), "test-fen")
            assertContains(log.single(), "info depth 7")
            assertEquals("e2e4", engine.analyze("next-fen", 12).bestMove)
            assertEquals(2, launches())
        }
    }

    @Test fun `two failed attempts leave no searching process for next game`() {
        val path = fake("""
            if [ "${'$'}count" -le 2 ]; then
              echo "info depth 3 score cp 0 pv d2d4"
            else
              echo "info depth 10 score cp 5 pv e2e4"
              echo "bestmove e2e4"
            fi
        """.trimIndent())
        StockfishEngine(path.toString(), Duration.ofMillis(250)).use { engine ->
            val failure = assertFailsWith<StockfishSearchException> { engine.analyze("stalled-fen", 10) }
            assertContains(failure.message.orEmpty(), "timed out")
            assertContains(failure.message.orEmpty(), "stalled-fen")
            assertContains(failure.message.orEmpty(), "info depth 3")
            assertEquals(1, failure.suppressed.size)
            assertEquals(2, launches())
            assertEquals("e2e4", engine.analyze("new-fen", 10).bestMove)
            assertEquals(3, launches())
        }
    }

    @Test fun `process exits are detected and restarted without waiting for search timeout`() {
        val path = fake("""
            if [ "${'$'}count" -eq 1 ]; then
              echo "simulated fatal engine error"
              exit 7
            else
              echo "info depth 10 score mate 2 pv b6a6"
              echo "info depth 10 score cp 50 pv e2e4"
              echo "bestmove e2e4"
            fi
        """.trimIndent())
        val log = mutableListOf<String>()
        StockfishEngine(path.toString(), Duration.ofSeconds(10), log::add).use { engine ->
            val result = engine.analyze("test-fen")
            assertEquals(50, result.centipawns)
            assertNull(result.mateIn)
            assertEquals(listOf("e2e4"), result.principalVariation)
            assertEquals(2, launches())
            assertContains(log.single(), "simulated fatal engine error")
        }
    }

    @Test fun `missing executable fails fast instead of being classified as a per-game timeout`() {
        StockfishEngine(directory.resolve("missing").toString(), Duration.ofMillis(100)).use { engine ->
            val exception = assertFailsWith<IllegalStateException> { engine.analyze("test-fen") }
            assertFalse(exception is StockfishSearchException)
            assertContains(exception.message.orEmpty(), "STOCKFISH_PATH")
        }
    }
}
