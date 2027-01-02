package com.chessblitz

/** A round can be started independently of how the desktop screen is presented. */
class PuzzleRoundLauncher(
    private val session: PuzzleRoundSession,
    private val showPlay: () -> Unit,
) {
    fun start(puzzles: List<Puzzle>): RoundSnapshot {
        val snapshot = session.start(puzzles)
        showPlay()
        return snapshot
    }

    fun advance(): RoundSnapshot {
        val snapshot = session.advance()
        showPlay()
        return snapshot
    }
}
