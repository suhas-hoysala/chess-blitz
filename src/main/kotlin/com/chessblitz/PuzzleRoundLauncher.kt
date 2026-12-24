package com.chessblitz

import javax.swing.JTabbedPane

class PuzzleRoundLauncher(
    private val tabs: JTabbedPane,
    private val session: PuzzleRoundSession,
    private val puzzleTabIndex: Int = 1,
) {
    init {
        require(puzzleTabIndex in 0 until tabs.tabCount) { "Puzzle tab is not available." }
    }

    fun start(puzzles: List<Puzzle>): RoundSnapshot {
        val snapshot = session.start(puzzles)
        tabs.selectedIndex = puzzleTabIndex
        return snapshot
    }

    fun advance(): RoundSnapshot {
        val snapshot = session.advance()
        tabs.selectedIndex = puzzleTabIndex
        return snapshot
    }
}
