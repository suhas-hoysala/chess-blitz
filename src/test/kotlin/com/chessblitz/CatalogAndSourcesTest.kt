package com.chessblitz

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertFailsWith

class CatalogAndSourcesTest {
    @Test fun `optional tags are normalised deduplicated and validated`() {
        assertEquals(listOf("alice", "bob-2"), PuzzleSources.parse("@Alice, bob-2 ALICE"))
        assertEquals(emptyList(), PuzzleSources.parse(" , "))
        assertFailsWith<IllegalArgumentException> { PuzzleSources.parse("alice.com") }
        assertEquals("alice", PuzzleSources.playerFor(game(), listOf("alice")))
    }

    @Test fun `found mate is verified and provides original player context`() {
        val analysis = analysis()
        val puzzle = analysis.puzzles.single()
        assertEquals(PuzzleKind.FOUND_MATE, puzzle.kind)
        assertTrue(puzzle.isVerifiedMatePuzzle())
        assertEquals("h5f7", puzzle.originalMove)
        assertTrue(PuzzleSources.taggedContext(puzzle, null, listOf("ALICE"))!!.contains("alice found the forced mate"))
        assertTrue(PuzzleSources.taggedContext(puzzle, null, listOf("bob"))!!.contains("defending side"))
        assertNull(PuzzleSources.taggedContext(puzzle, null, emptyList()))
        val other = puzzle.copy(id = "other", whitePlayer = "carol", blackPlayer = "dave")
        assertEquals(listOf(puzzle, other), PuzzleSources.prioritise(listOf(other, puzzle), listOf("alice"), emptyList()))
        val round = PuzzleRoundSession(20)
        round.start(listOf(puzzle))
        assertEquals(RoundStatus.SOLVED, round.submitMove(puzzle.solutionUci).status)
    }

    @Test fun `local catalog round trip includes player metadata`() {
        val repo = GameAnalysisRepository(Files.createTempDirectory("catalog-test"))
        val result = analysis()
        repo.save(result)
        repo.save(result)
        assertEquals(result.puzzles, repo.loadPuzzles())
        assertEquals(result.puzzles, repo.loadPuzzles(1, listOf("Alice")))
        assertTrue(repo.containsGame(result.game.id))
        kotlin.test.assertFalse(result.game.id in repo.loadAnalyzedGameIds()) // Single-player scan is not complete.
    }

    @Test fun `postgres configuration blocks accidental remote writes`() {
        val values = mapOf("POSTGRES_URL" to "postgres://u:p@example.com:5432/db?sslmode=require")
        assertFailsWith<IllegalArgumentException> { PostgresConfig.from(values) }
        assertTrue(PostgresConfig.from(values + ("APP_ENV" to "production")) != null)
        assertFailsWith<IllegalArgumentException> {
            PostgresConfig.from(mapOf("POSTGRES_URL" to "postgres://u:p@example.com/db?sslmode=disable", "APP_ENV" to "production"))
        }
        assertTrue(PostgresConfig.from(mapOf("POSTGRES_URL" to "postgres://u:p@127.0.0.1/db")) != null)
        assertNull(PostgresConfig.from(emptyMap()))
    }

    @Test fun `postgres catalog roundtrip when a disposable local database is configured`() {
        val url = System.getenv("CHESSBLITZ_TEST_POSTGRES_URL")
        assumeTrue(!url.isNullOrBlank(), "Set CHESSBLITZ_TEST_POSTGRES_URL for the optional PostgreSQL integration test")
        val pg = PostgresConfig.from(mapOf("POSTGRES_URL" to url!!))!!
        val repo = GameAnalysisRepository(Files.createTempDirectory("pg-catalog-test"), pg)
        val result = analysis()
        try {
            repo.save(result)
            repo.save(result)
            assertEquals(result.puzzles.single(), repo.loadPuzzles(preferredUsernames = listOf("Alice")).single { it.gameId == result.game.id })
            assertTrue(repo.containsGame(result.game.id))
        kotlin.test.assertFalse(result.game.id in repo.loadAnalyzedGameIds()) // Single-player scan is not complete.
            assertEquals(1, repo.countPuzzles(result.game.id))
        } finally {
            pg.connect().use { connection ->
                connection.prepareStatement("DELETE FROM chessblitz.source_games WHERE game_id = ?").use {
                    it.setString(1, result.game.id)
                    it.executeUpdate()
                }
            }
        }
    }

    @Test fun `all classic images are bundled and high resolution`() {
        for (piece in "KQRBNPkqrbnp") {
            assertEquals(256, PieceArt.image(piece)!!.width)
            assertEquals(256, PieceArt.image(piece)!!.height)
        }
    }

    private fun game(): ChessGame = ChessGame(
        UUID.randomUUID().toString(), "https://www.chess.com/game/test",
        "1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0",
        1700000000, "alice", "bob", "win", "checkmated", "blitz"
    )

    private fun analysis(): GameAnalysisResult {
        val game = game()
        val targetFen = PgnPositions.positions(game.pgn).last().fen
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult =
                if (fen == targetFen) EngineResult("h5f7", mateIn = 1, principalVariation = listOf("h5f7"))
                else EngineResult("e2e4", centipawns = 0)
        }
        return PuzzleAnalyzer(engine, includeFoundMates = true).analyzeGameDetailed(game, "alice")
    }
}
