package com.chessblitz

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFails

class PuzzleDatabaseBuilderTest {
    @TempDir lateinit var directory: Path

    @Test fun `options accept a total larger than the round size and normalize usernames`() {
        assertEquals(PuzzleBuildOptions(), PuzzleBuildOptions.parse(emptyArray()))
        assertEquals(PuzzleBuildOptions(), PuzzleBuildOptions.parse(arrayOf("--target", "all")))
        assertEquals(
            PuzzleBuildOptions(500, listOf("alice", "bob"), 5),
            PuzzleBuildOptions.parse(arrayOf("--target", "500", "--usernames", "@Alice,bob", "--samples", "5")),
        )
        assertFails { PuzzleBuildOptions.parse(arrayOf("--target", "0")) }
        assertFails { PuzzleBuildOptions.parse(arrayOf("--samples", "0")) }
        assertFails { PuzzleBuildOptions.parse(arrayOf("--usernames", "")) }
        assertFails { PuzzleBuildOptions.parse(arrayOf("--bogus", "1")) }
        assertTrue(PuzzleBuildOptions.parse(arrayOf("--repair-replay")).repairReplay)
        assertEquals(PuzzleBuildOptions(target = 500, repairReplay = true),
            PuzzleBuildOptions.parse(arrayOf("--repair-replay", "--target", "500")))
        assertFails { PuzzleBuildOptions.parse(arrayOf("--repair-replay", "--repair-replay")) }
    }

    @Test fun `build scans both players persists puzzles and resumes without importing already analyzed games`() {
        val repo = GameAnalysisRepository(directory)
        val game = game("first")
        val builder = PuzzleDatabaseBuilder(
            repo,
            fetchGames = { _, _ -> error("Already have enough cached games") },
            analyzeGame = { game, player, missing -> analyze(game, player, missing) },
            requiredConditions = PuzzleCondition.legacy,
        )
        val first = builder.build(PuzzleBuildOptions(1), listOf("alice"), listOf(game), 42)
        assertTrue(first.complete)
        assertEquals(1, first.analyzed)
        assertEquals(PgnPositions.positions(game.pgn).size, repo.countPositions(game.id))
        assertEquals(2, repo.countVerifiedPuzzles())
        assertEquals(setOf(PuzzleKind.FOUND_MATE, PuzzleKind.AVOID_MATE), repo.loadPuzzles().map(Puzzle::kind).toSet())

        val resumed = builder.build(PuzzleBuildOptions(2), listOf("alice"), emptyList(), 42)
        assertTrue(resumed.complete)
        assertEquals(0, resumed.analyzed)

        val next = game("second")
        val calls = mutableListOf<Pair<String, Long>>()
        val secondBuilder = PuzzleDatabaseBuilder(
            repo,
            fetchGames = { source, seed -> calls.add(source to seed); sequenceOf(listOf(game, next, next)) },
            analyzeGame = { sourceGame, user, missing ->
                assertEquals(next.id, sourceGame.id)
                analyze(sourceGame, user, missing)
            },
            requiredConditions = PuzzleCondition.legacy,
        )
        val second = secondBuilder.build(PuzzleBuildOptions(3), listOf("alice"), listOf(game), 42)
        assertTrue(second.complete)
        assertEquals(1, second.analyzed)
        assertEquals(listOf("alice" to 42L), calls)
        assertEquals(4, repo.countVerifiedPuzzles())
    }

    @Test fun `unreachable target retains committed games and attempts another source`() {
        val repo = GameAnalysisRepository(directory)
        val game = game("only")
        val calls = mutableListOf<Pair<String, Long>>()
        val builder = PuzzleDatabaseBuilder(
            repo,
            fetchGames = { user, seed ->
                calls.add(user to seed)
                if (user == "unavailable") error("archive unavailable") else sequenceOf(listOf(game))
            },
            analyzeGame = { game, player, missing -> analyze(game, player, missing) },
            requiredConditions = PuzzleCondition.legacy,
        )
        val result = builder.build(PuzzleBuildOptions(3, samples = 2), listOf("unavailable", "alice"), emptyList(), 7)
        assertFalse(result.complete)
        assertEquals(1, result.analyzed)
        assertEquals(listOf("unavailable" to 7L, "alice" to 7L, "unavailable" to 8L, "alice" to 8L), calls)
        assertEquals(2, GameAnalysisRepository(directory).countVerifiedPuzzles())
    }

