package com.chessblitz

import com.chessblitz.domain.PuzzleRoundController
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Font
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.JLabel
import javax.swing.JPanel

/** Score stays visible even when the game details scroll. */
internal class RoundScorePanel : JPanel(BorderLayout(0, 8)) {
    private val muted = Color(0xB5, 0xC7, 0xC0)
    private val text = Color(0xF5, 0xF1, 0xE8)
    private val warning = Color(0xFF, 0xBD, 0x87)
    private val totalTitle = JLabel("Round score")
    private val totalValue = JLabel("0").apply { name = "roundPoints" }
    private val puzzleTitle = JLabel("This puzzle")
    private val puzzleValue = JLabel("0").apply { name = "puzzlePoints" }
    private val rules = JLabel().apply { name = "scoreRules"; font = Font("Dialog", Font.PLAIN, 12) }

    init {
        background = Color(0x13, 0x1E, 0x1D)
        border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
        add(JPanel(GridLayout(1, 2, 16, 0)).apply {
            isOpaque = false
            add(stat(totalTitle, totalValue))
            add(stat(puzzleTitle, puzzleValue))
        }, BorderLayout.CENTER)
        add(rules, BorderLayout.SOUTH)
        update(RoundSnapshot(RoundStatus.IDLE))
    }

    private fun stat(title: JLabel, value: JLabel) = JPanel(BorderLayout(0, 4)).apply {
        isOpaque = false
        title.foreground = muted
        title.font = Font("Dialog", Font.PLAIN, 12)
        value.foreground = text
        value.font = Font("Dialog", Font.BOLD, 26)
        add(title, BorderLayout.NORTH)
        add(value, BorderLayout.CENTER)
    }

    fun update(snapshot: RoundSnapshot) {
        totalTitle.text = if (snapshot.status == RoundStatus.COMPLETE) "Final score" else "Round score"
        puzzleTitle.text = if (snapshot.status == RoundStatus.COMPLETE) "Last puzzle" else "This puzzle"
        totalValue.text = snapshot.roundPoints.toString()
        puzzleValue.text = when {
            snapshot.puzzlePoints > 0 -> "+${snapshot.puzzlePoints}"
            else -> snapshot.puzzlePoints.toString()
        }
        totalValue.foreground = if (snapshot.roundPoints < 0) warning else text
        puzzleValue.foreground = if (snapshot.puzzlePoints < 0) warning else text
        val expired = snapshot.outOfTime && snapshot.status != RoundStatus.COMPLETE
        rules.foreground = if (expired) warning else muted
        rules.text = if (expired) "No more move points · hints −${PuzzleRoundController.HINT_COST}"
            else "+${PuzzleRoundController.POINTS_PER_CORRECT_MOVE} correct move · −${PuzzleRoundController.HINT_COST} per hint"
    }
}
