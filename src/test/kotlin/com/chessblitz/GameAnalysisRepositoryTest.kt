package com.chessblitz

import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

class GameAnalysisRepositoryTest {
    @Test
    fun `clears the old puzzle catalog once when mate in two rules are introduced`() {
        val directory = Files.createTempDirectory("game-analysis-puzzle-rules")
        val repository = GameAnalysisRepository(directory)
        val game = game()
        val position = PositionAnalysisRecord(
            gameId = game.id,
            ply = 0,
            fen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1",
            playedMove = "c6d5",
            moveSignalWeight = 1.0,
            candidateSelectionWeight = 1.0,
            shallowBestMove = "b6a6",
            shallowPrincipalVariation = emptyList(),
            evaluationBeforeCp = null,
            evaluationBeforeMate = 2,
            evaluationAfterCp = 0,
            evaluationAfterMate = null,
            evaluationSwingCp = 0,
        )
        val puzzle = Puzzle(
            id = "old-puzzle",
            gameId = game.id,
            fen = position.fen,
            solutionUci = "b6a6",
            kind = PuzzleKind.MISSED_MATE,
            ply = 0,
            playedAt = game.endTime,
            result = "Won",
            opponent = "bob",
            gameUrl = game.url,
            explanation = "Mate in two.",
            solutionLine = listOf("b6a6", "a8b8", "a6b7"),
            mateIn = 2,
        )
        repository.save(GameAnalysisResult(game, "alice", listOf(position), listOf(puzzle)))
        assertEquals(1, repository.countPuzzles(game.id))

        val jdbcUrl = "jdbc:h2:file:${directory.resolve("game-analysis").toAbsolutePath()};DB_CLOSE_ON_EXIT=FALSE"
        DriverManager.getConnection(jdbcUrl, "sa", "").use { connection ->
            connection.createStatement().use { it.executeUpdate("DELETE FROM app_metadata") }
        }

        val migrated = GameAnalysisRepository(directory)

        assertEquals(0, migrated.countPuzzles(game.id))
        assertEquals(true, migrated.containsGame(game.id))
        assertEquals(1, migrated.countPositions(game.id))
    }

    @Test
    fun `stores position evaluations and insight linked to the source game`() {
        val repository = GameAnalysisRepository(Files.createTempDirectory("game-analysis-db"))
        val game = ChessGame(
            id = "game-source-1",
            url = "https://www.chess.com/game/1",
            pgn = "[White \"opponent\"]\n[Black \"alice\"]\n\n1. e4 e5",
            endTime = 1_700_000_000,
            white = "opponent",
            black = "alice",
            whiteResult = "checkmated",
            blackResult = "win",
            timeClass = "blitz",
        )
        val position = PositionAnalysisRecord(
            gameId = game.id,
            ply = 17,
            fen = "fen-before",
            playedMove = "e2e4",
            moveSignalWeight = 8.5,
            candidateSelectionWeight = 16.75,
            shallowBestMove = "d2d4",
            shallowPrincipalVariation = listOf("d2d4", "d7d5"),
            evaluationBeforeCp = 230,
            evaluationBeforeMate = null,
            evaluationAfterCp = -120,
            evaluationAfterMate = null,
            evaluationSwingCp = 350,
            verifiedDepth = 10,
            confirmedBestMove = "d2d4",
            confirmedPrincipalVariation = listOf("d2d4", "d7d5", "c2c4"),
            confirmedCp = 250,
            insightKind = PuzzleKind.MISSED_MATE,
        )

        val puzzle = Puzzle(
            id = "${game.id}|${position.ply}|MISSED_MATE",
            gameId = game.id,
            fen = position.fen,
            solutionUci = "d2d4",
            kind = PuzzleKind.MISSED_MATE,
            ply = position.ply,
            playedAt = game.endTime,
            result = "Won",
            opponent = "opponent",
            gameUrl = game.url,
            explanation = "Mate in two.",
            solutionLine = listOf("d2d4", "d7d5", "c2c4"),
            mateIn = 2,
        )
        repository.save(GameAnalysisResult(game, "alice", listOf(position), listOf(puzzle)))
        val insight = repository.loadInsights().single()

        assertEquals(1, repository.countPositions(game.id))
        assertEquals(1, repository.countPuzzles(game.id))
        assertEquals(puzzle.solutionLine, repository.loadPuzzleSolutionLine(puzzle.id))
        assertEquals(2, repository.loadPuzzleMateIn(puzzle.id))
        assertEquals(game.pgn, repository.loadGamePgn(game.id))
        assertEquals(game.id, insight.gameId)
        assertEquals(game.url, insight.gameUrl)
        assertEquals("opponent", insight.opponent)
        assertEquals(PuzzleKind.MISSED_MATE.name, insight.kind)
        assertEquals("e2e4", insight.playedMove)
        assertEquals("d2d4", insight.bestMove)
        assertEquals(350, insight.evaluationSwingCp)
        assertEquals(10, insight.verifiedDepth)
    }

