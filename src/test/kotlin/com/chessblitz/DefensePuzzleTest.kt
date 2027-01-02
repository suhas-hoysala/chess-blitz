package com.chessblitz

import com.chessblitz.domain.ChessPosition
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import java.nio.file.Path
import java.sql.DriverManager
import javax.swing.JButton
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertNull

class DefensePuzzleTest {
    @TempDir lateinit var directory: Path

    private val game = ChessGame(
        "fools-mate", "https://www.chess.com/game/defense", "1. f3 e5 2. g4 Qh4# 0-1",
        1700000000, "alice", "bob", "checkmated", "win", "blitz",
    )
    private val position = PgnPositions.positions(game.pgn).single { it.moveUci == "g2g4" }

    private fun analysis(): GameAnalysisResult {
        val after = ChessPosition.fromFen(position.fen).apply { check(play(position.moveUci)) }.fen()
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult =
                if (fen == after) EngineResult("d8h4", mateIn = 1, principalVariation = listOf("d8h4"))
                else EngineResult("e2e4", centipawns = 0)
        }
        return PuzzleAnalyzer(engine, includeFoundMates = true).analyzeGameDetailed(game, "alice")
    }

    @Test fun `defensive puzzle enumerates exactly every legal move that avoids an immediate mating reply`() {
        val puzzle = analysis().puzzles.single()
        assertEquals(PuzzleKind.AVOID_MATE, puzzle.kind)
        assertNull(puzzle.forcedMateIn)
        assertTrue(puzzle.isVerifiedPuzzle())
        assertFalse(puzzle.isVerifiedMatePuzzle())
        assertTrue(puzzle.goodMoves.size > 1)
        assertFalse("g2g4" in puzzle.goodMoves)
        assertTrue("e2e4" in puzzle.goodMoves)
        assertTrue("g2g3" !in puzzle.goodMoves || !DefensePuzzleVerifier.allowsImmediateMate(
            ChessPosition.fromFen(puzzle.fen).apply { check(play("g2g3")) }))
        val root = ChessPosition.fromFen(puzzle.fen)
        root.legalMoves().forEach { move ->
            val after = root.copy().apply { check(play(move.uci())) }
            val mated = after.legalMoves().any { reply ->
                val response = after.copy()
                response.play(reply.uci()) && response.isCheckmate()
            }
            assertEquals(!mated, move.uci() in puzzle.goodMoves, move.uci())
        }
        assertFalse(puzzle.copy(originalMove = "e2e4").isVerifiedPuzzle())
    }

    @Test fun `every valid alternative solves and its actual move is displayed and replayable`() {
        val puzzle = analysis().puzzles.single()
        val round = PuzzleRoundSession(5) { 0L }
        round.start(listOf(puzzle))
        val wrong = round.submitMove("g2g4")
        assertEquals(RoundStatus.ACTIVE, wrong.status)
        assertEquals(false, wrong.moveWasCorrect)
        val alternative = puzzle.goodMoves.first { it != puzzle.solutionUci }
        val solved = round.submitMove(alternative)
        assertEquals(RoundStatus.SOLVED, solved.status)
        assertEquals(alternative, solved.lastMove)
        assertEquals(solved.currentFen, PuzzleMoveReview(puzzle, true, alternative).current.fen)
        for (move in puzzle.goodMoves) {
            round.start(listOf(puzzle))
            assertEquals(RoundStatus.SOLVED, round.submitMove(move).status, move)
        }
    }

    @Test fun `blunder replay uses the recorded wrong move and a verified checkmating reply`() {
        val puzzle = analysis().puzzles.single()
        assertEquals(listOf("g2g4", "d8h4"), DefensePuzzleVerifier.matingLine(puzzle.fen, puzzle.originalMove))
        assertTrue(DefensePuzzleVerifier.matingLine(puzzle.fen, "e2e4").isEmpty())
        assertTrue(DefensePuzzleVerifier.matingLine(puzzle.fen, "a1a8").isEmpty())
        assertTrue(DefensePuzzleVerifier.matingLine(puzzle.fen, null).isEmpty())
        assertTrue(DefensePuzzleVerifier.matingLine("invalid FEN", puzzle.originalMove).isEmpty())
        assertNull(PuzzleMoveReview.blunder(puzzle.copy(kind = PuzzleKind.FOUND_MATE)))

        val replay = checkNotNull(PuzzleMoveReview.blunder(puzzle))
        assertEquals(2, replay.total)
        assertEquals(puzzle.fen, replay.current.fen)
        replay.next()
        assertEquals("g2g4", replay.current.lastMove)
        assertFalse(ChessPosition.fromFen(replay.current.fen).isCheckmate())
        replay.next()
        assertEquals("d8h4", replay.current.lastMove)
        assertTrue(ChessPosition.fromFen(replay.current.fen).isCheckmate())
        replay.previous()
        assertEquals("g2g4", replay.current.lastMove)
        replay.previous()
        assertEquals(puzzle.fen, replay.current.fen)
    }

    @Test fun `show forced checkmate automatically plays both moves and leaves the result unchanged`() {
        val puzzle = analysis().puzzles.single()
        val round = PuzzleRoundSession(5) { 0L }
        round.start(listOf(puzzle))
        val alternative = puzzle.goodMoves.first { it != puzzle.solutionUci }
        val solved = round.submitMove(alternative)
        val frames = CopyOnWriteArrayList<ReviewPosition>()
        val mateShown = CountDownLatch(1)
        lateinit var controls: PuzzleReviewControls
        SwingUtilities.invokeAndWait {
            controls = PuzzleReviewControls(blunderDelayMillis = 20) { position ->
                frames.add(position)
                if (ChessPosition.fromFen(position.fen).isCheckmate()) mateShown.countDown()
            }
            controls.showSolution(puzzle, solved = true, defensiveMove = alternative)
            assertTrue(controls.showBlunder(puzzle))
            assertEquals("g2g4", frames.last().lastMove)
        }
        assertTrue(mateShown.await(5, TimeUnit.SECONDS))
        SwingUtilities.invokeAndWait {
            assertEquals(listOf(alternative, "g2g4", "d8h4"), frames.map { it.lastMove })
            assertEquals(solved.copy(moveWasLegal = null, moveWasCorrect = null), round.snapshot())
            val (previous, next) = controls.components.filterIsInstance<JButton>()
            assertFalse(next.isEnabled)
            previous.doClick(0)
            assertEquals("g2g4", frames.last().lastMove)
            previous.doClick(0)
            assertEquals(puzzle.fen, frames.last().fen)
            next.doClick(0)
            next.doClick(0)
            assertTrue(ChessPosition.fromFen(frames.last().fen).isCheckmate())
            controls.showSolution(puzzle, solved = true, defensiveMove = alternative)
            assertEquals(solved.currentFen, frames.last().fen)
            assertEquals(alternative, frames.last().lastMove)
            assertEquals(solved.copy(moveWasLegal = null, moveWasCorrect = null), round.snapshot())
            controls.clear()
        }
    }

    @Test fun `manual navigation and switching reviews cancel the pending mating reply`() {
        val puzzle = analysis().puzzles.single()
        val frames = CopyOnWriteArrayList<ReviewPosition>()
        val finished = CountDownLatch(1)
        SwingUtilities.invokeAndWait {
            val controls = PuzzleReviewControls(blunderDelayMillis = 20) { frames.add(it) }
            assertTrue(controls.showBlunder(puzzle))
            val previous = controls.components.filterIsInstance<JButton>().first()
            previous.doClick(0)
            assertEquals(puzzle.fen, frames.last().fen)

            assertTrue(controls.showBlunder(puzzle))
            controls.showSolution(puzzle, solved = true)
            assertEquals(puzzle.solutionUci, frames.last().lastMove)

            assertTrue(controls.showBlunder(puzzle))
            controls.clear()
            javax.swing.Timer(100) { finished.countDown() }.apply { isRepeats = false; start() }
        }
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("g2g4", null, "g2g4", puzzle.solutionUci, "g2g4"), frames.map { it.lastMove })
    }

    @Test fun `database backfills recorded blunders without reanalysis or dropping existing records`() {
        val repo = GameAnalysisRepository(directory)
        val result = analysis()
        // Simulate a database written by the earlier mate-only importer.
        repo.save(result.copy(positions = result.positions.map { it.copy(insightKind = null) }, puzzles = emptyList()))
        assertEquals(0, repo.countPuzzles(game.id))
        val jdbc = "jdbc:h2:file:${directory.resolve("game-analysis").toAbsolutePath()};DB_CLOSE_ON_EXIT=FALSE"
        DriverManager.getConnection(jdbc, "sa", "").use { connection ->
            connection.createStatement().use { it.executeUpdate("DELETE FROM app_metadata WHERE metadata_key = 'defense_backfill_v1'") }
        }
        val migrated = GameAnalysisRepository(directory)
        assertEquals(1, migrated.countVerifiedPuzzles())
        assertEquals(result.puzzles.single(), migrated.loadPuzzles().single())
        assertTrue(migrated.loadInsights().any { it.kind == PuzzleKind.AVOID_MATE.name })
        assertEquals(result.positions.size, migrated.countPositions(game.id))
        assertEquals(1, GameAnalysisRepository(directory).countPuzzles(game.id))
    }

    @Test fun `defenses round trip through a disposable PostgreSQL catalog`() {
        val url = System.getenv("CHESSBLITZ_TEST_POSTGRES_URL")
        assumeTrue(!url.isNullOrBlank())
        val pg = PostgresConfig.from(mapOf("POSTGRES_URL" to url!!))!!
        val repo = GameAnalysisRepository(directory, pg)
        val result = analysis()
        val unique = game.copy(id = UUID.randomUUID().toString())
        val puzzle = result.puzzles.single().copy(id = "${unique.id}|${position.ply}|AVOID_MATE", gameId = unique.id)
        try {
            repo.save(result.copy(game = unique, positions = result.positions.map { it.copy(gameId = unique.id) },
                puzzles = listOf(puzzle)))
            val stored = repo.loadPuzzles().single { it.gameId == unique.id }
            assertEquals(puzzle, stored)
            assertEquals(puzzle.goodMoves, stored.goodMoves)
            assertTrue(stored.isVerifiedPuzzle())
        } finally {
            pg.connect().use { connection ->
                connection.prepareStatement("DELETE FROM chessblitz.source_games WHERE game_id = ?").use {
                    it.setString(1, unique.id)
                    it.executeUpdate()
                }
            }
        }
    }

    @Test fun `settings filters and seed persist and round order is reproducible`() {
        val defense = analysis().puzzles.single()
        val mate = Puzzle("mate", "game", "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4",
            "h5f7", PuzzleKind.FOUND_MATE, 6, 1, "win", "bob", game.url, "Mate", mateIn = 1)
        val mateTwo = Puzzle("mate2", "game2", "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1",
            "b6a6", PuzzleKind.MISSED_MATE, 0, 1, "win", "bob", game.url, "Mate",
            solutionLine = listOf("b6a6", "a8b8", "a6b7"), mateIn = 2)
        val list = listOf(defense, mate, mateTwo)
        assertEquals(listOf(defense, mateTwo), PuzzleSelection.eligible(list, setOf(PuzzleFilter.MATE_IN_ONE)))
        assertEquals(listOf(mate), PuzzleSelection.eligible(list, setOf(PuzzleFilter.MATE_IN_TWO, PuzzleFilter.AVOID_MATE)))
        assertEquals(listOf(defense, mateTwo), PuzzleSelection.eligible(list, setOf(PuzzleFilter.FOUND_MATE)))
        assertEquals(listOf(defense, mate), PuzzleSelection.eligible(list, setOf(PuzzleFilter.MISSED_MATE)))
        val all = (0..20).map { mate.copy(id = "mate-$it") } + defense + mateTwo
        fun order(seed: Long, items: List<Puzzle>) = PuzzleSelection.round(items, emptySet(), seed, emptyList(), emptyList(), 20)
        assertEquals(order(42, all), order(42, all.reversed()))
        assertFalse(order(42, all) == order(43, all))
        val state = PersistentState(roundSeed = 42, excludedPuzzleTypes = setOf(PuzzleFilter.MATE_IN_ONE), puzzles = list)
        val store = LocalStore(directory)
        store.save(state)
        assertEquals(state, store.load())
    }
}
