package com.chessblitz

import com.chessblitz.domain.ChessPosition
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.*

class TacticalConditionsTest {
    @TempDir lateinit var directory: Path

    private data class Case(val kind: PuzzleKind, val fen: String, val move: String, val original: String? = null)
    private val cases = listOf(
        Case(PuzzleKind.FORK, "8/2r3k1/8/8/3N4/8/8/K7 w - - 0 1", "d4e6"),
        Case(PuzzleKind.PIN, "8/4k3/5n2/8/8/8/8/K1B5 w - - 0 1", "c1g5"),
        Case(PuzzleKind.SKEWER, "4q3/8/4k3/8/8/8/8/R6K w - - 0 1", "a1e1"),
        Case(PuzzleKind.DISCOVERED_ATTACK, "n6k/8/8/8/8/N7/8/R6K w - - 0 1", "a3b5"),
        Case(PuzzleKind.DISCOVERED_CHECK, "4k3/8/8/8/4B3/8/8/K3R3 w - - 0 1", "e4f5"),
        Case(PuzzleKind.DOUBLE_CHECK, "4k3/8/8/8/4B3/8/8/K3R3 w - - 0 1", "e4c6"),
        Case(PuzzleKind.FORCED_DRAW, "8/8/8/8/3r4/2B1k3/8/4K3 w - - 0 1", "c3d4"),
        Case(PuzzleKind.AVOID_STALEMATE, "k7/8/1QK5/8/8/8/8/8 w - - 0 1", "b6b7", "b6c7"),
    )

    @Test fun `each new condition is verified and every qualifying move solves not just the saved solution`() {
        for (case in cases) {
            val answers = TacticalPuzzleVerifier.goodMoves(case.fen, case.kind, case.original)
            assertTrue(case.move in answers, "${case.kind}: $answers")
            val puzzle = Puzzle("p", "g", case.fen, case.move, case.kind, 0, 1,
                "Draw", "bob", "https://www.chess.com/game/test", TacticalPuzzleVerifier.goal(case.kind), originalMove = case.original)
            assertTrue(puzzle.isVerifiedPuzzle(), case.kind.name)
            assertTrue(PuzzleSelection.eligible(listOf(puzzle), setOf(PuzzleFilter.valueOf(case.kind.name))).isEmpty())
            val round = PuzzleRoundSession(5) { 0L }
            for (move in ChessPosition.fromFen(case.fen).legalMoves()) {
                round.start(listOf(puzzle))
                val result = round.submitMove(move.uci())
                assertEquals(move.uci() in answers, result.moveWasCorrect, "${case.kind} ${move.uci()}")
                assertEquals(if (move.uci() in answers) RoundStatus.SOLVED else RoundStatus.ACTIVE, result.status)
                if (result.status == RoundStatus.SOLVED)
                    assertEquals(result.currentFen, PuzzleMoveReview(puzzle, true, playedLine = result.playedLine).current.fen)
            }
        }
    }

    @Test fun `discovered checks and double checks are different objectives and old pins do not count`() {
        val fen = cases.single { it.kind == PuzzleKind.DOUBLE_CHECK }.fen
        assertTrue("e4f5" in TacticalPuzzleVerifier.goodMoves(fen, PuzzleKind.DISCOVERED_CHECK, null))
        assertFalse("e4f5" in TacticalPuzzleVerifier.goodMoves(fen, PuzzleKind.DOUBLE_CHECK, null))
        assertTrue("e4c6" in TacticalPuzzleVerifier.goodMoves(fen, PuzzleKind.DOUBLE_CHECK, null))
        val alreadyPinned = "4k3/8/4n3/8/8/8/8/K3R3 w - - 0 1"
        assertFalse("e1e2" in TacticalPuzzleVerifier.goodMoves(alreadyPinned, PuzzleKind.PIN, null))
        assertTrue(TacticalPuzzleVerifier.goodMoves("invalid", PuzzleKind.FORK, null).isEmpty())
        // A knight cannot create a new fork by making a non-legal move.
        assertFalse("d4d5" in TacticalPuzzleVerifier.goodMoves(cases.first().fen, PuzzleKind.FORK, null))
    }

    @Test fun `tactical scans test requested conditions without invoking Stockfish and mark negative results too`() {
        val game = forkGame()
        val analyzer = tacticalAnalyzer()
        val result = analyzer.analyzeBothPlayers(game, "alice", setOf(PuzzleCondition.FORK, PuzzleCondition.SKEWER))
        assertEquals(setOf(PuzzleCondition.FORK, PuzzleCondition.SKEWER), result.testedConditions)
        assertEquals(PgnPositions.positions(game.pgn).size, result.positions.size)
        assertTrue(result.puzzles.any { it.kind == PuzzleKind.FORK })
        assertTrue(result.puzzles.none { it.kind == PuzzleKind.SKEWER })
        assertTrue(result.puzzles.all(Puzzle::isVerifiedPuzzle))
        assertFailsWith<IllegalArgumentException> {
            analyzer.analyzeBothPlayers(game.copy(pgn = game.pgn.replace("Ne6+", "NotAMove")), "alice", setOf(PuzzleCondition.FORK))
        }
    }

