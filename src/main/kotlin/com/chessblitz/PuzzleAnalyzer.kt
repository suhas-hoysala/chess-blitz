package com.chessblitz

import com.chessblitz.domain.ChessPosition

class PuzzleAnalyzer(
    private val engine: AnalysisEngine,
    private val maxPositionsPerGame: Int? = null,
    private val samplingSeed: Long = 20261129L,
    private val discoveryDepth: Int = 8,
    private val verificationDepth: Int = 14,
    private val onProgress: (String) -> Unit = {},
    private val includeFoundMates: Boolean = false,
) {
    fun analyzeGame(game: ChessGame, username: String): List<Puzzle> =
        analyzeGameDetailed(game, username).puzzles

    /** Scan both sides before saving, so a game is never recorded as only half analyzed. */
    fun analyzeBothPlayers(game: ChessGame, username: String = game.white): GameAnalysisResult {
        require(game.white.equals(username, true) || game.black.equals(username, true))
        val first = analyzeGameDetailed(game, username)
        val opponent = if (game.white.equals(username, true)) game.black else game.white
        if (opponent.equals(username, true)) return first
        val second = analyzeGameDetailed(game, opponent)
        return first.copy(
            positions = first.positions + second.positions,
            puzzles = first.puzzles + second.puzzles,
        )
    }

    fun analyzeGameDetailed(game: ChessGame, username: String): GameAnalysisResult {
        val positions = PgnPositions.positions(game.pgn)
        val userIsWhite = game.white.equals(username, ignoreCase = true)
        val userIsBlack = game.black.equals(username, ignoreCase = true)
        if (positions.isEmpty() || (!userIsWhite && !userIsBlack)) {
            return GameAnalysisResult(game, username, emptyList(), emptyList())
        }

        val userSide = if (userIsWhite) "white" else "black"
        val userPositions = positions.asSequence()
            .filter { it.sideToMove == userSide }
            .let { candidates -> maxPositionsPerGame?.let { candidates.take(it.coerceAtLeast(1)) } ?: candidates }
            .toList()
        val candidates = mutableListOf<CandidatePosition>()
        val recordsByPly = linkedMapOf<Int, PositionAnalysisRecord>()
        val defenseCandidates = mutableListOf<Pair<GamePosition, String>>()

        userPositions.forEach { position ->
            onProgress("Checking ply ${position.ply + 1}/${positions.size}: ${position.moveUci}")
            val before = engine.analyze(position.fen, discoveryDepth)
            val playedBoard = ChessPosition.fromFen(position.fen)
            if (!playedBoard.play(position.moveUci)) return@forEach

            val immediateStalemate = playedBoard.isStalemate()
            val immediateMate = playedBoard.isCheckmate()
            val afterPlayed = if (immediateStalemate || immediateMate) null
            else engine.analyze(playedBoard.fen(), discoveryDepth)
            val discoverySignal = CandidatePrioritizer.evaluationSignalWeight(
                position = position,
                bestMove = before.bestMove,
                before = before,
                after = afterPlayed,
                terminalScoreForMover = when {
                    immediateMate -> 100_000
                    immediateStalemate -> 0
                    else -> null
                },
            )
            recordsByPly[position.ply] = PositionAnalysisRecord(
                gameId = game.id,
                ply = position.ply,
                fen = position.fen,
                playedMove = position.moveUci,
                moveSignalWeight = discoverySignal.moveWeight,
                candidateSelectionWeight = discoverySignal.weight,
                shallowBestMove = before.bestMove,
                shallowPrincipalVariation = before.principalVariation,
                evaluationBeforeCp = before.centipawns,
                evaluationBeforeMate = before.mateIn,
                evaluationAfterCp = afterPlayed?.centipawns,
                evaluationAfterMate = afterPlayed?.mateIn,
                evaluationSwingCp = discoverySignal.evaluationSwingCp,
            )

            // Stockfish identifies possible blunders; acceptance is determined by exhaustive
            // legal-move checking, not by the engine's preferred defensive move.
            if (afterPlayed?.mateIn == 1) defenseCandidates += position to before.bestMove
            val expectedMateIn = before.mateIn?.takeIf {
                it in 1..2 && (includeFoundMates || !sameMove(before.bestMove, position.moveUci))
            }
            val possibleMissedMate = expectedMateIn != null
            if (possibleMissedMate) {
                onProgress("Mate-in-two candidate at ply ${position.ply + 1}; verifying at depth…")
                candidates += CandidatePosition(
                    position = position,
                    discoveryBefore = before,
                    discoveryAfterPlayed = afterPlayed,
                    moveSignalWeight = discoverySignal.moveWeight,
                    possibleMissedMate = possibleMissedMate,
                    expectedMateIn = expectedMateIn,
                )
            }
        }

        val gameSeed = samplingSeed xor game.id.hashCode().toLong()
        val prioritizedCandidates = CandidatePrioritizer.weightedSample(
            candidates,
            limit = candidates.size,
            seed = gameSeed,
            weight = ::candidatePriority,
        )
        val puzzles = mutableListOf<Puzzle>()
        prioritizedCandidates.forEach { candidate ->
            val position = candidate.position
            val largestDetectedMate = maxOf(
                kotlin.math.abs(candidate.discoveryBefore.mateIn ?: 0),
                kotlin.math.abs(candidate.discoveryAfterPlayed?.mateIn ?: 0),
            )
            val candidateVerificationDepth = maxOf(
                verificationDepth,
                (8 + largestDetectedMate * 2).coerceAtMost(24),
            )
            val confirmedBefore = engine.analyze(position.fen, candidateVerificationDepth)
            val playedBoard = ChessPosition.fromFen(position.fen)
            if (!playedBoard.play(position.moveUci)) return@forEach
            val confirmedAfterPlayed = if (playedBoard.isCheckmate() || playedBoard.isStalemate()) null
            else engine.analyze(playedBoard.fen(), candidateVerificationDepth)

            val missedMateConfirmed = candidate.possibleMissedMate &&
                confirmedBefore.mateIn == candidate.expectedMateIn &&
                !sameMove(confirmedBefore.bestMove, position.moveUci) && !playedBoard.isCheckmate() &&
                confirmedAfterPlayed?.mateIn?.let { it < 0 } != true
            val actualLine = positions.dropWhile { it.ply < position.ply }
                .take((candidate.expectedMateIn ?: 0) * 2 - 1).map(GamePosition::moveUci)
            val foundMate = includeFoundMates &&
                confirmedBefore.mateIn == candidate.expectedMateIn &&
                MatePuzzleVerifier.verifies(position.fen, actualLine, candidate.expectedMateIn)
            val kind = when {
                foundMate -> PuzzleKind.FOUND_MATE
                missedMateConfirmed -> PuzzleKind.MISSED_MATE
                else -> null
            }

            val confirmedKind = kind?.takeIf { it == PuzzleKind.FOUND_MATE || !sameMove(confirmedBefore.bestMove, position.moveUci) }
            val solutionLine = if (confirmedKind == PuzzleKind.FOUND_MATE) actualLine else if (confirmedKind == PuzzleKind.MISSED_MATE) {
                buildMateLine(
                    position.fen,
                    confirmedBefore,
                )
            } else {
                emptyList()
            }
            val storedPuzzleKind = confirmedKind?.takeIf {
                it in setOf(PuzzleKind.MISSED_MATE, PuzzleKind.FOUND_MATE) &&
                    confirmedBefore.mateIn == candidate.expectedMateIn &&
                    MatePuzzleVerifier.verifies(position.fen, solutionLine, candidate.expectedMateIn)
            }
            val beforeScore = signedMateCentipawns(confirmedBefore)
            val afterScore = confirmedAfterPlayed?.let(::signedMateCentipawns)
            val swing = if (afterScore == null) 0 else
                (beforeScore - -afterScore).coerceIn(-20_000, 20_000)
            recordsByPly[position.ply] = PositionAnalysisRecord(
                gameId = game.id,
                ply = position.ply,
                fen = position.fen,
                playedMove = position.moveUci,
                moveSignalWeight = candidate.moveSignalWeight,
                candidateSelectionWeight = candidatePriority(candidate),
                shallowBestMove = candidate.discoveryBefore.bestMove,
                shallowPrincipalVariation = candidate.discoveryBefore.principalVariation,
                evaluationBeforeCp = candidate.discoveryBefore.centipawns,
                evaluationBeforeMate = candidate.discoveryBefore.mateIn,
                evaluationAfterCp = candidate.discoveryAfterPlayed?.centipawns,
                evaluationAfterMate = candidate.discoveryAfterPlayed?.mateIn,
                evaluationSwingCp = swing,
                verifiedDepth = candidateVerificationDepth,
                confirmedBestMove = confirmedBefore.bestMove,
                confirmedPrincipalVariation = confirmedBefore.principalVariation,
                confirmedCp = confirmedBefore.centipawns,
                confirmedMate = confirmedBefore.mateIn,
                insightKind = storedPuzzleKind,
            )

            if (storedPuzzleKind != null) {
                puzzles += Puzzle(
                    id = "${game.id}|${position.ply}|${storedPuzzleKind.name}",
                    gameId = game.id,
                    fen = position.fen,
                    solutionUci = solutionLine.first(),
                    kind = storedPuzzleKind,
                    ply = position.ply,
                    playedAt = game.endTime,
                    result = resultFor(game, username),
                    opponent = if (userIsWhite) game.black else game.white,
                    gameUrl = game.url,
                    solutionLine = solutionLine,
                    mateIn = candidate.expectedMateIn,
                    whitePlayer = game.white,
                    blackPlayer = game.black,
                    timeClass = game.timeClass,
                    originalMove = position.moveUci,
                    explanation = when (storedPuzzleKind) {
                        PuzzleKind.FOUND_MATE, PuzzleKind.MISSED_MATE ->
                            "Stockfish confirmed a forced mate in ${candidate.expectedMateIn}. Find the complete mating line."
                        else -> error("Only verified mate-in-one and mate-in-two puzzles can be saved.")
                    },
                )
                onProgress("Verified mate in ${candidate.expectedMateIn} at ply ${position.ply + 1}: ${solutionLine.joinToString(" ")}")
            }
        }
        val occupied = puzzles.mapTo(mutableSetOf(), Puzzle::ply)
        for ((position, preferred) in defenseCandidates) {
            if (position.ply in occupied) continue
            val puzzle = DefensePuzzleVerifier.puzzle(game, position, preferred) ?: continue
            puzzles += puzzle
            recordsByPly[position.ply]?.let { record ->
                recordsByPly[position.ply] = record.copy(insightKind = PuzzleKind.AVOID_MATE)
            }
            onProgress("Verified prevent-mate puzzle at ply ${position.ply + 1}: ${puzzle.goodMoves.size} safe moves")
        }
        return GameAnalysisResult(
            game = game,
            username = username,
            positions = recordsByPly.values.toList(),
            puzzles = puzzles.distinctBy(Puzzle::id),
        )
    }

    private fun candidatePriority(candidate: CandidatePosition): Double =
        candidate.moveSignalWeight +
            (candidate.discoveryBefore.mateIn?.let { if (it > 0) 24.0 / it.coerceAtLeast(1) else 0.0 } ?: 0.0) +
            (candidate.discoveryAfterPlayed?.mateIn?.let { if (it > 0) 12.0 / it.coerceAtLeast(1) else 0.0 } ?: 0.0)

    private fun buildMateLine(fen: String, first: EngineResult): List<String> {
        val mateIn = first.mateIn?.takeIf { it in 1..2 } ?: return emptyList()
        val maxPlies = (mateIn * 2 - 1).coerceIn(1, MAX_MATE_LINE_PLIES)
        val pv = first.principalVariation.toMutableList()
        if (pv.firstOrNull()?.let { sameMove(it, first.bestMove) } != true) {
            pv.add(0, first.bestMove)
        }
        if (maxPlies != mateIn * 2 - 1 || pv.size < maxPlies) return emptyList()
        val board = ChessPosition.fromFen(fen)
        val line = mutableListOf<String>()
        repeat(maxPlies) { ply ->
            if (board.isCheckmate()) return emptyList()
            val proposedMove = pv[ply]
            val legalMove = board.legalMoves().firstOrNull {
                sameMove(it.uci(), proposedMove)
            } ?: return emptyList()
            if (!board.play(legalMove.uci())) return emptyList()
            line += legalMove.uci()
            if (board.isCheckmate()) return if (line.size == maxPlies) line else emptyList()
            if (board.isStalemate()) return emptyList()
        }
        return if (board.isCheckmate() && line.size == maxPlies && MatePuzzleVerifier.verifies(fen, line, mateIn)) {
            line
        } else {
            emptyList()
        }
    }

    private fun signedMateCentipawns(result: EngineResult): Int {
        val mate = result.mateIn ?: return result.centipawns ?: 0
        val score = (100_000 / (kotlin.math.abs(mate) + 1)).coerceAtLeast(1)
        return if (mate > 0) score else if (mate < 0) -score else 0
    }

    private fun sameMove(a: String, b: String): Boolean =
        normalizedMove(a) == normalizedMove(b)

    private fun normalizedMove(move: String): String =
        move.lowercase().take(4) + (move.lowercase().getOrNull(4)?.toString() ?: "")

    private fun resultFor(game: ChessGame, username: String): String {
        val userResult = if (game.white.equals(username, true)) game.whiteResult else game.blackResult
        return when (userResult.lowercase()) {
            "win" -> "Won"
            "checkmated", "resigned", "timeout", "abandoned", "lose" -> "Lost"
            "stalemate", "agreed", "repetition", "insufficient" -> "Draw"
            else -> userResult.ifBlank { "Unknown result" }.replaceFirstChar(Char::uppercase)
        }
    }

    private companion object {
        const val MAX_MATE_LINE_PLIES = 47
    }

    private data class CandidatePosition(
        val position: GamePosition,
        val discoveryBefore: EngineResult,
        val discoveryAfterPlayed: EngineResult?,
        val moveSignalWeight: Double,
        val possibleMissedMate: Boolean,
        val expectedMateIn: Int,
    )
}