    @Test fun `unlimited default continues across batches and sources beyond a round size`() {
        val repo = GameAnalysisRepository(directory)
        val games = (1..24).map { game("game-$it") }
        val calls = mutableListOf<String>()
        val result = PuzzleDatabaseBuilder(repo,
            fetchGames = { user, _ ->
                calls += user
                if (user == "alice") sequenceOf(games.take(12), games.drop(12).take(5))
                else sequenceOf(games.drop(17), games.take(2))
            },
            analyzeGame = { game, player, missing -> analyze(game, player, missing) },
            requiredConditions = PuzzleCondition.legacy,
        ).build(PuzzleBuildOptions(), listOf("alice", "bob"), emptyList(), 42)
        assertTrue(result.complete)
        assertEquals(48, result.verified)
        assertEquals(24, result.analyzed)
        assertEquals(listOf("alice", "bob"), calls)
        assertEquals(48, repo.loadPuzzles().size)
    }

    @Test fun `catalog loading works past the old 5000 puzzle ceiling`() {
        val repo = GameAnalysisRepository(directory)
        val result = analyze(game("large"), "alice")
        val puzzle = result.puzzles.single { it.kind == PuzzleKind.FOUND_MATE }
        val position = result.positions.single { it.ply == puzzle.ply }.copy(insightKind = null)
        // Distinct database plies/IDs reproduce the former listing boundary without
        // needing thousands of separate transactions or live archive downloads.
        val positions = (1..5001).map { position.copy(ply = it) }
        val puzzles = (1..5001).map { puzzle.copy(id = "puzzle-$it", ply = it) }
        repo.save(result.copy(positions = positions, puzzles = puzzles))
        assertEquals(5001, repo.loadPuzzles().size)
        assertEquals(5001, repo.loadPuzzles(limit = 5001).size)
        assertEquals(2, repo.loadPuzzles(limit = 2).size)
    }

    @Test fun `loading cached games for the task does not rewrite legacy JSON`() {
        val path = directory.resolve("chessblitz.json")
        val json = """{"puzzleRulesVersion": 1, "oldField": true, "preferredUsernames": ["alice"]}"""
        Files.writeString(path, json)
        assertEquals(listOf("alice"), LocalStore(directory).load(readOnly = true).preferredUsernames)
        assertEquals(json, Files.readString(path))
        assertEquals(1L, Files.list(directory).use { it.count() })
    }

    @Test fun `exhausted engine retry saves pending PGN continues other games and resumes only missing conditions`() {
        val repo = GameAnalysisRepository(directory)
        val slow = game("slow")
        val fast = game("fast")
        val required = PuzzleCondition.legacy + PuzzleCondition.FORK
        val scanCalls = mutableListOf<Pair<String, Set<PuzzleCondition>>>()
        val failures = mutableListOf<String>()
        val first = PuzzleDatabaseBuilder(repo,
            fetchGames = { _, _ -> sequenceOf(listOf(slow, fast, slow)) },
            analyzeGame = { source, user, conditions ->
                scanCalls += source.id to conditions
                if (source.id == slow.id && conditions.any { it in PuzzleCondition.legacy })
                    throw StockfishSearchException("timed out at depth 14")
                analyze(source, user, conditions)
            },
            requiredConditions = required,
            onFailure = { context, error -> failures += "$context: ${error.message}" },
        ).build(PuzzleBuildOptions(), listOf("alice"), emptyList(), 42)
        assertFalse(first.complete)
        assertEquals(1, first.pending)
        assertEquals(1, failures.size)
        assertContains(failures.single(), "timed out at depth 14")
        assertEquals(slow.pgn, repo.loadGamePgn(slow.id))
        assertEquals(setOf(PuzzleCondition.FORK), repo.testedConditions(slow.id))
        assertEquals(required, repo.testedConditions(fast.id))
        assertEquals(listOf(slow.id to required, slow.id to setOf(PuzzleCondition.FORK), fast.id to required), scanCalls)
        val resumedCalls = mutableListOf<Set<PuzzleCondition>>()
        val resumed = PuzzleDatabaseBuilder(repo,
            fetchGames = { _, _ -> emptySequence() },
            analyzeGame = { source, user, conditions ->
                assertEquals(slow.id, source.id)
                resumedCalls += conditions
                analyze(source, user, conditions)
            },
            requiredConditions = required,
        ).build(PuzzleBuildOptions(), listOf("alice"), emptyList(), 42)
        assertTrue(resumed.complete)
        assertEquals(listOf(PuzzleCondition.legacy), resumedCalls)
        assertEquals(required, repo.testedConditions(slow.id))
    }

    @Test fun `engine only failed game is persisted with no completed conditions`() {
        val repo = GameAnalysisRepository(directory)
        val slow = game("slow")
        val result = PuzzleDatabaseBuilder(repo,
            fetchGames = { _, _ -> sequenceOf(listOf(slow)) },
            analyzeGame = { _, _, _ -> throw StockfishSearchException("timed out") },
            requiredConditions = PuzzleCondition.legacy,
        ).build(PuzzleBuildOptions(), listOf("alice"), emptyList(), 42)
        assertFalse(result.complete)
        assertEquals(1, result.pending)
        assertEquals(slow.pgn, repo.loadGamePgn(slow.id))
        assertEquals(emptySet(), repo.testedConditions(slow.id))
        assertEquals(listOf(slow.id), repo.loadPendingGames().map(ChessGame::id))
    }

