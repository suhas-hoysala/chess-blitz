package com.chessblitz

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalStoreTest {
    @Test
    fun `persists profile and timer data locally`() {
        val store = LocalStore(Files.createTempDirectory("chessblitz-store"))
        val state = PersistentState(
            chessComUsername = "alice",
            puzzleSecondsPerMove = 15,
            soundEnabled = false,
        )

        store.save(state)

        assertEquals(state, store.load())
    }

    @Test
    fun `only retains puzzles verified as mate in one or two`() {
        val store = LocalStore(Files.createTempDirectory("chessblitz-store"))
        val validMateInTwo = Puzzle(
            id = "game|0|MISSED_MATE",
            gameId = "game",
            fen = MATE_IN_TWO_FEN,
            solutionUci = "b6a6",
            kind = PuzzleKind.MISSED_MATE,
            ply = 0,
            playedAt = 123,
            result = "Won",
            opponent = "bob",
            gameUrl = "https://www.chess.com/game/test",
            explanation = "Mate in two.",
            solutionLine = MATE_IN_TWO_LINE,
            mateIn = 2,
        )
        val wrongKind = validMateInTwo.copy(
            id = "game|1|AVOID_MATE",
            kind = PuzzleKind.AVOID_MATE,
        )
        val wrongLine = validMateInTwo.copy(
            id = "bad-game|0|MISSED_MATE",
            gameId = "bad-game",
            solutionLine = listOf("b6a6", "a8b8", "a6a7"),
        )
        val validMateInOne = validMateInTwo.copy(
            id = "mate-one|0|MISSED_MATE",
            gameId = "mate-one",
            fen = MATE_IN_ONE_FEN,
            solutionUci = "h5f7",
            solutionLine = listOf("h5f7"),
            mateIn = 1,
        )
        store.save(
            PersistentState(
                puzzles = listOf(validMateInTwo, validMateInOne, wrongKind, wrongLine),
                analyzedGameIds = setOf("game", "mate-one", "bad-game"),
            ),
        )

        val migrated = store.load()

        assertEquals(listOf(validMateInTwo, validMateInOne), migrated.puzzles)
        assertEquals(setOf("game", "mate-one"), migrated.analyzedGameIds)
    }

    @Test
    fun `clears old puzzle catalog and requeues games when puzzle rules change`() {
        val store = LocalStore(Files.createTempDirectory("chessblitz-store"))
        store.save(
            PersistentState(
                chessComUsername = "alice",
                games = listOf(game()),
                puzzles = listOf(
                    Puzzle(
                        id = "old",
                        gameId = "old-game",
                        fen = "invalid",
                        solutionUci = "e2e4",
                        kind = PuzzleKind.AVOID_MATE,
                        ply = 0,
                        playedAt = 123,
                        result = "Lost",
                        opponent = "bob",
                        gameUrl = "https://www.chess.com/game/test",
                        explanation = "Old puzzle.",
                    ),
                ),
                analyzedGameIds = setOf("old-game"),
                puzzleRulesVersion = 1,
            ),
        )

        val migrated = store.load()

        assertTrue(migrated.puzzles.isEmpty())
        assertTrue(migrated.analyzedGameIds.isEmpty())
        assertEquals(3, migrated.puzzleRulesVersion)
        assertEquals(1, store.load().games.size)
    }

    private fun game() = ChessGame(
        id = "old-game",
        url = "https://www.chess.com/game/test",
        pgn = "",
        endTime = 123,
        white = "alice",
        black = "bob",
        whiteResult = "win",
        blackResult = "checkmated",
        timeClass = "blitz",
    )

    private companion object {
        const val MATE_IN_TWO_FEN = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1"
        val MATE_IN_TWO_LINE = listOf("b6a6", "a8b8", "a6b7")
        const val MATE_IN_ONE_FEN = "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4"
    }
}
