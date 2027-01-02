package com.chessblitz

import com.fasterxml.jackson.annotation.JsonAlias
import com.fasterxml.jackson.annotation.JsonIgnore

data class ChessGame(
    val id: String,
    val url: String,
    val pgn: String,
    val endTime: Long,
    val white: String,
    val black: String,
    val whiteResult: String,
    val blackResult: String,
    val timeClass: String,
    @JsonAlias("whiterating", "white_rating")
    val whiteRating: Int? = null,
    @JsonAlias("blackrating", "black_rating")
    val blackRating: Int? = null,
)

data class Puzzle(
    val id: String,
    val gameId: String,
    val fen: String,
    val solutionUci: String,
    val kind: PuzzleKind,
    val ply: Int,
    val playedAt: Long,
    val result: String,
    val opponent: String,
    val gameUrl: String,
    val explanation: String,
    val solutionLine: List<String> = listOf(solutionUci),
    val mateIn: Int? = null,
    val whitePlayer: String? = null,
    val blackPlayer: String? = null,
    val timeClass: String? = null,
    val originalMove: String? = null,
) {
    /** Derived from the saved FEN and played move, so every valid defense is available
     * even in offline/remote catalogs without a separate answer-list database column. */
    @get:JsonIgnore
    val goodMoves: List<String> by lazy {
        if (kind == PuzzleKind.AVOID_MATE) DefensePuzzleVerifier.safeMoves(fen, originalMove)
        else if (PuzzleCondition.forKind(kind) != null) TacticalPuzzleVerifier.goodMoves(fen, kind, originalMove)
        else listOf(solutionUci)
    }

    @get:JsonIgnore
    val verified: Boolean by lazy {
        if (kind == PuzzleKind.AVOID_MATE || PuzzleCondition.forKind(kind) != null) {
            mateIn == null && solutionLine == listOf(solutionUci) && goodMoves.any { it.equals(solutionUci, true) }
        } else isVerifiedMatePuzzle()
    }

    @get:JsonIgnore
    val forcedMateIn: Int?
        get() = if (kind in setOf(PuzzleKind.MISSED_MATE, PuzzleKind.FOUND_MATE)) mateIn ?: (solutionLine.size + 1) / 2 else null

    @get:JsonIgnore
    val goalLabel: String
        get() = forcedMateIn?.let { "Mate in $it" } ?: kind.label

    @get:JsonIgnore
    val sideToPlay: String
        get() = when (fen.split(' ').getOrNull(1)) {
            "w" -> "White"
            "b" -> "Black"
            else -> error("Puzzle FEN is missing a valid side-to-move field.")
        }
}

enum class PuzzleKind(val label: String) {
    MISSED_MATE("Missed forced mate"),
    FOUND_MATE("Found forced mate"),
    AVOID_MATE("Prevent mate"),
    AVOID_STALEMATE("Avoid stalemate"),
    FORK("Fork"),
    PIN("Pin"),
    SKEWER("Skewer"),
    DISCOVERED_ATTACK("Discovered attack"),
    DISCOVERED_CHECK("Discovered check"),
    DOUBLE_CHECK("Double check"),
    FORCED_DRAW("Force a draw"),
}

data class PersistentState(
    val chessComUsername: String? = null,
    val puzzleSecondsPerMove: Int = 5,
    val soundEnabled: Boolean = true,
    val games: List<ChessGame> = emptyList(),
    val puzzles: List<Puzzle> = emptyList(),
    val analyzedGameIds: Set<String> = emptySet(),
    val lastImportAt: Long? = null,
    val puzzleRulesVersion: Int = 3,
    val preferredUsernames: List<String> = emptyList(),
    val sourceImportTimes: Map<String, Long> = emptyMap(),
    val roundSeed: Long? = null,
    val excludedPuzzleTypes: Set<PuzzleFilter> = emptySet(),
)

data class EngineResult(
    val bestMove: String,
    val mateIn: Int? = null,
    val centipawns: Int? = null,
    val principalVariation: List<String> = emptyList(),
)

data class GamePosition(
    val ply: Int,
    val fen: String,
    val sideToMove: String,
    val moveUci: String,
)

data class PositionAnalysisRecord(
    val gameId: String,
    val ply: Int,
    val fen: String,
    val playedMove: String,
    val moveSignalWeight: Double,
    val candidateSelectionWeight: Double,
    val shallowBestMove: String,
    val shallowPrincipalVariation: List<String>,
    val evaluationBeforeCp: Int?,
    val evaluationBeforeMate: Int?,
    val evaluationAfterCp: Int?,
    val evaluationAfterMate: Int?,
    val evaluationSwingCp: Int,
    val verifiedDepth: Int? = null,
    val confirmedBestMove: String? = null,
    val confirmedPrincipalVariation: List<String> = emptyList(),
    val confirmedCp: Int? = null,
    val confirmedMate: Int? = null,
    val insightKind: PuzzleKind? = null,
)

data class GameAnalysisResult(
    val game: ChessGame,
    val username: String,
    val positions: List<PositionAnalysisRecord>,
    val puzzles: List<Puzzle>,
    val testedConditions: Set<PuzzleCondition> = emptySet(),
)

data class CloudSnapshot(
    val username: String,
    val updatedAt: Long,
    val gameCount: Int,
    val puzzles: List<Puzzle>,
)
