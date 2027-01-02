package com.chessblitz

import com.chessblitz.domain.ChessPosition
import java.awt.FlowLayout
import javax.swing.JLabel
import javax.swing.JPanel

internal data class ReviewPosition(val fen: String, val lastMove: String? = null)

/** Replay only the solution, without ever modifying the round controller or its clock. */
internal class PuzzleMoveReview(puzzle: Puzzle, atEnd: Boolean, defensiveMove: String? = null) {
    private val positions = buildList {
        val board = ChessPosition.fromFen(puzzle.fen)
        add(ReviewPosition(board.fen()))
        val moves = if (puzzle.kind == PuzzleKind.AVOID_MATE && defensiveMove != null &&
            puzzle.goodMoves.any { it.equals(defensiveMove, true) }) listOf(defensiveMove) else puzzle.solutionLine
        for (move in moves) {
            if (!board.play(move)) break
            add(ReviewPosition(board.fen(), move))
        }
    }
    val total: Int get() = positions.lastIndex
    var index: Int = if (atEnd) total else 0
        private set
    val current: ReviewPosition get() = positions[index]
    val canPrevious: Boolean get() = index > 0
    val canNext: Boolean get() = index < total

    fun previous() { if (canPrevious) index-- }
    fun next() { if (canNext) index++ }
}

internal class PuzzleReviewControls(
    private val display: (ReviewPosition) -> Unit,
) : JPanel(FlowLayout(FlowLayout.CENTER, 12, 0)) {
    private val previous = ChessButton("← Previous move")
    private val next = ChessButton("Next move →")
    private val positionLabel = JLabel("Review after attempt").apply {
        foreground = java.awt.Color(0xB5, 0xC7, 0xC0)
    }
    private var review: PuzzleMoveReview? = null

    init {
        isOpaque = false
        previous.toolTipText = "Step back one move in the solution"
        next.toolTipText = "Step forward one move in the solution"
        previous.accessibleContext.accessibleName = "Previous move"
        next.accessibleContext.accessibleName = "Next move"
        add(previous)
        add(positionLabel)
        add(next)
        previous.addActionListener { review?.previous(); render() }
        next.addActionListener { review?.next(); render() }
        clear()
    }

    fun showSolution(puzzle: Puzzle, solved: Boolean, defensiveMove: String? = null) {
        review = PuzzleMoveReview(puzzle, atEnd = solved, defensiveMove = defensiveMove)
        render()
    }

    fun clear() {
        review = null
        previous.isEnabled = false
        next.isEnabled = false
        positionLabel.text = "Review after attempt"
    }

    private fun render() {
        val replay = review ?: return
        previous.isEnabled = replay.canPrevious
        next.isEnabled = replay.canNext
        positionLabel.text = "Move ${replay.index} / ${replay.total}" +
            (replay.current.lastMove?.let { " · $it" } ?: "")
        display(replay.current)
    }
}
