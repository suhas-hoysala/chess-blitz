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
    fun `reported Chess com game accepts all three mating knight moves after Bc5 and Kh1`() {
        // Holz1987 – aperysnumber, 27 October 2025, 25...Bc5+ 26.Kh1.
        // FEN from the public game's PGN just before Black's missed mate in two.
        val puzzle = puzzle().copy(
            fen = "5bkr/R6p/6p1/7r/P7/1PNp1P2/3P2Pn/R1B3K1 b - a3 0 25",
            solutionUci = "f8c5",
            kind = PuzzleKind.MISSED_MATE,
            solutionLine = listOf("f8c5", "g1h1", "h2f1"),
            mateIn = 2,
            gameUrl = "https://www.chess.com/game/live/144795687504",
        )
        assertTrue(puzzle.isVerifiedPuzzle())
        val round = PuzzleRoundSession(perMoveSeconds = 5, nowNanos = { 0L })
        for (kind in listOf(PuzzleKind.MISSED_MATE, PuzzleKind.FOUND_MATE)) {
            for (mate in listOf("h2f1", "h2f3", "h2g4")) {
                val started = round.start(listOf(puzzle.copy(kind = kind)))
                // ...g5 only mates against a cooperative Kh1, not all defenses.
                val cooperative = round.submitMove("g6g5")
                assertEquals(false, cooperative.moveWasCorrect)
                assertEquals(started.currentFen, cooperative.currentFen)
                val first = round.submitMove("f8c5")
                assertEquals(RoundStatus.ACTIVE, first.status)
                assertEquals("g1h1", first.lastMove)
                assertEquals("h2f1", first.expectedMove)
                val wrong = round.submitMove("h7h6")
                assertEquals(false, wrong.moveWasCorrect)
                assertEquals(first.currentFen, wrong.currentFen)
                val solved = round.submitMove(mate)
                assertTrue(ChessPosition.fromFen(solved.currentFen!!).isCheckmate())
                assertEquals(RoundStatus.SOLVED, solved.status)
                assertEquals(mate, solved.lastMove)
                assertEquals(listOf("f8c5", "g1h1", mate), solved.playedLine)
                assertEquals(solved.currentFen, PuzzleMoveReview(puzzle, true, playedLine = solved.playedLine).current.fen)
                assertEquals(RoundStatus.COMPLETE, round.advance().status)
            }
        }
    }

    @Test
    fun `alternative first moves get legal replies and hints for the actual branch`() {
        val puzzle = puzzle().copy(
            fen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1",
            solutionUci = "b6a6",
            kind = PuzzleKind.MISSED_MATE,
            solutionLine = listOf("b6a6", "a8b8", "a6b7"),
            mateIn = 2,
        )
        // Enumerated from the board, including the immediate mate b6b7.
        val firstMoves = setOf("a2a3", "a2a4", "b6b1", "b6b2", "b6b3", "b6b4", "b6b5",
            "b6a6", "b6b7", "b6c7", "c6c7")
        val round = PuzzleRoundSession(5) { 0L }
        for (move in ChessPosition.fromFen(puzzle.fen).legalMoves()) {
            val started = round.start(listOf(puzzle))
            val first = round.submitMove(move.uci())
            assertEquals(move.uci() in firstMoves, first.moveWasCorrect, move.uci())
            if (move.uci() !in firstMoves) {
                assertEquals(started.currentFen, first.currentFen)
                continue
            }
            if (first.status == RoundStatus.SOLVED) {
                assertEquals("b6b7", move.uci())
                assertEquals(listOf("b6b7"), first.playedLine)
                continue
            }
            assertEquals(2, first.playedLine.size)
            assertEquals(move.uci(), first.playedLine.first())
            assertEquals(first.expectedMove, round.requestHint().expectedMove)
            val board = ChessPosition.fromFen(first.currentFen!!)
            assertEquals("WHITE", board.sideToMove())
            assertTrue(com.chessblitz.domain.MatePuzzleVerifier.isForcingMove(board, first.expectedMove, 1))
            val final = round.submitMove(first.expectedMove!!)
            assertEquals(RoundStatus.SOLVED, final.status)
            assertTrue(ChessPosition.fromFen(final.currentFen!!).isCheckmate())
        }
    }

    @Test
    fun `all legal mate in one alternatives also solve a standalone puzzle`() {
        val board = ChessPosition.fromFen("5bkr/R6p/6p1/7r/P7/1PNp1P2/3P2Pn/R1B3K1 b - a3 0 25")
        check(board.play("f8c5"))
        check(board.play("g1h1"))
        val puzzle = puzzle().copy(fen = board.fen(), kind = PuzzleKind.MISSED_MATE,
            solutionUci = "h2f1", solutionLine = listOf("h2f1"), mateIn = 1)
        val round = PuzzleRoundSession(5) { 0L }
        val mates = setOf("h2f1", "h2f3", "h2g4")
        for (move in board.legalMoves()) {
            round.start(listOf(puzzle))
            val result = round.submitMove(move.uci())
            assertEquals(move.uci() in mates, result.moveWasCorrect, move.uci())
            assertEquals(if (move.uci() in mates) RoundStatus.SOLVED else RoundStatus.ACTIVE, result.status)
        }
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
