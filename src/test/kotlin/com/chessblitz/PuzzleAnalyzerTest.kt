package com.chessblitz

import com.chessblitz.domain.ChessPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PuzzleAnalyzerTest {
    @Test
    fun `creates a verified mate in two puzzle from an imported game position`() {
        val rootFen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1"
        val game = game(
            """[SetUp "1"]
                |[FEN "$rootFen"]
                |
                |1. Kd5 *
            """.trimMargin(),
        )
        val mateLine = listOf("b6a6", "a8b8", "a6b7")
        val progress = mutableListOf<String>()
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult = when {
                fen == rootFen -> EngineResult("b6a6", mateIn = 2, principalVariation = mateLine)
                else -> EngineResult("a8b8", centipawns = 0)
            }
        }

        val analysis = PuzzleAnalyzer(engine, onProgress = progress::add).analyzeGameDetailed(game, "alice")
        val puzzles = analysis.puzzles

        assertEquals(1, puzzles.size)
        assertEquals(PuzzleKind.MISSED_MATE, puzzles.single().kind)
        assertEquals("b6a6", puzzles.single().solutionUci)
        assertEquals(mateLine, puzzles.single().solutionLine)
        assertEquals(2, puzzles.single().mateIn)
        assertEquals("Mate in 2", puzzles.single().goalLabel)
        assertTrue(MatePuzzleVerifier.verifies(rootFen, puzzles.single().solutionLine, mateIn = 2))
        assertTrue(progress.any { it.contains("Verified mate in 2") })
        assertEquals("Won", puzzles.single().result)
        assertEquals("bob", puzzles.single().opponent)

        assertEquals(game.id, analysis.game.id)
        assertEquals("alice", analysis.username)
        assertTrue(analysis.positions.isNotEmpty())
        assertTrue(analysis.positions.any { it.insightKind == PuzzleKind.MISSED_MATE })
    }

    @Test
    fun `shallow mate signal alone never creates a puzzle without full depth confirmation`() {
        val game = ChessGame(
            id = "game-confirmation",
            url = "https://www.chess.com/game/confirmation",
            pgn = "[White \"alice\"]\n[Black \"bob\"]\n[Result \"1-0\"]\n\n1. e4 e5 1-0",
            endTime = 1_700_000_000,
            white = "alice",
            black = "bob",
            whiteResult = "win",
            blackResult = "checkmated",
            timeClass = "blitz",
        )
        val analyzedDepths = mutableListOf<Int>()
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult {
                analyzedDepths += depth
                return if (depth < 10) {
                    EngineResult(bestMove = "d2d4", mateIn = 3)
                } else {
                    EngineResult(bestMove = "d2d4", centipawns = 0)
                }
            }
        }

        val puzzles = PuzzleAnalyzer(engine).analyzeGame(game, "alice")

        assertTrue(analyzedDepths.all { it == 8 })
        assertEquals(emptyList(), puzzles)
    }

    @Test
    fun `generates and verifies a mate in one from imported game moves`() {
        val game = game("1. e4 e5 2. Qh5 Nc6 3. Bc4 Nf6 4. d3 *")
        val mateFen = boardAfter("e2e4", "e7e5", "d1h5", "b8c6", "f1c4", "g8f6")
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult {
                if (fen == mateFen) return EngineResult("h5f7", mateIn = 1, principalVariation = listOf("h5f7"))
                return EngineResult("e7e5", centipawns = 0)
            }
        }

        val result = PuzzleAnalyzer(engine).analyzeGameDetailed(game, "alice")

        assertEquals(1, result.puzzles.size)
        assertEquals(1, result.puzzles.single().mateIn)
        assertEquals(listOf("h5f7"), result.puzzles.single().solutionLine)
        assertTrue(MatePuzzleVerifier.verifies(result.puzzles.single().fen, result.puzzles.single().solutionLine, 1))
        assertTrue(result.positions.any { it.insightKind == PuzzleKind.MISSED_MATE })
    }

    @Test
    fun `rejects a best-move hint when its mate in two line is incomplete`() {
        val game = game("1. e4 e5 2. Nf3 *")
        val rootFen = boardAfter("e2e4", "e7e5")
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult =
                if (fen == rootFen) {
                    EngineResult("d1h5", mateIn = 2, principalVariation = listOf("d1h5", "b8c6"))
                } else {
                    EngineResult("e2e4", centipawns = 0)
                }
        }

        assertEquals(emptyList(), PuzzleAnalyzer(engine).analyzeGame(game, "alice"))
    }

    @Test
    fun `puzzle side to play comes from the source position FEN`() {
        val whiteToMove = game("1. d4 *")
        val blackToMove = game("1. d4 d5 *")
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult =
                EngineResult("e2e4", centipawns = 0)
        }
        val analyzer = PuzzleAnalyzer(engine)

        val whitePosition = analyzer.analyzeGameDetailed(whiteToMove, "alice").positions.first()
        val blackPosition = analyzer.analyzeGameDetailed(blackToMove, "bob").positions.first()
        val whitePuzzle = Puzzle(
            id = "white",
            gameId = whiteToMove.id,
            fen = whitePosition.fen,
            solutionUci = "e2e4",
            kind = PuzzleKind.MISSED_MATE,
            ply = 0,
            playedAt = whiteToMove.endTime,
            result = "Won",
            opponent = "bob",
            gameUrl = whiteToMove.url,
            explanation = "Test",
        )
        val blackPuzzle = whitePuzzle.copy(id = "black", fen = blackPosition.fen)

        assertEquals("White", whitePuzzle.sideToPlay)
        assertEquals("Black", blackPuzzle.sideToPlay)
    }

    @Test
    fun `does not report a missed mate when played move preserves forced mate`() {
        val game = game("1. d4 *")
        val startFen = PgnPositions.positions(game.pgn).single().fen
        val afterPlayed = after(startFen, "d2d4")
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult = when (fen) {
                startFen -> EngineResult("e2e4", mateIn = 2)
                afterPlayed -> EngineResult("e7e5", mateIn = -3)
                else -> EngineResult("e7e5", centipawns = 0)
            }
        }

        assertEquals(emptyList(), PuzzleAnalyzer(engine).analyzeGame(game, "alice"))
    }

    @Test
    fun `does not generate a puzzle from a longer forced mate`() {
        val game = game("1. e4 e5 2. Nf3 *")
        val rootFen = boardAfter("e2e4", "e7e5")
        val mateLine = listOf("d1h5", "b8c6", "f1c4", "g8f6", "h5f7")
        val verificationDepths = mutableSetOf<Int>()
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult {
                if (depth >= 14) verificationDepths += depth
                return when (fen) {
                    rootFen -> EngineResult("d1h5", mateIn = 7, principalVariation = mateLine)
                    else -> EngineResult("e2e4", centipawns = 0)
                }
            }
        }

        val analysis = PuzzleAnalyzer(engine).analyzeGameDetailed(game, "alice")

        assertEquals(emptyList(), analysis.puzzles)
        assertTrue(verificationDepths.isEmpty())
        assertTrue(analysis.positions.none { it.insightKind == PuzzleKind.MISSED_MATE })
    }

    @Test
    fun `does not generate defensive puzzles when only mate in two is eligible`() {
        val game = game("1. g4 *")
        val startFen = PgnPositions.positions(game.pgn).single().fen
        val afterPlayed = after(startFen, "g2g4")
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult = when (fen) {
                startFen -> EngineResult("g1f3", centipawns = 0)
                afterPlayed -> EngineResult("d8h4", mateIn = 1)
                else -> EngineResult("a7a6", centipawns = 0)
            }
        }

        assertTrue(PuzzleAnalyzer(engine).analyzeGame(game, "alice").isEmpty())
    }

    @Test
    fun `records every user position instead of truncating the scan to a short candidate sample`() {
        val movetext = (0 until 70).joinToString(" ") { cycle ->
            "${cycle + 1}. Nf3 Nf6 Ng1 Ng8"
        }
        val game = game(movetext)
        val engineCalls = mutableSetOf<String>()
        val engine = object : AnalysisEngine {
            override fun analyze(fen: String, depth: Int): EngineResult {
                engineCalls += fen
                return EngineResult("a2a3", centipawns = 0)
            }
        }

        val analysis = PuzzleAnalyzer(engine).analyzeGameDetailed(game, "alice")

        assertEquals(140, analysis.positions.size)
        assertEquals(140, analysis.positions.map { it.ply }.distinct().size)
        assertTrue(engineCalls.size >= 140)
    }

    private fun game(movetext: String) = ChessGame(
        id = "game-analysis-${movetext.hashCode()}",
        url = "https://www.chess.com/game/analyzer-test",
        pgn = "[White \"alice\"]\n[Black \"bob\"]\n[Result \"1-0\"]\n\n$movetext",
        endTime = 1_700_000_000,
        white = "alice",
        black = "bob",
        whiteResult = "win",
        blackResult = "checkmated",
        timeClass = "blitz",
    )

    private fun after(fen: String, moveUci: String): String {
        val board = ChessPosition.fromFen(fen)
        check(board.play(moveUci))
        return board.fen()
    }

    private fun boardAfter(vararg moves: String): String {
        val board = ChessPosition.initial()
        moves.forEach { uci ->
            check(board.play(uci))
        }
        return board.fen()
    }
}
