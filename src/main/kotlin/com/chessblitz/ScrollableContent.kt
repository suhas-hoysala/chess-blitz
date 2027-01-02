package com.chessblitz

import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.BoxLayout
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.text.View
import kotlin.math.ceil

/** A vertical column that is always as wide as its viewport, never clips a wide child. */
internal class ScrollableColumn : JPanel(), Scrollable {
    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                components.forEach { it.invalidate() }
                revalidate()
            }
        })
    }
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = 18
    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
        ((if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width) - 18).coerceAtLeast(18)
}

/** A wrapping text area whose height follows the available sidebar width, including long tokens. */
internal class WrappedText(text: String = "", bold: Boolean = false) : JTextArea(text) {
    init {
        isEditable = false
        isOpaque = false
        isFocusable = false
        lineWrap = true
        wrapStyleWord = true
        border = null
        foreground = Color(0xF5, 0xF1, 0xE8)
        font = Font("Dialog", if (bold) Font.BOLD else Font.PLAIN, if (bold) 16 else 14)
        alignmentX = 0f
    }

    override fun getPreferredSize(): Dimension {
        val available = parent?.width?.takeIf { it > 0 } ?: width.takeIf { it > 0 } ?: 260
        val padding = insets
        val innerWidth = (available - padding.left - padding.right).coerceAtLeast(1)
        val view = (ui as? javax.swing.plaf.TextUI)?.getRootView(this) ?: return super.getPreferredSize()
        view.setSize(innerWidth.toFloat(), Float.MAX_VALUE)
        val height = ceil(view.getPreferredSpan(View.Y_AXIS)).toInt().coerceAtLeast(fontMetricsHeight())
        return Dimension(available, height + padding.top + padding.bottom + 2)
    }

    private fun fontMetricsHeight(): Int = getFontMetrics(font).height
    override fun getMinimumSize() = Dimension(0, preferredSize.height)
    override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
}
