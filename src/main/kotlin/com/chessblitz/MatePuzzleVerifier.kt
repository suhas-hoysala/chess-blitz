package com.chessblitz

object MatePuzzleVerifier {
    fun verifies(fen: String, line: List<String>, mateIn: Int): Boolean =
        com.chessblitz.domain.MatePuzzleVerifier.verifies(fen, line, mateIn)
}

fun Puzzle.isVerifiedMatePuzzle(): Boolean {
    val verifiedMateIn = mateIn ?: return false
    if (kind !in setOf(PuzzleKind.MISSED_MATE, PuzzleKind.FOUND_MATE) || verifiedMateIn !in 1..2) return false
    return MatePuzzleVerifier.verifies(fen, solutionLine, verifiedMateIn) &&
        solutionLine.firstOrNull()?.let { it.equals(solutionUci, ignoreCase = true) } == true
}

fun Puzzle.isVerifiedPuzzle(): Boolean = verified

object PuzzleReadiness {
    const val MINIMUM_PUZZLES = 10

    fun verifiedCount(puzzles: List<Puzzle>): Int =
        puzzles.filter(Puzzle::isVerifiedPuzzle).distinctBy(Puzzle::id).size

    fun isReady(puzzles: List<Puzzle>): Boolean = verifiedCount(puzzles) >= MINIMUM_PUZZLES
}
