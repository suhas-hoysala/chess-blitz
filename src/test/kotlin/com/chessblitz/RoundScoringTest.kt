package com.chessblitz

import java.awt.Component
import java.awt.Container
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.test.*

class RoundScoringTest {
    private fun mateTwo(id: String = "mate-two") = Puzzle(
        id, "game", "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1", "b6a6",
        PuzzleKind.MISSED_MATE, 0, 1, "Won", "opponent", "https://www.chess.com/game/test", "Mate in two.",
        solutionLine = listOf("b6a6", "a8b8", "a6b7"), mateIn = 2,
    )

    private fun mateOne() = Puzzle(
        "mate-one", "game", "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4",
        "h5f7", PuzzleKind.FOUND_MATE, 6, 1, "Won", "opponent",
        "https://www.chess.com/game/test", "Mate in one.", mateIn = 1,
    )

    private fun fork() = Puzzle(
        "fork", "game", "8/2r3k1/8/8/3N4/8/8/K7 w - - 0 1", "d4e6", PuzzleKind.FORK,
        0, 1, "Won", "opponent", "https://www.chess.com/game/test", "Find the fork.",
    )

    @Test
    fun `multiple correct moves share the original deadline and each player move scores once`() {
        val clock = AtomicLong(0L)
        val round = PuzzleRoundSession(5, clock::get)
        assertEquals(5000L, round.start(listOf(mateTwo(), mateOne())).remainingMillis)
        clock.set(2_000_000_000L)
        val first = round.submitMove("b6a6")
        assertEquals(RoundStatus.ACTIVE, first.status)
        assertEquals(3000L, first.remainingMillis)
        assertEquals(10, first.puzzlePoints)
        assertEquals(10, first.roundPoints)
        assertEquals(listOf("b6a6", "a8b8"), first.playedLine)
        assertEquals(10, round.submitMove("b6a6").roundPoints) // cannot resubmit the previous move
        clock.set(4_999_000_000L)
        val solved = round.submitMove("a6b7")
        assertEquals(RoundStatus.SOLVED, solved.status)
        assertEquals(20, solved.puzzlePoints)
        assertEquals(20, solved.roundPoints)
        assertEquals(1L, solved.remainingMillis)
        clock.set(9_000_000_000L)
        assertEquals(1L, round.tick().remainingMillis)
        assertFalse(round.snapshot().outOfTime)
        assertEquals(20, round.submitMove("a6b7").roundPoints)
        assertEquals(20, round.requestHint().roundPoints)
        assertEquals(20, round.giveUp().roundPoints)

        val next = round.advance()
        assertEquals(0, next.puzzlePoints)
        assertEquals(20, next.roundPoints)
        assertEquals(5000L, next.remainingMillis)
        assertEquals(30, round.submitMove("h5f7").roundPoints)
        assertEquals(30, round.advance().roundPoints)
        assertEquals(0, round.start(listOf(mateOne())).roundPoints)
    }

    @Test
    fun `no further move points at the exact deadline even without a timer tick`() {
        val clock = AtomicLong(0)
        val round = PuzzleRoundSession(5, clock::get)
        round.start(listOf(mateTwo(), mateOne()))
        clock.set(1_000_000_000L)
        assertEquals(10, round.submitMove("b6a6").roundPoints)
        clock.set(5_000_000_000L)
        val solved = round.submitMove("a6b7")
        assertEquals(RoundStatus.SOLVED, solved.status)
        assertTrue(solved.outOfTime)
        assertEquals(0L, solved.remainingMillis)
        assertEquals(10, solved.roundPoints)
        val next = round.advance()
        assertFalse(next.outOfTime)
        assertEquals(5000L, next.remainingMillis)
        assertEquals(0, next.puzzlePoints)
        assertEquals(20, round.submitMove("h5f7").roundPoints)
    }

    @Test
    fun `expired first move cannot restart clock or restore scoring eligibility`() {
        val clock = AtomicLong(0)
        val round = PuzzleRoundSession(5, clock::get)
        round.start(listOf(mateTwo()))
        clock.set(5_000_000_001L)
        val first = round.submitMove("b6a6")
        assertEquals(RoundStatus.ACTIVE, first.status)
        assertTrue(first.outOfTime)
        assertEquals(0L, first.remainingMillis)
        assertEquals(0, first.roundPoints)
        assertEquals(0, round.tick().puzzlePoints)
        assertEquals(-5, round.requestHint().roundPoints)
        val solved = round.submitMove("a6b7")
        assertEquals(RoundStatus.SOLVED, solved.status)
        assertTrue(solved.outOfTime)
        assertEquals(-5, solved.roundPoints)
    }