    @Test fun `incremental importer revisits DB only PGN tests only missing conditions and keeps older puzzles`() {
        val repo = GameAnalysisRepository(directory)
        val game = forkGame()
        val analyzer = tacticalAnalyzer()
        val initial = analyzer.analyzeBothPlayers(game, conditions = setOf(PuzzleCondition.FORK))
        assertEquals(1, repo.save(initial))
        assertEquals(setOf(PuzzleCondition.FORK), repo.testedConditions(game.id))
        assertEquals(0, repo.save(initial))
        assertEquals(setOf(PuzzleCondition.FORK), repo.testedConditions(game.id))
        val calls = mutableListOf<Set<PuzzleCondition>>()
        val required = setOf(PuzzleCondition.FORK, PuzzleCondition.PIN, PuzzleCondition.SKEWER)
        val builder = PuzzleDatabaseBuilder(repo, { _, _ -> emptySequence() },
            { stored, player, missing ->
                assertEquals(game, stored)
                calls += missing
                analyzer.analyzeBothPlayers(stored, player, missing)
            }, requiredConditions = required)
        val result = builder.build(PuzzleBuildOptions(), listOf("alice"), emptyList(), 42)
        assertEquals(1, result.analyzed)
        assertEquals(listOf(setOf(PuzzleCondition.PIN, PuzzleCondition.SKEWER)), calls)
        assertEquals(required, repo.testedConditions(game.id))
        assertTrue(repo.loadPuzzles().containsAll(initial.puzzles))
        assertEquals(repo.loadPuzzles().count(Puzzle::isVerifiedPuzzle), repo.countVerifiedPuzzles())
        assertTrue(repo.loadPendingGames(required).isEmpty())
        assertEquals(0, builder.build(PuzzleBuildOptions(), listOf("alice"), emptyList(), 42).analyzed)
        assertEquals(1, calls.size)
        assertEquals(required, GameAnalysisRepository(directory).testedConditions(game.id))
        // A failed write cannot leave a condition marked complete.
        val bad = initial.copy(puzzles = initial.puzzles.map { it.copy(id = "bad", ply = 99) },
            testedConditions = setOf(PuzzleCondition.FORCED_DRAW))
        assertFails { repo.save(bad) }
        assertEquals(required, repo.testedConditions(game.id))
        assertTrue(repo.loadPuzzles().containsAll(initial.puzzles))
    }

    @Test fun `legacy v3 catalog migration records only previous mate checks without deleting puzzles`() {
        val game = ChessGame("old-game", "https://www.chess.com/game/test",
            "1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0",
            1700000000, "alice", "bob", "win", "checkmated", "blitz")
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int) = if (fen == PgnPositions.positions(game.pgn).last().fen)
                EngineResult("h5f7", mateIn = 1, principalVariation = listOf("h5f7")) else EngineResult("e2e4", centipawns = 0)
        }
        val repo = GameAnalysisRepository(directory)
        val result = PuzzleAnalyzer(engine, includeFoundMates = true).analyzeBothPlayers(game, conditions = PuzzleCondition.legacy)
        repo.save(result)
        val preserved = repo.loadPuzzles()
        assertTrue(preserved.isNotEmpty())
        val jdbc = "jdbc:h2:file:${directory.resolve("game-analysis").toAbsolutePath()};DB_CLOSE_ON_EXIT=FALSE"
        DriverManager.getConnection(jdbc, "sa", "").use { connection ->
            connection.createStatement().use {
                it.executeUpdate("DELETE FROM app_metadata WHERE metadata_key = 'condition_tracking_v1'")
                it.execute("ALTER TABLE source_games DROP COLUMN tested_conditions")
            }
        }
        val migrated = GameAnalysisRepository(directory)
        assertEquals(PuzzleCondition.legacy, migrated.testedConditions(game.id))
        assertEquals(preserved, migrated.loadPuzzles())
        assertEquals(listOf(game), migrated.loadPendingGames())
    }

    @Test fun `PostgreSQL merges condition sets and preserves previously stored tactics`() {
        val url = System.getenv("CHESSBLITZ_TEST_POSTGRES_URL")
        assumeTrue(!url.isNullOrBlank())
        val pg = PostgresConfig.from(mapOf("POSTGRES_URL" to url!!))!!
        val repo = GameAnalysisRepository(directory, pg)
        val game = forkGame().copy(id = UUID.randomUUID().toString())
        try {
            val analyzer = tacticalAnalyzer()
            val first = analyzer.analyzeBothPlayers(game, conditions = setOf(PuzzleCondition.FORK))
            repo.save(first)
            val second = analyzer.analyzeBothPlayers(game, conditions = setOf(PuzzleCondition.PIN))
            repo.save(second)
            assertEquals(setOf(PuzzleCondition.FORK, PuzzleCondition.PIN), repo.testedConditions(game.id))
            assertTrue(repo.loadPuzzles().containsAll(first.puzzles))
        } finally {
            pg.connect().use { connection ->
                connection.prepareStatement("DELETE FROM chessblitz.source_games WHERE game_id = ?").use {
                    it.setString(1, game.id); it.executeUpdate()
                }
            }
        }
    }

    private fun forkGame() = ChessGame("fork-game", "https://www.chess.com/game/fork-game",
        "[SetUp \"1\"]\n[FEN \"${cases.first().fen}\"]\n\n1. Ne6+ *",
        1700000000, "alice", "bob", "win", "resigned", "blitz")

    private fun tacticalAnalyzer() = PuzzleAnalyzer(object : AnalysisEngine {
        override fun analyze(fen: String, depth: Int): EngineResult = error("Stockfish should not run for already tested mate conditions")
    }, includeFoundMates = true)
}