    @Test
    fun `migrates existing analysis database schema without losing its game rows`() {
        val directory = Files.createTempDirectory("game-analysis-migration")
        val databasePath = directory.resolve("game-analysis")
        val url = "jdbc:h2:file:${databasePath.toAbsolutePath()};DB_CLOSE_ON_EXIT=FALSE"
        DriverManager.getConnection(url, "sa", "").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    CREATE TABLE source_games (
                        game_id VARCHAR(2048) PRIMARY KEY,
                        game_url VARCHAR(2048) NOT NULL,
                        played_at BIGINT NOT NULL,
                        white VARCHAR(256) NOT NULL,
                        black VARCHAR(256) NOT NULL,
                        username VARCHAR(256) NOT NULL,
                        white_result VARCHAR(128) NOT NULL,
                        black_result VARCHAR(128) NOT NULL,
                        time_class VARCHAR(64) NOT NULL,
                        analyzed_at BIGINT NOT NULL
                    )
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    CREATE TABLE position_analysis (
                        game_id VARCHAR(2048) NOT NULL,
                        ply INT NOT NULL,
                        fen CLOB NOT NULL,
                        played_move VARCHAR(8) NOT NULL,
                        move_signal_weight DOUBLE PRECISION NOT NULL,
                        shallow_best_move VARCHAR(8) NOT NULL,
                        evaluation_before_cp INT,
                        evaluation_before_mate INT,
                        evaluation_after_cp INT,
                        evaluation_after_mate INT,
                        evaluation_swing_cp INT NOT NULL,
                        verified_depth INT,
                        confirmed_best_move VARCHAR(8),
                        confirmed_cp INT,
                        confirmed_mate INT,
                        insight_kind VARCHAR(64),
                        PRIMARY KEY (game_id, ply)
                    )
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    CREATE TABLE generated_puzzles (
                        puzzle_id VARCHAR(2200) PRIMARY KEY,
                        game_id VARCHAR(2048) NOT NULL,
                        ply INT NOT NULL,
                        fen CLOB NOT NULL,
                        solution_uci VARCHAR(8) NOT NULL,
                        solution_line CLOB DEFAULT '' NOT NULL,
                        puzzle_kind VARCHAR(64) NOT NULL,
                        played_at BIGINT NOT NULL,
                        result VARCHAR(128) NOT NULL,
                        opponent VARCHAR(256) NOT NULL,
                        game_url VARCHAR(2048) NOT NULL,
                        explanation CLOB NOT NULL
                    )
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    INSERT INTO source_games
                    VALUES ('old-game', 'https://www.chess.com/game/old', 1, 'alice', 'bob',
                            'alice', 'win', 'checkmated', 'blitz', 1)
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    INSERT INTO generated_puzzles
                    VALUES ('old-puzzle', 'old-game', 0, 'old-fen', 'e2e4', 'e2e4',
                            'MISSED_MATE', 1, 'Won', 'bob', 'https://www.chess.com/game/old', 'old')
                    """.trimIndent(),
                )
            }
        }

        val repository = GameAnalysisRepository(directory)

        assertEquals(0, repository.countPositions("old-game"))
        assertEquals(0, repository.countPuzzles("old-game"))
        assertEquals(true, repository.containsGame("old-game"))
        assertEquals(null, repository.loadGamePgn("old-game"))
        val game = game()
        val position = PositionAnalysisRecord(
            gameId = game.id,
            ply = 0,
            fen = "start",
            playedMove = "e2e4",
            moveSignalWeight = 1.0,
            candidateSelectionWeight = 1.0,
            shallowBestMove = "e2e4",
            shallowPrincipalVariation = emptyList(),
            evaluationBeforeCp = 0,
            evaluationBeforeMate = null,
            evaluationAfterCp = 0,
            evaluationAfterMate = null,
            evaluationSwingCp = 0,
        )
        repository.save(GameAnalysisResult(game, "alice", listOf(position), emptyList()))
        assertEquals(1, repository.countPositions(game.id))
    }

    private fun game() = ChessGame(
        id = "new-game",
        url = "https://www.chess.com/game/new",
        pgn = "",
        endTime = 2,
        white = "alice",
        black = "bob",
        whiteResult = "win",
        blackResult = "checkmated",
        timeClass = "blitz",
    )
}
