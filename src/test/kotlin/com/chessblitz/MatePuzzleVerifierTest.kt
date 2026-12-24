package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MatePuzzleVerifierTest {
    private val fen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1"
    private val forcedMateLine = listOf("b6a6", "a8b8", "a6b7")

    @Test
    fun `accepts a legal three-ply line that forces checkmate after every defense`() {
        assertTrue(MatePuzzleVerifier.verifies(fen, forcedMateLine, mateIn = 2))
    }

    @Test
    fun `rejects incomplete illegal and non-mating lines`() {
        assertFalse(MatePuzzleVerifier.verifies(fen, forcedMateLine.take(2), mateIn = 2))
        assertFalse(MatePuzzleVerifier.verifies(fen, listOf("b6a6", "a8a7", "a6b7"), mateIn = 2))
        assertFalse(MatePuzzleVerifier.verifies(fen, listOf("b6a6", "a8b8", "a6a7"), mateIn = 2))
    }

    @Test
    fun `accepts mate in one only when the single legal move ends in checkmate`() {
        val mateInOneFen = "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4"

        assertTrue(MatePuzzleVerifier.verifies(mateInOneFen, listOf("h5f7"), mateIn = 1))
        assertFalse(MatePuzzleVerifier.verifies(mateInOneFen, listOf("h5f3"), mateIn = 1))
        assertFalse(MatePuzzleVerifier.verifies(mateInOneFen, listOf("h5f7", "a7a6", "f7f8"), mateIn = 1))
    }

    @Test
    fun `readiness requires ten distinct board-verified mate puzzles`() {
        val mateTwo = Puzzle(
            id = "m2",
            gameId = "game",
            fen = fen,
            solutionUci = forcedMateLine.first(),
            kind = PuzzleKind.MISSED_MATE,
            ply = 0,
            playedAt = 1,
            result = "Won",
            opponent = "opponent",
            gameUrl = "https://www.chess.com/game/test",
            explanation = "Mate in two.",
            solutionLine = forcedMateLine,
            mateIn = 2,
        )
        val nine = (0 until 9).map { mateTwo.copy(id = "m2-$it") }
        val ten = nine + mateTwo.copy(id = "m2-10")

        assertFalse(PuzzleReadiness.isReady(nine))
        assertTrue(PuzzleReadiness.isReady(ten))
        assertFalse(PuzzleReadiness.isReady(nine + nine.first()))
    }
}
