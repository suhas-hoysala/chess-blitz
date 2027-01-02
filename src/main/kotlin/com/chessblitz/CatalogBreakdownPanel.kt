package com.chessblitz

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Font
import java.awt.GridLayout
import java.text.NumberFormat
import javax.swing.BorderFactory
import javax.swing.JLabel
import javax.swing.JPanel

/** Count distinct verified puzzles across the whole local/online catalog, not the round filters. */
internal data class CatalogBreakdown(val total: Int, val counts: Map<PuzzleFilter, Int>) {
    companion object {
        fun from(puzzles: List<Puzzle>): CatalogBreakdown {
            val verified = PuzzleSelection.eligible(puzzles, emptySet())
            return CatalogBreakdown(verified.size, PuzzleFilter.entries.associateWith { filter ->
                verified.count(filter::matches)
            })
        }
    }
}

/** A fixed catalog header above the scrolling activity log. */
internal class CatalogBreakdownPanel : JPanel(BorderLayout(0, 10)) {
    private val muted = Color(0xB5, 0xC7, 0xC0)
    private val textColor = Color(0xF5, 0xF1, 0xE8)
    private val totalLabel = JLabel().apply {
        foreground = textColor
        font = Font("Dialog", Font.BOLD, 17)
    }
    private val values = PuzzleFilter.entries.associateWith {
        JLabel("0").apply {
            name = it.name
            foreground = textColor
            font = Font("Dialog", Font.BOLD, 17)
        }
    }
    init {
        background = Color(0x20, 0x30, 0x2E)
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Color(0x3B, 0x52, 0x4E)),
            BorderFactory.createEmptyBorder(12, 16, 12, 16),
        )
        add(JPanel(BorderLayout(0, 4)).apply {
            isOpaque = false
            add(totalLabel, BorderLayout.NORTH)
            add(JLabel("Mate-length and found/missed counts overlap.").apply {
                foreground = muted
                font = Font("Dialog", Font.PLAIN, 12)
            }, BorderLayout.SOUTH)
        }, BorderLayout.NORTH)
        add(JPanel(GridLayout(0, 4, 12, 7)).apply {
            isOpaque = false
            PuzzleFilter.entries.forEach { filter ->
                add(JPanel(BorderLayout(0, 2)).apply {
                    isOpaque = false
                    add(JLabel(filter.label).apply {
                        foreground = muted
                        font = Font("Dialog", Font.PLAIN, 12)
                    }, BorderLayout.NORTH)
                    add(values.getValue(filter), BorderLayout.CENTER)
                })
            }
        }, BorderLayout.CENTER)
        update(CatalogBreakdown.from(emptyList()))
    }

    fun update(breakdown: CatalogBreakdown) {
        val format = NumberFormat.getIntegerInstance()
        totalLabel.text = "Verified catalog · ${format.format(breakdown.total)} puzzles"
        values.forEach { (filter, label) ->
            label.text = format.format(breakdown.counts[filter] ?: 0)
        }
    }
}