    @Test
    fun `each distinct hint costs points and wrong moves are free`() {
        val clock = AtomicLong(0)
        val round = PuzzleRoundSession(5, clock::get)
        round.start(listOf(mateTwo()))
        assertEquals(-5, round.requestHint().roundPoints)
        assertEquals(-10, round.requestHint().roundPoints)
        assertEquals(-10, round.requestHint().roundPoints)
        assertFalse(round.submitMove("a2a5").moveWasLegal == true)
        val wrong = round.submitMove("b6a5")
        assertEquals(false, wrong.moveWasCorrect)
        assertEquals(-10, wrong.roundPoints)
        clock.set(1_000_000_000L)
        val first = round.submitMove("b6a6")
        assertEquals(0, first.roundPoints)
        assertEquals(4000L, first.remainingMillis)
        assertEquals(PuzzleHintStage.NONE, first.hintStage)
        assertEquals(-5, round.requestHint().roundPoints)
        assertEquals(4000L, round.snapshot().remainingMillis)
        clock.set(2_000_000_000L)
        val failed = round.giveUp()
        assertEquals(-5, failed.roundPoints)
        assertEquals(3000L, failed.remainingMillis)
        assertEquals(-5, round.advance().roundPoints)
        assertEquals(0, round.start(emptyList()).roundPoints)
    }

    @Test
    fun `logs count all verified distinct puzzle types independently of filters`() {
        val one = mateOne()
        val two = mateTwo()
        val tactical = fork()
        val invalid = one.copy(id = "invalid", solutionUci = "h5f3", solutionLine = listOf("h5f3"))
        assertTrue(listOf(one, two, tactical).all(Puzzle::isVerifiedPuzzle))
        assertFalse(invalid.isVerifiedPuzzle())
        val breakdown = CatalogBreakdown.from(listOf(one, one, two, tactical, invalid))
        assertEquals(3, breakdown.total)
        assertEquals(PuzzleFilter.entries.toSet(), breakdown.counts.keys)
        assertEquals(1, breakdown.counts[PuzzleFilter.MATE_IN_ONE])
        assertEquals(1, breakdown.counts[PuzzleFilter.MATE_IN_TWO])
        assertEquals(1, breakdown.counts[PuzzleFilter.FOUND_MATE])
        assertEquals(1, breakdown.counts[PuzzleFilter.MISSED_MATE])
        assertEquals(1, breakdown.counts[PuzzleFilter.FORK])
        assertEquals(0, breakdown.counts[PuzzleFilter.PIN])
        SwingUtilities.invokeAndWait {
            val header = CatalogBreakdownPanel()
            header.update(breakdown)
            assertEquals("1", header.namedLabel("FORK").text)
            assertEquals("0", header.namedLabel("PIN").text)
            header.update(CatalogBreakdown.from(listOf(tactical, tactical.copy(id = "another-fork"))))
            assertEquals("2", header.namedLabel("FORK").text)
            assertEquals("0", header.namedLabel("MATE_IN_ONE").text)
            val score = RoundScorePanel()
            score.update(RoundSnapshot(RoundStatus.ACTIVE, puzzlePoints = 10, roundPoints = 25))
            assertEquals("+10", score.namedLabel("puzzlePoints").text)
            assertEquals("25", score.namedLabel("roundPoints").text)
            score.update(RoundSnapshot(RoundStatus.ACTIVE, outOfTime = true, puzzlePoints = -5, roundPoints = 10))
            assertEquals("-5", score.namedLabel("puzzlePoints").text)
            assertTrue(score.namedLabel("scoreRules").text.contains("No more move points"))
        }
    }

    private fun Container.namedLabel(name: String): JLabel =
        descendants().filterIsInstance<JLabel>().single { it.name == name }

    private fun Container.descendants(): Sequence<Component> = sequence {
        for (child in components) {
            yield(child)
            if (child is Container) yieldAll(child.descendants())
        }
    }
}
