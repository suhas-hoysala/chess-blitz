package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PuzzleSearchRunnerTest {
    @Test
    fun `continues through games with no puzzles until target is reached`() {
        val games = (0 until 8).map(::game)
        val analyzed = mutableListOf<String>()
        val result = PuzzleSearchRunner(targetPuzzleCount = 2, samplingSeed = 7L).run(
            games = games,
            username = "alice",
            existingPuzzles = emptyList(),
            alreadyAnalyzedGameIds = emptySet(),
            analyzeGame = { candidate ->
                analyzed += candidate.id
                val puzzles = if (candidate.id.endsWith("eligible")) listOf(puzzle(candidate.id)) else emptyList()
                GameAnalysisResult(candidate, "alice", emptyList(), puzzles)
            },
        )

        assertTrue(result.targetReached)
        assertEquals(2, result.puzzleCount)
        assertEquals(2, result.analyses.sumOf { it.puzzles.size })
        assertEquals(analyzed, result.analyses.map { it.game.id })
        assertTrue(analyzed.size < games.size)
    }

    @Test
    fun `reports exhaustion and continues after one game analysis error`() {
        val games = listOf(game(0), game(1), game(2))
        val result = PuzzleSearchRunner(targetPuzzleCount = 5, samplingSeed = 7L).run(
            games = games,
            username = "alice",
            existingPuzzles = emptyList(),
            alreadyAnalyzedGameIds = emptySet(),
            analyzeGame = { candidate ->
                if (candidate.id == "game-1") error("bad PGN")
                GameAnalysisResult(candidate, "alice", emptyList(), emptyList())
            },
        )

        assertFalse(result.targetReached)
        assertTrue(result.exhaustedGames)
        assertEquals(1, result.failures.size)
        assertEquals(2, result.analyzedGameIds.size)
    }

    private fun game(index: Int) = ChessGame(
        id = if (index >= 4) "game-$index-eligible" else "game-$index",
        url = "https://www.chess.com/game/$index",
        pgn = "",
        endTime = index.toLong(),
        white = "alice",
        black = "opponent",
        whiteResult = "win",
        blackResult = "checkmated",
        timeClass = "blitz",
    )

    private fun puzzle(gameId: String) = Puzzle(
        id = "$gameId|puzzle",
        gameId = gameId,
        fen = "start",
        solutionUci = "e2e4",
        kind = PuzzleKind.MISSED_MATE,
        ply = 0,
        playedAt = 1,
        result = "Won",
        opponent = "opponent",
        gameUrl = "https://www.chess.com/game/test",
        explanation = "Mate in one.",
    )
}
