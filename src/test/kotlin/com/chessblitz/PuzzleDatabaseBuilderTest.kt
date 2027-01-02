package com.chessblitz

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFails

class PuzzleDatabaseBuilderTest {
    @TempDir lateinit var directory: Path

    @Test fun `options accept a total larger than the round size and normalize usernames`() {
        assertEquals(PuzzleBuildOptions(20), PuzzleBuildOptions.parse(emptyArray(), 20))
        assertEquals(
            PuzzleBuildOptions(500, listOf("alice", "bob"), 5),
            PuzzleBuildOptions.parse(arrayOf("--target", "500", "--usernames", "@Alice,bob", "--samples", "5"), 20),
        )
        assertFails { PuzzleBuildOptions.parse(arrayOf("--target", "0"), 20) }
        assertFails { PuzzleBuildOptions.parse(arrayOf("--samples", "0"), 20) }
        assertFails { PuzzleBuildOptions.parse(arrayOf("--usernames", ""), 20) }
        assertFails { PuzzleBuildOptions.parse(arrayOf("--bogus", "1"), 20) }
    }

    @Test fun `build scans both players persists puzzles and resumes without importing already analyzed games`() {
        val repo = GameAnalysisRepository(directory)
        val game = game("first")
        val builder = PuzzleDatabaseBuilder(
            repo,
            fetchGames = { _, _ -> error("Already have enough cached games") },
            analyzeGame = ::analyze,
        )
        val first = builder.build(PuzzleBuildOptions(1), listOf("alice"), listOf(game), 42)
        assertTrue(first.complete)
        assertEquals(1, first.analyzed)
        assertEquals(PgnPositions.positions(game.pgn).size, repo.countPositions(game.id))
        assertEquals(1, repo.countVerifiedPuzzles())
        assertEquals(PuzzleKind.FOUND_MATE, repo.loadPuzzles().single().kind)

        val resumed = builder.build(PuzzleBuildOptions(1), listOf("alice"), emptyList(), 42)
        assertTrue(resumed.complete)
        assertEquals(0, resumed.analyzed)

        val next = game("second")
        val calls = mutableListOf<Pair<String, Long>>()
        val secondBuilder = PuzzleDatabaseBuilder(
            repo,
            fetchGames = { source, seed -> calls.add(source to seed); listOf(game, next, next) },
            analyzeGame = { sourceGame, user ->
                assertEquals(next.id, sourceGame.id)
                analyze(sourceGame, user)
            },
        )
        val second = secondBuilder.build(PuzzleBuildOptions(2), listOf("alice"), listOf(game), 42)
        assertTrue(second.complete)
        assertEquals(1, second.analyzed)
        assertEquals(listOf("alice" to 42L), calls)
        assertEquals(2, repo.countVerifiedPuzzles())
    }

    @Test fun `unreachable target retains committed games and attempts another source`() {
        val repo = GameAnalysisRepository(directory)
        val game = game("only")
        val calls = mutableListOf<Pair<String, Long>>()
        val builder = PuzzleDatabaseBuilder(
            repo,
            fetchGames = { user, seed ->
                calls.add(user to seed)
                if (user == "unavailable") error("archive unavailable") else listOf(game)
            },
            analyzeGame = ::analyze,
        )
        val result = builder.build(PuzzleBuildOptions(2, samples = 2), listOf("unavailable", "alice"), emptyList(), 7)
        assertFalse(result.complete)
        assertEquals(1, result.analyzed)
        assertEquals(listOf("unavailable" to 7L, "alice" to 7L, "unavailable" to 8L, "alice" to 8L), calls)
        assertEquals(1, GameAnalysisRepository(directory).countVerifiedPuzzles())
    }

    @Test fun `loading cached games for the task does not rewrite legacy JSON`() {
        val path = directory.resolve("chessblitz.json")
        val json = """{"puzzleRulesVersion": 1, "oldField": true, "preferredUsernames": ["alice"]}"""
        Files.writeString(path, json)
        assertEquals(listOf("alice"), LocalStore(directory).load(readOnly = true).preferredUsernames)
        assertEquals(json, Files.readString(path))
        assertEquals(1L, Files.list(directory).use { it.count() })
    }

    private fun game(id: String) = ChessGame(
        id, "https://www.chess.com/game/$id",
        "1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0",
        1700000000, "alice", "bob", "win", "checkmated", "blitz",
    )

    private fun analyze(game: ChessGame, username: String): GameAnalysisResult {
        val targetFen = PgnPositions.positions(game.pgn).last().fen
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult =
                if (fen == targetFen) EngineResult("h5f7", mateIn = 1, principalVariation = listOf("h5f7"))
                else EngineResult("e2e4", centipawns = 0)
        }
        return PuzzleAnalyzer(engine, includeFoundMates = true).analyzeBothPlayers(game, username)
    }
}
