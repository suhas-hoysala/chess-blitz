package com.chessblitz

import com.chessblitz.domain.ChessPosition
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

class PuzzleMoveReviewTest {
    @Test fun `solved board opens at actual checkmate and buttons replay every move including opponent reply`() {
        val puzzle = puzzle()
        val round = PuzzleRoundSession(5) { 0L }
        round.start(listOf(puzzle))
        round.submitMove("b6a6")
        val solved = round.submitMove("a6b7")
        assertEquals(RoundStatus.SOLVED, solved.status)
        assertEquals("a6b7", solved.lastMove)
        SwingUtilities.invokeAndWait {
            var shown: ReviewPosition? = null
            val controls = PuzzleReviewControls { shown = it }
            val (previous, next) = controls.components.filterIsInstance<JButton>()
            assertFalse(previous.isEnabled)
            assertFalse(next.isEnabled)
            controls.showSolution(puzzle, solved = true)
            assertEquals(solved.currentFen, shown!!.fen)
            assertEquals("a6b7", shown!!.lastMove)
            assertTrue(ChessPosition.fromFen(shown!!.fen).isCheckmate())
            assertTrue(previous.isEnabled)
            assertFalse(next.isEnabled)
            previous.doClick(0)
            assertEquals("a8b8", shown!!.lastMove)
            previous.doClick(0)
            assertEquals("b6a6", shown!!.lastMove)
            previous.doClick(0)
            assertEquals(ChessPosition.fromFen(puzzle.fen).fen(), shown!!.fen)
            assertNull(shown!!.lastMove)
            assertFalse(previous.isEnabled)
            assertTrue(next.isEnabled)
            repeat(3) { next.doClick(0) }
            assertEquals(solved.currentFen, shown!!.fen)
            assertFalse(next.isEnabled)
            assertEquals(solved, round.snapshot().copy(moveWasLegal = solved.moveWasLegal, moveWasCorrect = solved.moveWasCorrect))
            controls.clear()
            assertFalse(previous.isEnabled)
            assertFalse(next.isEnabled)
        }
    }

    @Test fun `give up reveals a playable solution starting at its root and menu navigation preserves screen state`() {
        val puzzle = puzzle()
        val review = PuzzleMoveReview(puzzle, atEnd = false)
        assertEquals(0, review.index)
        assertTrue(review.canNext)
        repeat(3) { review.next() }
        assertTrue(ChessPosition.fromFen(review.current.fen).isCheckmate())

        SwingUtilities.invokeAndWait {
            val navigator = MenuNavigator()
            val panels = MenuScreen.entries.associateWith { JPanel() }
            panels.forEach { (screen, panel) -> navigator.register(screen, panel) }
            for (screen in listOf(MenuScreen.HOME, MenuScreen.PLAY, MenuScreen.SETTINGS, MenuScreen.ACTIVITY, MenuScreen.PLAY)) {
                navigator.showScreen(screen)
                assertEquals(screen, navigator.currentScreen)
                assertTrue(panels.getValue(screen).isVisible)
                assertEquals(1, panels.values.count { it.isVisible })
            }
        }
    }

    private fun puzzle() = Puzzle(
        id = "review", gameId = "game", fen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1",
        solutionUci = "b6a6", kind = PuzzleKind.MISSED_MATE, ply = 0, playedAt = 1,
        result = "win", opponent = "bob", gameUrl = "https://www.chess.com/game/test",
        explanation = "Mate in two", solutionLine = listOf("b6a6", "a8b8", "a6b7"), mateIn = 2,
    )
}
