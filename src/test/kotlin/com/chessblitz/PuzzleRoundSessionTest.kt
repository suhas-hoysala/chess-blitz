package com.chessblitz

import com.chessblitz.domain.ChessPosition
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import javax.swing.JPanel

class PuzzleRoundSessionTest {
    @Test
    fun `starting a round selects a puzzle and starts its timer`() {
        val clock = AtomicLong(1_000_000_000L)
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = clock::get)

        val started = round.start(listOf(puzzle()))

        assertEquals(RoundStatus.ACTIVE, started.status)
        assertEquals("puzzle-1", started.puzzle?.id)
        assertEquals(1, started.index)
        assertEquals(1, started.total)
        assertEquals(5_000L, started.remainingMillis)
    }

    @Test
    fun `launcher switches to the visible play screen while starting the round`() {
        val menu = menu()
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })

        val started = PuzzleRoundLauncher(round) { menu.showScreen(MenuScreen.PLAY) }.start(listOf(puzzle()))

        assertEquals(MenuScreen.PLAY, menu.currentScreen)
        assertEquals(RoundStatus.ACTIVE, started.status)
        assertEquals("puzzle-1", started.puzzle?.id)
    }

    @Test
    fun `failed puzzle advances to the next visible puzzle`() {
        val menu = menu()
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        val launcher = PuzzleRoundLauncher(round) { menu.showScreen(MenuScreen.PLAY) }
        launcher.start(listOf(puzzle(), puzzle().copy(id = "puzzle-2")))
        val failed = round.giveUp()

        val next = launcher.advance()

        assertEquals(RoundStatus.FAILED, failed.status)
        assertEquals(RoundStatus.ACTIVE, next.status)
        assertEquals("puzzle-2", next.puzzle?.id)
        assertEquals(2, next.index)
        assertEquals(MenuScreen.PLAY, menu.currentScreen)
    }

    @Test
    fun `failed final puzzle ends the round instead of restarting it`() {
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        round.start(listOf(puzzle()))
        round.giveUp()

        val finished = round.advance()

        assertEquals(RoundStatus.COMPLETE, finished.status)
        assertEquals(1, finished.index)
        assertEquals(1, finished.total)
    }

    @Test
    fun `mate in two is presented as a forced mate objective`() {
        val mateInTwo = puzzle().copy(
            kind = PuzzleKind.MISSED_MATE,
            solutionLine = listOf("e2e4", "e7e5", "d1h5"),
        )

        assertEquals(2, mateInTwo.forcedMateIn)
        assertEquals("Mate in 2", mateInTwo.goalLabel)
    }

    @Test
    fun `legal move solves and advancing ends a completed round`() {
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        round.start(listOf(puzzle()))

        val result = round.submitMove("e2e4")
        val complete = round.advance()

        assertTrue(result.moveWasLegal == true)
        assertEquals(RoundStatus.SOLVED, result.status)
        assertEquals(RoundStatus.COMPLETE, complete.status)
    }

    @Test
    fun `mate puzzle prompts for each player move and plays opponent replies automatically`() {
        val board = ChessPosition.initial()
        listOf("e2e4", "e7e5").forEach { uci ->
            check(board.play(uci))
        }
        val puzzle = puzzle().copy(
            fen = board.fen(),
            solutionUci = "d1h5",
            kind = PuzzleKind.MISSED_MATE,
            solutionLine = listOf("d1h5", "b8c6", "f1c4", "g8f6", "h5f7"),
        )
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        round.start(listOf(puzzle))

        val firstMove = round.submitMove("d1h5")
        val fenAfterFirstReply = ChessPosition.fromFen(firstMove.currentFen!!)
        val wrongMove = round.submitMove("f1b5")
        val secondMove = round.submitMove("f1c4")
        val finalMove = round.submitMove("h5f7")

        assertEquals(RoundStatus.ACTIVE, firstMove.status)
        assertEquals("f1c4", firstMove.expectedMove)
        assertEquals("b8c6", firstMove.lastMove)
        assertEquals("WHITE", fenAfterFirstReply.sideToMove())
        assertEquals(false, wrongMove.moveWasCorrect)
        assertEquals(firstMove.currentFen, wrongMove.currentFen)
        assertEquals(RoundStatus.ACTIVE, secondMove.status)
        assertEquals("h5f7", secondMove.expectedMove)
        assertEquals(RoundStatus.SOLVED, finalMove.status)
        assertEquals("h5f7", finalMove.lastMove)
        assertTrue(ChessPosition.fromFen(finalMove.currentFen!!).isCheckmate())
        assertEquals(RoundStatus.COMPLETE, round.advance().status)
    }

    @Test
    fun `illegal and legal wrong moves both leave puzzle active`() {
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        round.start(listOf(puzzle()))

        val illegal = round.submitMove("e2e5")
        val wrongButLegal = round.submitMove("d2d4")

        assertFalse(illegal.moveWasLegal == true)
        assertEquals(RoundStatus.ACTIVE, illegal.status)
        assertEquals(true, wrongButLegal.moveWasLegal)
        assertEquals(false, wrongButLegal.moveWasCorrect)
        assertEquals(RoundStatus.ACTIVE, wrongButLegal.status)
    }

    @Test
    fun `deadline stops the clock but leaves the puzzle active for hints`() {
        val clock = AtomicLong(0L)
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = clock::get)
        round.start(listOf(puzzle()))

        clock.set(5_000_000_000L)
        val result = round.tick()

        assertEquals(RoundStatus.ACTIVE, result.status)
        assertTrue(result.outOfTime)
        assertEquals(0L, result.remainingMillis)
    }

    @Test
    fun `hints reveal the piece then the move and correct move is still required`() {
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        round.start(listOf(puzzle()))

        val pieceHint = round.requestHint()
        val moveHint = round.requestHint()
        val stillActive = round.submitMove("d2d4")
        val solved = round.submitMove("e2e4")
        val completed = round.advance()

        assertEquals(PuzzleHintStage.PIECE, pieceHint.hintStage)
        assertEquals(PuzzleHintStage.MOVE, moveHint.hintStage)
        assertEquals(RoundStatus.ACTIVE, stillActive.status)
        assertEquals(false, stillActive.moveWasCorrect)
        assertEquals(RoundStatus.SOLVED, solved.status)
        assertEquals(RoundStatus.COMPLETE, completed.status)
    }

    @Test
    fun `expired puzzle remains solvable but cannot be advanced before correct move`() {
        val clock = AtomicLong(0L)
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = clock::get)
        round.start(listOf(puzzle()))
        clock.set(6_000_000_000L)

        val hint = round.requestHint()
        val beforeAnswer = round.advance()
        val answer = round.submitMove("e2e4")

        assertEquals(PuzzleHintStage.PIECE, hint.hintStage)
        assertEquals(RoundStatus.ACTIVE, beforeAnswer.status)
        assertEquals("puzzle-1", beforeAnswer.puzzle?.id)
        assertEquals(RoundStatus.SOLVED, answer.status)
        assertTrue(answer.outOfTime)
    }

    @Test
    fun `selected timer duration is used for a round and cannot change mid puzzle`() {
        val clock = AtomicLong(0L)
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = clock::get)
        round.setPerMoveSeconds(10)

        val snapshot = round.start(listOf(puzzle()))

        assertEquals(10_000L, snapshot.remainingMillis)
        kotlin.test.assertFailsWith<IllegalStateException> {
            round.setPerMoveSeconds(15)
        }
    }

    private fun menu() = MenuNavigator().apply {
        MenuScreen.entries.forEach { register(it, JPanel()) }
        showScreen(MenuScreen.HOME)
    }

    private fun puzzle(solution: String = "e2e4") = Puzzle(
        id = "puzzle-1",
        gameId = "game-1",
        fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
        solutionUci = solution,
        kind = PuzzleKind.AVOID_MATE,
        ply = 0,
        playedAt = 1_700_000_000,
        result = "Won",
        opponent = "opponent",
        gameUrl = "https://www.chess.com/game/test",
        explanation = "Mate in two.",
    )
}