    @Test fun `opt in replay repair requeues only mismatched saved games and resumes from the retained PGN`() {
        val repo = GameAnalysisRepository(directory)
        val fen = "r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1"
        val pgn = "[SetUp \"1\"]\n[FEN \"$fen\"]\n\n1. O-O *"
        val bad = game("bad-castle").copy(pgn = pgn)
        val good = game("good-castle").copy(pgn = pgn)
        val unreplayable = game("invalid-castle").copy(pgn = pgn.replace("O-O *", "O-O Bogus *"))
        val required = setOf(PuzzleCondition.FORK)
        fun stored(game: ChessGame, move: String): GameAnalysisResult {
            val record = PositionAnalysisRecord(game.id, 0, fen, move, 0.0, 0.0, move,
                emptyList(), null, null, null, null, 0)
            val puzzle = Puzzle("${game.id}|0|FORK", game.id, fen, "e1g1", PuzzleKind.FORK,
                0, game.endTime, "Won", "bob", game.url, "Historical test fixture", originalMove = move)
            return GameAnalysisResult(game, "alice", listOf(record), listOf(puzzle), required)
        }
        repo.save(stored(bad, "h1g1"))
        repo.save(stored(good, "e1g1"))
        repo.save(stored(unreplayable, "h1g1"))
        val logs = mutableListOf<String>()
        assertEquals(1, repo.repairCastlingReplay(logs::add))
        assertTrue(logs.any { it.contains("bad-castle") && it.contains("ply 1") })
        assertTrue(logs.any { it.contains("invalid-castle") && it.contains("left untouched") })
        assertEquals(bad.pgn, repo.loadGamePgn(bad.id))
        assertEquals(0, repo.countPositions(bad.id))
        assertEquals(0, repo.countPuzzles(bad.id))
        assertEquals(emptySet(), repo.testedConditions(bad.id))
        for (unchanged in listOf(good, unreplayable)) {
            assertEquals(1, repo.countPositions(unchanged.id))
            assertEquals(1, repo.countPuzzles(unchanged.id))
            assertEquals(required, repo.testedConditions(unchanged.id))
        }
        assertEquals(0, repo.repairCastlingReplay())
        val analyzed = mutableListOf<String>()
        val builder = PuzzleDatabaseBuilder(repo, { _, _ -> emptySequence() },
            { source, player, conditions ->
                analyzed += source.id
                assertEquals(bad.id, source.id)
                val result = PuzzleAnalyzer(object : AnalysisEngine {
                    override fun analyze(fen: String, depth: Int): EngineResult = error("No engine needed")
                }).analyzeBothPlayers(source, player, conditions)
                assertEquals("e1g1", result.positions.single().playedMove)
                result
            },
            requiredConditions = required,
        )
        val result = builder.build(PuzzleBuildOptions(repairReplay = true), listOf("alice"), emptyList(), 42)
        assertTrue(result.complete)
        assertEquals(listOf(bad.id), analyzed)
        assertEquals(required, repo.testedConditions(bad.id))
        assertEquals(1, repo.countPositions(bad.id))
    }

    @Test fun `unsupported variant cached games are skipped without marking tested or reporting import failure`() {
        val repo = GameAnalysisRepository(directory)
        val variation = game("variant").copy(pgn = "[Variant \"Chess960\"]\n1. e4 *")
        val logs = mutableListOf<String>()
        val result = PuzzleDatabaseBuilder(repo, { _, _ -> sequenceOf(listOf(variation)) },
            { _, _, _ -> error("A nonstandard game must not reach the engine") },
            log = logs::add,
        ).build(PuzzleBuildOptions(), listOf("alice"), listOf(variation), 42)
        assertTrue(result.complete)
        assertEquals(0, result.analyzed)
        assertEquals(emptySet(), repo.testedConditions(variation.id))
        assertTrue(logs.any { it.contains("Skipping unsupported chess variant") })
    }

    private fun game(id: String) = ChessGame(
        id, "https://www.chess.com/game/$id",
        "1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. Qxf7# 1-0",
        1700000000, "alice", "bob", "win", "checkmated", "blitz",
    )

    private fun analyze(game: ChessGame, username: String, conditions: Set<PuzzleCondition> = PuzzleCondition.legacy): GameAnalysisResult {
        val targetFen = PgnPositions.positions(game.pgn).last().fen
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult =
                if (fen == targetFen) EngineResult("h5f7", mateIn = 1, principalVariation = listOf("h5f7"))
                else EngineResult("e2e4", centipawns = 0)
        }
        return PuzzleAnalyzer(engine, includeFoundMates = true).analyzeBothPlayers(game, username, conditions)
    }
}
