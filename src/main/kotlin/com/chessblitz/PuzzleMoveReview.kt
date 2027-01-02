package com.chessblitz

import com.chessblitz.domain.ChessPosition
import java.awt.FlowLayout
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.Timer

internal data class ReviewPosition(val fen: String, val lastMove: String? = null)

/** Read-only replay, independent of the round controller and its clock. */
internal class PuzzleMoveReview private constructor(fen: String, moves: List<String>, atEnd: Boolean) {
    constructor(puzzle: Puzzle, atEnd: Boolean, defensiveMove: String? = null, playedLine: List<String> = emptyList()) : this(
        puzzle.fen,
        when {
            atEnd && playedLine.isNotEmpty() -> playedLine
            puzzle.kind == PuzzleKind.AVOID_MATE && defensiveMove != null &&
                puzzle.goodMoves.any { it.equals(defensiveMove, true) } -> listOf(defensiveMove)
            else -> puzzle.solutionLine
        },
        atEnd,
    )

    companion object {
        fun blunder(puzzle: Puzzle): PuzzleMoveReview? {
            if (puzzle.kind != PuzzleKind.AVOID_MATE) return null
            val line = DefensePuzzleVerifier.matingLine(puzzle.fen, puzzle.originalMove)
            if (line.isEmpty()) return null
            return PuzzleMoveReview(puzzle.fen, line, atEnd = false)
        }
    }

    private val positions = buildList {
        val board = ChessPosition.fromFen(fen)
        add(ReviewPosition(board.fen()))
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
    private val blunderDelayMillis: Int = 1200,
    private val display: (ReviewPosition) -> Unit,
) : JPanel(FlowLayout(FlowLayout.CENTER, 12, 0)) {
    private val previous = ChessButton("← Previous move")
    private val next = ChessButton("Next move →")
    private val positionLabel = JLabel("Review after attempt").apply {
        foreground = java.awt.Color(0xB5, 0xC7, 0xC0)
    }
    private var review: PuzzleMoveReview? = null
    private var showingBlunder = false
    private var replayTimer: Timer? = null

    init {
        isOpaque = false
        previous.toolTipText = "Step back one move in the replay"
        next.toolTipText = "Step forward one move in the replay"
        previous.accessibleContext.accessibleName = "Previous move"
        next.accessibleContext.accessibleName = "Next move"
        add(previous)
        add(positionLabel)
        add(next)
        previous.addActionListener { stopReplay(); review?.previous(); render() }
        next.addActionListener { stopReplay(); review?.next(); render() }
        clear()
    }

    fun showSolution(puzzle: Puzzle, solved: Boolean, defensiveMove: String? = null, playedLine: List<String> = emptyList()) {
        stopReplay()
        showingBlunder = false
        review = PuzzleMoveReview(puzzle, atEnd = solved, defensiveMove = defensiveMove, playedLine = playedLine)
        render()
    }

    /** Show the original move first, then automatically play the mating response.
     * Manual navigation or switching puzzles stops the pending reply.
     */
    fun showBlunder(puzzle: Puzzle): Boolean {
        val replay = PuzzleMoveReview.blunder(puzzle) ?: return false
        stopReplay()
        showingBlunder = true
        review = replay
        replay.next()
        render()
        replayTimer = Timer(blunderDelayMillis) {
            stopReplay()
            if (review === replay) {
                replay.next()
                render()
            }
        }.apply {
            isRepeats = false
            start()
        }
        return true
    }

    private fun stopReplay() {
        replayTimer?.stop()
        replayTimer = null
    }

    fun clear() {
        stopReplay()
        showingBlunder = false
        review = null
        previous.isEnabled = false
        next.isEnabled = false
        positionLabel.text = "Review after attempt"
    }

    private fun render() {
        val replay = review ?: return
        previous.isEnabled = replay.canPrevious
        next.isEnabled = replay.canNext
        val label = if (!showingBlunder) "Move ${replay.index} / ${replay.total}" else when (replay.index) {
            0 -> "Before blunder"
            1 -> "Blunder"
            else -> "Checkmate"
        }
        positionLabel.text = label +
            (replay.current.lastMove?.let { " · $it" } ?: "")
        display(replay.current)
    }
}
