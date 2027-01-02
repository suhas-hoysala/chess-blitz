package com.chessblitz

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

data class StoredGameInsight(
    val gameId: String,
    val gameUrl: String,
    val playedAt: Long,
    val opponent: String,
    val kind: String,
    val ply: Int,
    val playedMove: String,
    val bestMove: String,
    val evaluationSwingCp: Int,
    val verifiedDepth: Int?,
    val description: String,
)

class GameAnalysisRepository(dataDirectory: Path, private val postgres: PostgresConfig? = null) {
    private val databasePath = dataDirectory.resolve("game-analysis")
    private val jdbcUrl: String

    init {
        Files.createDirectories(dataDirectory)
        jdbcUrl = "jdbc:h2:file:${databasePath.toAbsolutePath().normalize()};DB_CLOSE_ON_EXIT=FALSE"
        if (postgres != null) postgres.connect().use { connection ->
            connection.createStatement().use { it.execute("CREATE SCHEMA IF NOT EXISTS chessblitz") }
        }
        initialize()
        backfillDefensePuzzles()
    }

    /** Add completed condition results atomically; never erase another condition's puzzles. */
    @Synchronized
    fun save(result: GameAnalysisResult): Int = connection().use { connection ->
        connection.autoCommit = false
        try {
            saveGame(connection, result.game, result.username)
            // Upserting the source row locks it for this transaction, including other importers.
            val existingKeys = connection.prepareStatement("SELECT tested_conditions FROM source_games WHERE game_id = ? FOR UPDATE").use {
                it.setString(1, result.game.id)
                it.executeQuery().use { rows -> check(rows.next()); PuzzleCondition.decode(rows.getString(1)) }
            }
            val existingPlies = connection.prepareStatement("SELECT ply FROM position_analysis WHERE game_id = ?").use {
                it.setString(1, result.game.id)
                it.executeQuery().use { rows -> buildSet { while (rows.next()) add(rows.getInt(1)) } }
            }
            val refreshEvaluations = result.testedConditions.any { it in PuzzleCondition.legacy } || result.testedConditions.isEmpty()
            result.positions.filter { it.ply !in existingPlies || refreshEvaluations }.forEach { savePosition(connection, it) }
            val puzzleIds = idsForGame(connection, "generated_puzzles", "puzzle_id", result.game.id).toMutableSet()
            val insightIds = idsForGame(connection, "puzzle_insights", "insight_id", result.game.id).toMutableSet()
            var added = 0
            for (puzzle in result.puzzles) {
                if (puzzleIds.add(puzzle.id)) {
                    savePuzzle(connection, puzzle)
                    added++
                }
            }
            val records = result.positions.associateBy(PositionAnalysisRecord::ply)
            for (puzzle in result.puzzles) {
                val record = records[puzzle.ply] ?: continue
                val kind = puzzle.kind
                val id = puzzleId(result.game.id, record.ply, kind)
                if (insightIds.add(id)) {
                    val tactic = PuzzleCondition.forKind(kind) != null
                    saveInsight(connection, result.game, if (tactic) record.copy(confirmedBestMove = puzzle.solutionUci) else record,
                        kind.name, if (tactic) puzzle.explanation else insightDescription(kind), puzzle.id)
                }
            }
            for (record in result.positions) {
                if (record.insightKind == null && record.evaluationSwingCp >= SIGNIFICANT_SWING_CP &&
                    insightIds.add("${result.game.id}|${record.ply}|LARGE_EVALUATION_SWING")) {
                    saveInsight(connection, result.game, record, "LARGE_EVALUATION_SWING",
                        "Candidate move changed the shallow evaluation by ${record.evaluationSwingCp} centipawns; no qualifying puzzle was confirmed.", null)
                }
            }
            val keys = existingKeys + result.testedConditions.map(PuzzleCondition::key)
            connection.prepareStatement("UPDATE source_games SET tested_conditions = ? WHERE game_id = ?").use {
                it.setString(1, PuzzleCondition.encode(keys))
                it.setString(2, result.game.id)
                it.executeUpdate()
            }
            connection.commit()
            added
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
    }

    private fun idsForGame(connection: Connection, table: String, column: String, gameId: String): Set<String> =
        connection.prepareStatement("SELECT $column FROM $table WHERE game_id = ?").use {
            it.setString(1, gameId)
            it.executeQuery().use { rows -> buildSet { while (rows.next()) add(rows.getString(1)) } }
        }

    @Synchronized
    fun loadInsights(limit: Int = 500): List<StoredGameInsight> =
        connection().use { connection ->
            connection.prepareStatement(
                """
                SELECT i.game_id, g.game_url, g.played_at,
                       CASE WHEN a.fen LIKE '% w %' THEN g.black WHEN a.fen LIKE '% b %' THEN g.white
                            WHEN LOWER(g.white) = LOWER(g.username) THEN g.black ELSE g.white END AS opponent,
                       i.insight_kind, i.ply, i.played_move, COALESCE(i.best_move, '') AS best_move,
                       i.evaluation_swing_cp, i.verified_depth, i.description
                FROM puzzle_insights i
                JOIN source_games g ON g.game_id = i.game_id
                JOIN position_analysis a ON a.game_id = i.game_id AND a.ply = i.ply
                ORDER BY g.played_at DESC, i.ply
                LIMIT ?
                """.trimIndent(),
            ).use { statement ->
                statement.setInt(1, limit.coerceIn(1, 5000))
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            add(
                                StoredGameInsight(
                                    gameId = rows.getString("game_id"),
                                    gameUrl = rows.getString("game_url"),
                                    playedAt = rows.getLong("played_at"),
                                    opponent = rows.getString("opponent"),
                                    kind = rows.getString("insight_kind"),
                                    ply = rows.getInt("ply"),
                                    playedMove = rows.getString("played_move"),
                                    bestMove = rows.getString("best_move"),
                                    evaluationSwingCp = rows.getInt("evaluation_swing_cp"),
                                    verifiedDepth = rows.getObject("verified_depth") as? Int,
                                    description = rows.getString("description"),
                                ),
                            )
                        }
                    }
                }
            }
        }

    @Synchronized
    fun loadPuzzles(limit: Int? = null, preferredUsernames: List<String> = emptyList()): List<Puzzle> = connection().use { connection ->
        val names = preferredUsernames.map(String::lowercase).distinct().take(20)
        val placeholders = names.joinToString(",") { "?" }
        val priority = if (names.isEmpty()) "" else
            "CASE WHEN LOWER(g.white) IN ($placeholders) OR LOWER(g.black) IN ($placeholders) THEN 0 ELSE 1 END,"
        val limitClause = if (limit == null) "" else " LIMIT ?"
        connection.prepareStatement(
            """SELECT p.*, g.white, g.black, g.time_class, a.played_move
               FROM generated_puzzles p JOIN source_games g ON g.game_id = p.game_id
               JOIN position_analysis a ON a.game_id = p.game_id AND a.ply = p.ply
               ORDER BY $priority p.played_at DESC, p.puzzle_id$limitClause""",
        ).use { statement ->
            (names + names).forEachIndexed { index, name -> statement.setString(index + 1, name) }
            if (limit != null) statement.setInt(names.size * 2 + 1, limit.coerceAtLeast(1))
            statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        val solution = rows.getString("solution_uci")
                        val line = rows.getString("solution_line").split(Regex("\\s+")).filter(String::isNotBlank)
                        add(Puzzle(
                            id = rows.getString("puzzle_id"), gameId = rows.getString("game_id"),
                            fen = rows.getString("fen"), solutionUci = solution,
                            kind = PuzzleKind.valueOf(rows.getString("puzzle_kind")),
                            ply = rows.getInt("ply"), playedAt = rows.getLong("played_at"),
                            result = rows.getString("result"), opponent = rows.getString("opponent"),
                            gameUrl = rows.getString("game_url"), explanation = rows.getString("explanation"),
                            solutionLine = line.ifEmpty { listOf(solution) }, mateIn = rows.getObject("mate_in") as? Int,
                            whitePlayer = rows.getString("white"), blackPlayer = rows.getString("black"),
                            timeClass = rows.getString("time_class"), originalMove = rows.getString("played_move"),
                        ))
                    }
                }
            }
        }
    }

    /** Count the full verified catalog, rather than the bounded public/UI listing. */
    @Synchronized
    fun countVerifiedPuzzles(): Int = connection().use { connection ->
        connection.prepareStatement(
            """SELECT p.fen, p.solution_uci, p.solution_line, p.mate_in, p.puzzle_kind, a.played_move
               FROM generated_puzzles p
               JOIN position_analysis a ON a.game_id = p.game_id AND a.ply = p.ply
               WHERE (p.puzzle_kind IN ('MISSED_MATE', 'FOUND_MATE') AND p.mate_in IN (1, 2))
                  OR (p.puzzle_kind IN ('AVOID_MATE', 'AVOID_STALEMATE', 'FORK', 'PIN', 'SKEWER',
                      'DISCOVERED_ATTACK', 'DISCOVERED_CHECK', 'DOUBLE_CHECK', 'FORCED_DRAW') AND p.mate_in IS NULL)"""
        ).use { statement ->
            statement.executeQuery().use { rows ->
                var count = 0
                while (rows.next()) {
                    val solution = rows.getString("solution_uci")
                    val line = rows.getString("solution_line").split(Regex("\\s+")).filter(String::isNotBlank)
                    val moves = line.ifEmpty { listOf(solution) }
                    val valid = if (rows.getString("puzzle_kind") == "AVOID_MATE") {
                        moves == listOf(solution) &&
                            DefensePuzzleVerifier.safeMoves(rows.getString("fen"), rows.getString("played_move"))
                                .any { it.equals(solution, true) }
                    } else if (PuzzleCondition.forKind(PuzzleKind.valueOf(rows.getString("puzzle_kind"))) != null) {
                        moves == listOf(solution) && TacticalPuzzleVerifier.goodMoves(rows.getString("fen"),
                            PuzzleKind.valueOf(rows.getString("puzzle_kind")), rows.getString("played_move")).any { it.equals(solution, true) }
                    } else {
                        moves.first().equals(solution, true) &&
                            MatePuzzleVerifier.verifies(rows.getString("fen"), moves, rows.getInt("mate_in"))
                    }
                    if (valid) count++
                }
                count
            }
        }
    }

    @Synchronized
    fun testedConditions(gameId: String): Set<PuzzleCondition> = connection().use { connection ->
        connection.prepareStatement("SELECT tested_conditions FROM source_games WHERE game_id = ?").use {
            it.setString(1, gameId)
            it.executeQuery().use { rows -> if (rows.next()) PuzzleCondition.completed(rows.getString(1)) else emptySet() }
        }
    }

    @Synchronized
    fun loadAnalyzedGameIds(required: Set<PuzzleCondition> = PuzzleCondition.all): Set<String> = connection().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT game_id, tested_conditions FROM source_games WHERE pgn IS NOT NULL").use { rows ->
                buildSet {
                    while (rows.next()) if (PuzzleCondition.completed(rows.getString(2)).containsAll(required)) add(rows.getString(1))
                }
            }
        }
    }

    /** Load stored PGNs that still need work, even if absent from the local JSON cache. */
    @Synchronized
    fun loadPendingGames(required: Set<PuzzleCondition> = PuzzleCondition.all): List<ChessGame> = connection().use { connection ->
        if (required.isEmpty()) return@use emptyList()
        val conditions = required.sortedBy { it.name }
        val predicate = conditions.joinToString(" OR ") { "tested_conditions NOT LIKE ? ESCAPE '!'" }
        connection.prepareStatement("SELECT * FROM source_games WHERE pgn IS NOT NULL AND ($predicate)").use { query ->
            conditions.forEachIndexed { index, condition -> query.setString(index + 1, "%|${condition.key.replace("_", "!_")}|%") }
            query.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) add(ChessGame(rows.getString("game_id"), rows.getString("game_url"),
                        rows.getString("pgn"), rows.getLong("played_at"), rows.getString("white"), rows.getString("black"),
                        rows.getString("white_result"), rows.getString("black_result"), rows.getString("time_class")))
                }
            }
        }
    }

    /**
     * Opt-in repair of historical analyses produced by the old castling decoder.
     * Compare persisted positions with a complete corrected replay before removing
     * any derived rows. Keep the original PGN and every unaffected game.
     */
    @Synchronized
    internal fun repairCastlingReplay(log: (String) -> Unit = {}): Int = connection().use { connection ->
        val candidates = connection.createStatement().use { statement ->
            statement.executeQuery(
                """SELECT g.game_id FROM source_games g
                   WHERE (g.pgn LIKE '%O-O%' OR g.pgn LIKE '%0-0%')
                     AND EXISTS (SELECT 1 FROM position_analysis a WHERE a.game_id = g.game_id)""",
            ).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
        }
        log("Checking ${candidates.size} stored games with castling notation for replay mismatches.")
        connection.autoCommit = false
        var repaired = 0
        var couldNotVerify = 0
        try {
            for (id in candidates) {
                // The same source-row lock used by save() protects this game's derived rows.
                val pgn = connection.prepareStatement("SELECT pgn FROM source_games WHERE game_id = ? FOR UPDATE").use {
                    it.setString(1, id)
                    it.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
                }
                val corrected = try {
                    pgn?.let { PgnPositions.positions(it, strict = true) }?.takeIf { it.isNotEmpty() }
                } catch (e: InvalidGamePgnException) {
                    log("Could not verify stored game $id; left untouched: ${e.message}")
                    null
                }
                if (corrected == null) {
                    couldNotVerify++
                    connection.commit()
                    continue
                }
                val expected = corrected.associateBy(GamePosition::ply)
                val differingPly = connection.prepareStatement(
                    "SELECT ply, fen, played_move FROM position_analysis WHERE game_id = ? ORDER BY ply",
                ).use {
                    it.setString(1, id)
                    it.executeQuery().use { rows ->
                        var first: Int? = null
                        while (rows.next() && first == null) {
                            val ply = rows.getInt("ply")
                            val position = expected[ply]
                            if (position == null || position.fen != rows.getString("fen") ||
                                position.moveUci != rows.getString("played_move")) first = ply
                        }
                        first
                    }
                }
                if (differingPly != null) {
                    for (table in listOf("puzzle_insights", "generated_puzzles", "position_analysis")) {
                        connection.prepareStatement("DELETE FROM $table WHERE game_id = ?").use {
                            it.setString(1, id)
                            it.executeUpdate()
                        }
                    }
                    connection.prepareStatement("UPDATE source_games SET tested_conditions = '' WHERE game_id = ?").use {
                        it.setString(1, id)
                        it.executeUpdate()
                    }
                }
                connection.commit()
                if (differingPly != null) {
                    repaired++
                    log("Requeued $id: stored replay differs at ply ${differingPly + 1}. Source PGN retained; regenerate its derived data.")
                }
            }
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
        log("Replay audit finished: $repaired games requeued, $couldNotVerify could not be verified and were left untouched.")
        repaired
    }

    @Synchronized
    fun countPositions(gameId: String): Int =
        connection().use { connection ->
            connection.prepareStatement("SELECT COUNT(*) FROM position_analysis WHERE game_id = ?").use { statement ->
                statement.setString(1, gameId)
                statement.executeQuery().use { rows -> rows.next(); rows.getInt(1) }
            }
        }

    @Synchronized
    fun countPuzzles(gameId: String): Int =
        connection().use { connection ->
            connection.prepareStatement("SELECT COUNT(*) FROM generated_puzzles WHERE game_id = ?").use { statement ->
                statement.setString(1, gameId)
                statement.executeQuery().use { rows -> rows.next(); rows.getInt(1) }
            }
        }

    @Synchronized
    fun loadPuzzleSolutionLine(puzzleId: String): List<String>? =
        connection().use { connection ->
            connection.prepareStatement("SELECT solution_line FROM generated_puzzles WHERE puzzle_id = ?").use { statement ->
                statement.setString(1, puzzleId)
                statement.executeQuery().use { rows ->
                    if (rows.next()) rows.getString("solution_line").split(Regex("\\s+")).filter(String::isNotBlank)
                    else null
                }
            }
        }

    @Synchronized
    fun loadPuzzleMateIn(puzzleId: String): Int? =
        connection().use { connection ->
            connection.prepareStatement("SELECT mate_in FROM generated_puzzles WHERE puzzle_id = ?").use { statement ->
                statement.setString(1, puzzleId)
                statement.executeQuery().use { rows ->
                    if (rows.next()) rows.getObject("mate_in") as? Int else null
                }
            }
        }

    @Synchronized
    fun loadGamePgn(gameId: String): String? =
        connection().use { connection ->
            connection.prepareStatement("SELECT pgn FROM source_games WHERE game_id = ?").use { statement ->
                statement.setString(1, gameId)
                statement.executeQuery().use { rows -> if (rows.next()) rows.getString("pgn") else null }
            }
        }

    @Synchronized
    fun containsGame(gameId: String): Boolean =
        connection().use { connection ->
            connection.prepareStatement("SELECT 1 FROM source_games WHERE game_id = ?").use { statement ->
                statement.setString(1, gameId)
                statement.executeQuery().use { rows -> rows.next() }
            }
        }

    private fun initialize() {
        connection().use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS source_games (
                        game_id VARCHAR(2048) PRIMARY KEY,
                        game_url VARCHAR(2048) NOT NULL,
                        played_at BIGINT NOT NULL,
                        pgn CLOB NOT NULL,
                        white VARCHAR(256) NOT NULL,
                        black VARCHAR(256) NOT NULL,
                        username VARCHAR(256) NOT NULL,
                        white_result VARCHAR(128) NOT NULL,
                        black_result VARCHAR(128) NOT NULL,
                        time_class VARCHAR(64) NOT NULL,
                        analyzed_at BIGINT NOT NULL,
                        tested_conditions VARCHAR(4096) DEFAULT '' NOT NULL
                    )
                    """.trimIndent().let(::portableSql),
                )
                statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS position_analysis (
                        game_id VARCHAR(2048) NOT NULL,
                        ply INT NOT NULL,
                        fen CLOB NOT NULL,
                        played_move VARCHAR(8) NOT NULL,
                        move_signal_weight DOUBLE PRECISION NOT NULL,
                        candidate_selection_weight DOUBLE PRECISION NOT NULL,
                        shallow_best_move VARCHAR(8) NOT NULL,
                        shallow_principal_variation CLOB NOT NULL,
                        evaluation_before_cp INT,
                        evaluation_before_mate INT,
                        evaluation_after_cp INT,
                        evaluation_after_mate INT,
                        evaluation_swing_cp INT NOT NULL,
                        verified_depth INT,
                        confirmed_best_move VARCHAR(8),
                        confirmed_principal_variation CLOB,
                        confirmed_cp INT,
                        confirmed_mate INT,
                        insight_kind VARCHAR(64),
                        PRIMARY KEY (game_id, ply),
                        FOREIGN KEY (game_id) REFERENCES source_games(game_id) ON DELETE CASCADE
                    )
                    """.trimIndent().let(::portableSql),
                )
                statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS generated_puzzles (
                        puzzle_id VARCHAR(2200) PRIMARY KEY,
                        game_id VARCHAR(2048) NOT NULL,
                        ply INT NOT NULL,
                        fen CLOB NOT NULL,
                        solution_uci VARCHAR(8) NOT NULL,
                        solution_line CLOB DEFAULT '' NOT NULL,
                        mate_in INT,
                        puzzle_kind VARCHAR(64) NOT NULL,
                        played_at BIGINT NOT NULL,
                        result VARCHAR(128) NOT NULL,
                        opponent VARCHAR(256) NOT NULL,
                        game_url VARCHAR(2048) NOT NULL,
                        explanation CLOB NOT NULL,
                        FOREIGN KEY (game_id, ply) REFERENCES position_analysis(game_id, ply) ON DELETE CASCADE
                    )
                    """.trimIndent().let(::portableSql),
                )
                statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS puzzle_insights (
                        insight_id VARCHAR(2200) PRIMARY KEY,
                        game_id VARCHAR(2048) NOT NULL,
                        ply INT NOT NULL,
                        insight_kind VARCHAR(64) NOT NULL,
                        description CLOB NOT NULL,
                        played_move VARCHAR(8) NOT NULL,
                        best_move VARCHAR(8),
                        evaluation_swing_cp INT NOT NULL,
                        verified_depth INT,
                        puzzle_id VARCHAR(2200),
                        created_at BIGINT NOT NULL,
                        FOREIGN KEY (game_id, ply) REFERENCES position_analysis(game_id, ply) ON DELETE CASCADE,
                        FOREIGN KEY (puzzle_id) REFERENCES generated_puzzles(puzzle_id) ON DELETE SET NULL
                    )
                    """.trimIndent().let(::portableSql),
                )
                statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS app_metadata (
                        metadata_key VARCHAR(128) PRIMARY KEY,
                        metadata_value VARCHAR(256) NOT NULL
                    )
                    """.trimIndent().let(::portableSql),
                )
                statement.execute(portableSql("ALTER TABLE source_games ADD COLUMN IF NOT EXISTS pgn CLOB"))
                statement.execute("ALTER TABLE source_games ADD COLUMN IF NOT EXISTS tested_conditions VARCHAR(4096) DEFAULT '' NOT NULL")
                statement.execute(portableSql("ALTER TABLE generated_puzzles ADD COLUMN IF NOT EXISTS solution_line CLOB DEFAULT '' NOT NULL"))
                statement.execute("ALTER TABLE generated_puzzles ADD COLUMN IF NOT EXISTS mate_in INT")
                statement.execute("ALTER TABLE position_analysis ADD COLUMN IF NOT EXISTS candidate_selection_weight DOUBLE PRECISION DEFAULT 1.0 NOT NULL")
                statement.execute(portableSql("ALTER TABLE position_analysis ADD COLUMN IF NOT EXISTS shallow_principal_variation CLOB DEFAULT '' NOT NULL"))
                statement.execute(portableSql("ALTER TABLE position_analysis ADD COLUMN IF NOT EXISTS confirmed_principal_variation CLOB"))
                statement.execute("CREATE INDEX IF NOT EXISTS idx_position_analysis_game ON position_analysis(game_id)")
                statement.execute("CREATE INDEX IF NOT EXISTS idx_puzzle_insights_created ON puzzle_insights(created_at)")
                statement.execute("CREATE INDEX IF NOT EXISTS idx_generated_puzzles_played ON generated_puzzles(played_at DESC)")
                val rulesVersion = connection.prepareStatement(
                    "SELECT metadata_value FROM app_metadata WHERE metadata_key = ?",
                ).use { query ->
                    query.setString(1, "puzzle_rules_version")
                    query.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
                }
                if (rulesVersion != PUZZLE_RULES_VERSION) {
                    if (postgres != null) {
                        check(rulesVersion == null) { "Shared puzzle database rules version mismatch; migrate it before using this app." }
                    } else {
                        statement.executeUpdate("DELETE FROM puzzle_insights")
                        statement.executeUpdate("DELETE FROM generated_puzzles")
                        statement.executeUpdate("UPDATE source_games SET tested_conditions = ''")
                    }
                    connection.prepareStatement(
                        if (postgres == null) "MERGE INTO app_metadata (metadata_key, metadata_value) KEY(metadata_key) VALUES (?, ?)"
                        else "INSERT INTO app_metadata (metadata_key, metadata_value) VALUES (?, ?) ON CONFLICT (metadata_key) DO NOTHING",
                    ).use { merge ->
                        merge.setString(1, "puzzle_rules_version")
                        merge.setString(2, PUZZLE_RULES_VERSION)
                        merge.executeUpdate()
                    }
                }
                migrateConditionTracking(connection, rulesVersion == PUZZLE_RULES_VERSION)
            }
        }
    }

    /** Only mark legacy mate conditions when every ply of a v3 game was previously analysed. */
    private fun migrateConditionTracking(connection: Connection, legacyCatalogValid: Boolean) {
        val exists = connection.createStatement().use {
            it.executeQuery("SELECT 1 FROM app_metadata WHERE metadata_key = 'condition_tracking_v1'").use { rows -> rows.next() }
        }
        if (exists) return
        if (legacyCatalogValid) {
            connection.createStatement().use { query ->
                query.executeQuery("SELECT game_id, pgn FROM source_games WHERE pgn IS NOT NULL AND tested_conditions = ''").use { games ->
                    while (games.next()) {
                        val id = games.getString(1)
                        val positions = try { PgnPositions.positions(games.getString(2), strict = true) } catch (_: RuntimeException) { continue }
                        if (positions.isEmpty()) continue
                        val recorded = connection.prepareStatement("SELECT ply, fen, played_move FROM position_analysis WHERE game_id = ?").use {
                            it.setString(1, id)
                            it.executeQuery().use { rows ->
                                buildMap { while (rows.next()) put(rows.getInt(1), rows.getString(2) to rows.getString(3)) }
                            }
                        }
                        if (recorded.size != positions.size || positions.any { recorded[it.ply] != (it.fen to it.moveUci) }) continue
                        connection.prepareStatement("UPDATE source_games SET tested_conditions = ? WHERE game_id = ? AND tested_conditions = ''").use {
                            it.setString(1, PuzzleCondition.encode(PuzzleCondition.legacy.mapTo(mutableSetOf(), PuzzleCondition::key)))
                            it.setString(2, id)
                            it.executeUpdate()
                        }
                    }
                }
            }
        }
        connection.createStatement().use {
            it.executeUpdate(if (postgres == null)
                "MERGE INTO app_metadata (metadata_key, metadata_value) KEY(metadata_key) VALUES ('condition_tracking_v1', '1')"
            else "INSERT INTO app_metadata (metadata_key, metadata_value) VALUES ('condition_tracking_v1', '1') ON CONFLICT DO NOTHING")
        }
    }

    /**
     * Add verified defensive puzzles from the existing, already-analyzed catalog.
     * This is an additive migration: do not invalidate or delete the mate catalog,
     * re-download PGNs, or require Stockfish to scan every saved game again.
     */
    private fun backfillDefensePuzzles() {
        connection().use { connection ->
            connection.autoCommit = false
            try {
                val migrated = connection.prepareStatement(
                    "SELECT 1 FROM app_metadata WHERE metadata_key = 'defense_backfill_v1'"
                ).use { it.executeQuery().use { rows -> rows.next() } }
                if (!migrated) {
                    connection.prepareStatement(
                        """SELECT a.game_id, a.ply, a.fen, a.played_move,
                                  COALESCE(a.confirmed_best_move, a.shallow_best_move) AS best_move,
                                  g.game_url, g.played_at, g.white, g.black, g.white_result, g.black_result, g.time_class
                           FROM position_analysis a JOIN source_games g ON a.game_id = g.game_id
                           WHERE a.evaluation_after_mate = 1 AND NOT EXISTS (
                               SELECT 1 FROM generated_puzzles p
                               WHERE p.game_id = a.game_id AND p.ply = a.ply
                           )"""
                    ).use { statement ->
                        statement.executeQuery().use { rows ->
                            while (rows.next()) {
                                val game = ChessGame(rows.getString("game_id"), rows.getString("game_url"), "",
                                    rows.getLong("played_at"), rows.getString("white"), rows.getString("black"),
                                    rows.getString("white_result"), rows.getString("black_result"), rows.getString("time_class"))
                                val fen = rows.getString("fen")
                                val side = if (fen.split(' ').getOrNull(1) == "w") "white" else "black"
                                val position = GamePosition(rows.getInt("ply"), fen, side, rows.getString("played_move"))
                                val puzzle = DefensePuzzleVerifier.puzzle(game, position, rows.getString("best_move")) ?: continue
                                savePuzzle(connection, puzzle)
                                connection.prepareStatement(
                                    "UPDATE position_analysis SET insight_kind = ? WHERE game_id = ? AND ply = ?"
                                ).use { update ->
                                    update.setString(1, PuzzleKind.AVOID_MATE.name)
                                    update.setString(2, game.id)
                                    update.setInt(3, position.ply)
                                    update.executeUpdate()
                                }
                                connection.prepareStatement(
                                    """INSERT INTO puzzle_insights
                                       (insight_id, game_id, ply, insight_kind, description, played_move, best_move,
                                        evaluation_swing_cp, verified_depth, puzzle_id, created_at)
                                       SELECT ?, a.game_id, a.ply, ?, ?, a.played_move, ?,
                                              a.evaluation_swing_cp, a.verified_depth, ?, ?
                                       FROM position_analysis a WHERE a.game_id = ? AND a.ply = ?"""
                                ).use { insert ->
                                    insert.setString(1, puzzle.id)
                                    insert.setString(2, PuzzleKind.AVOID_MATE.name)
                                    insert.setString(3, insightDescription(PuzzleKind.AVOID_MATE))
                                    insert.setString(4, puzzle.solutionUci)
                                    insert.setString(5, puzzle.id)
                                    insert.setLong(6, System.currentTimeMillis())
                                    insert.setString(7, game.id)
                                    insert.setInt(8, position.ply)
                                    insert.executeUpdate()
                                }
                            }
                        }
                    }
                    connection.prepareStatement(
                        "INSERT INTO app_metadata (metadata_key, metadata_value) VALUES ('defense_backfill_v1', '1')"
                    ).use { it.executeUpdate() }
                }
                connection.commit()
            } catch (e: Exception) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
    }

    private fun saveGame(connection: Connection, game: ChessGame, username: String) {
        connection.prepareStatement(
            if (postgres == null) """
            MERGE INTO source_games
            (game_id, game_url, played_at, pgn, white, black, username, white_result, black_result, time_class, analyzed_at)
            KEY(game_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent() else """
            INSERT INTO source_games
            (game_id, game_url, played_at, pgn, white, black, username, white_result, black_result, time_class, analyzed_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (game_id) DO UPDATE SET
                game_url=EXCLUDED.game_url, played_at=EXCLUDED.played_at, pgn=EXCLUDED.pgn,
                white=EXCLUDED.white, black=EXCLUDED.black, username=EXCLUDED.username,
                white_result=EXCLUDED.white_result, black_result=EXCLUDED.black_result,
                time_class=EXCLUDED.time_class, analyzed_at=EXCLUDED.analyzed_at
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, game.id)
            statement.setString(2, game.url)
            statement.setLong(3, game.endTime)
            statement.setString(4, game.pgn)
            statement.setString(5, game.white)
            statement.setString(6, game.black)
            statement.setString(7, username)
            statement.setString(8, game.whiteResult)
            statement.setString(9, game.blackResult)
            statement.setString(10, game.timeClass)
            statement.setLong(11, System.currentTimeMillis())
            statement.executeUpdate()
        }
    }

    private fun savePosition(connection: Connection, record: PositionAnalysisRecord) {
        connection.prepareStatement(
            """
            ${if (postgres == null) "MERGE INTO" else "INSERT INTO"} position_analysis
            (game_id, ply, fen, played_move, move_signal_weight, candidate_selection_weight, shallow_best_move,
             shallow_principal_variation,
             evaluation_before_cp, evaluation_before_mate, evaluation_after_cp, evaluation_after_mate,
             evaluation_swing_cp, verified_depth, confirmed_best_move, confirmed_principal_variation,
             confirmed_cp, confirmed_mate, insight_kind)
            ${if (postgres == null) "KEY(game_id, ply)" else ""}
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ${if (postgres == null) "" else """
                ON CONFLICT (game_id, ply) DO UPDATE SET
                fen=EXCLUDED.fen, played_move=EXCLUDED.played_move,
                move_signal_weight=EXCLUDED.move_signal_weight, candidate_selection_weight=EXCLUDED.candidate_selection_weight,
                shallow_best_move=EXCLUDED.shallow_best_move, shallow_principal_variation=EXCLUDED.shallow_principal_variation,
                evaluation_before_cp=EXCLUDED.evaluation_before_cp, evaluation_before_mate=EXCLUDED.evaluation_before_mate,
                evaluation_after_cp=EXCLUDED.evaluation_after_cp, evaluation_after_mate=EXCLUDED.evaluation_after_mate,
                evaluation_swing_cp=EXCLUDED.evaluation_swing_cp, verified_depth=EXCLUDED.verified_depth,
                confirmed_best_move=EXCLUDED.confirmed_best_move, confirmed_principal_variation=EXCLUDED.confirmed_principal_variation,
                confirmed_cp=EXCLUDED.confirmed_cp, confirmed_mate=EXCLUDED.confirmed_mate, insight_kind=EXCLUDED.insight_kind
            """.trimIndent()}
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, record.gameId)
            statement.setInt(2, record.ply)
            statement.setString(3, record.fen)
            statement.setString(4, record.playedMove)
            statement.setDouble(5, record.moveSignalWeight)
            statement.setDouble(6, record.candidateSelectionWeight)
            statement.setString(7, record.shallowBestMove)
            statement.setString(8, record.shallowPrincipalVariation.joinToString(" "))
            statement.setNullableInt(9, record.evaluationBeforeCp)
            statement.setNullableInt(10, record.evaluationBeforeMate)
            statement.setNullableInt(11, record.evaluationAfterCp)
            statement.setNullableInt(12, record.evaluationAfterMate)
            statement.setInt(13, record.evaluationSwingCp)
            statement.setNullableInt(14, record.verifiedDepth)
            statement.setNullableString(15, record.confirmedBestMove)
            statement.setNullableString(16, record.confirmedPrincipalVariation.joinToString(" ").ifBlank { null })
            statement.setNullableInt(17, record.confirmedCp)
            statement.setNullableInt(18, record.confirmedMate)
            statement.setNullableString(19, record.insightKind?.name)
            statement.executeUpdate()
        }
    }

    private fun savePuzzle(connection: Connection, puzzle: Puzzle) {
        connection.prepareStatement(
            """
            INSERT INTO generated_puzzles
            (puzzle_id, game_id, ply, fen, solution_uci, solution_line, mate_in, puzzle_kind, played_at, result, opponent, game_url, explanation)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, puzzle.id)
            statement.setString(2, puzzle.gameId)
            statement.setInt(3, puzzle.ply)
            statement.setString(4, puzzle.fen)
            statement.setString(5, puzzle.solutionUci)
            statement.setString(6, puzzle.solutionLine.joinToString(" "))
            statement.setNullableInt(7, puzzle.mateIn)
            statement.setString(8, puzzle.kind.name)
            statement.setLong(9, puzzle.playedAt)
            statement.setString(10, puzzle.result)
            statement.setString(11, puzzle.opponent)
            statement.setString(12, puzzle.gameUrl)
            statement.setString(13, puzzle.explanation)
            statement.executeUpdate()
        }
    }

    private fun saveInsight(
        connection: Connection,
        game: ChessGame,
        record: PositionAnalysisRecord,
        kind: String,
        description: String,
        puzzleId: String?,
    ) {
        val insightId = "${game.id}|${record.ply}|$kind"
        connection.prepareStatement(
            """
            INSERT INTO puzzle_insights
            (insight_id, game_id, ply, insight_kind, description, played_move, best_move,
             evaluation_swing_cp, verified_depth, puzzle_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, insightId)
            statement.setString(2, game.id)
            statement.setInt(3, record.ply)
            statement.setString(4, kind)
            statement.setString(5, description)
            statement.setString(6, record.playedMove)
            statement.setNullableString(7, record.confirmedBestMove ?: record.shallowBestMove)
            statement.setInt(8, record.evaluationSwingCp)
            statement.setNullableInt(9, record.verifiedDepth)
            statement.setNullableString(10, puzzleId)
            statement.setLong(11, System.currentTimeMillis())
            statement.executeUpdate()
        }
    }

    private fun insightDescription(kind: PuzzleKind): String = when (kind) {
        PuzzleKind.MISSED_MATE -> "Stockfish confirmed a forced mate that was not played."
        PuzzleKind.FOUND_MATE -> "The original player completed a verified forced mate."
        PuzzleKind.AVOID_MATE -> "The played move allowed an immediate checkmate reply."
        PuzzleKind.AVOID_STALEMATE -> "The played move caused stalemate."
        else -> TacticalPuzzleVerifier.goal(kind)
    }

    private fun puzzleId(gameId: String, ply: Int, kind: PuzzleKind): String = "$gameId|$ply|${kind.name}"

    private fun portableSql(sql: String): String = if (postgres == null) sql else sql.replace("CLOB", "TEXT")

    private fun connection(): Connection = postgres?.connect()?.apply { schema = "chessblitz" }
        ?: DriverManager.getConnection(jdbcUrl, "sa", "")

    private fun java.sql.PreparedStatement.setNullableInt(index: Int, value: Int?) {
        if (value == null) setNull(index, java.sql.Types.INTEGER) else setInt(index, value)
    }

    private fun java.sql.PreparedStatement.setNullableString(index: Int, value: String?) {
        if (value == null) setNull(index, java.sql.Types.VARCHAR) else setString(index, value)
    }

    private companion object {
        const val PUZZLE_RULES_VERSION = "3"
        const val SIGNIFICANT_SWING_CP = 150
    }
}
