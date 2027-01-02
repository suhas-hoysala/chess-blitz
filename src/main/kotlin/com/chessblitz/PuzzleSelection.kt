package com.chessblitz

import java.util.Random

enum class PuzzleFilter(val label: String) {
    MATE_IN_ONE("Mate in one"),
    MATE_IN_TWO("Mate in two"),
    FOUND_MATE("Found mates"),
    MISSED_MATE("Missed mates"),
    AVOID_MATE("Prevent mate"),
    FORK("Forks"), PIN("Pins"), SKEWER("Skewers"),
    DISCOVERED_ATTACK("Discovered attacks"), DISCOVERED_CHECK("Discovered checks"),
    DOUBLE_CHECK("Double checks"), FORCED_DRAW("Forced draws"), AVOID_STALEMATE("Avoid stalemate");

    fun matches(puzzle: Puzzle): Boolean = when (this) {
        MATE_IN_ONE -> puzzle.forcedMateIn == 1
        MATE_IN_TWO -> puzzle.forcedMateIn == 2
        FOUND_MATE -> puzzle.kind == PuzzleKind.FOUND_MATE
        MISSED_MATE -> puzzle.kind == PuzzleKind.MISSED_MATE
        else -> puzzle.kind.name == name
    }
}

object PuzzleSelection {
    fun eligible(puzzles: List<Puzzle>, excluded: Set<PuzzleFilter>): List<Puzzle> =
        puzzles.filter { puzzle -> excluded.none { it.matches(puzzle) } && puzzle.isVerifiedPuzzle() }
            .distinctBy(Puzzle::id)

    /** Stable input ordering makes a seed reproducible even if storage returns rows differently. */
    fun round(
        puzzles: List<Puzzle>, excluded: Set<PuzzleFilter>, seed: Long,
        preferred: List<String>, games: List<ChessGame>, size: Int,
    ): List<Puzzle> = PuzzleSources.prioritise(
        eligible(puzzles, excluded).sortedBy(Puzzle::id).shuffled(Random(seed)),
        preferred, games,
    ).take(size)
}
