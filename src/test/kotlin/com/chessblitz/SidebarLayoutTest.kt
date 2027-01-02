package com.chessblitz

import java.awt.Dimension
import javax.swing.JScrollPane
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertTrue

class SidebarLayoutTest {
    @Test fun `sidebar text wraps to viewport width and grows vertically at narrower widths`() {
        SwingUtilities.invokeAndWait {
            val text = WrappedText("A long game context and several tactical instructions must remain legible even when the game window is resized. VeryLongUnbrokenOpponentName123456789012345678901234567890", bold = true)
            val column = ScrollableColumn().apply { add(text) }
            column.size = Dimension(290, 600)
            val wide = text.preferredSize
            column.size = Dimension(150, 600)
            val narrow = text.preferredSize
            assertTrue(wide.width <= 290)
            assertTrue(narrow.width <= 150)
            assertTrue(narrow.height > wide.height, "wide=$wide narrow=$narrow")
            val scroller = JScrollPane(column)
            assertTrue(column.scrollableTracksViewportWidth)
            assertTrue(!column.scrollableTracksViewportHeight)
            scroller.setSize(170, 100)
            scroller.doLayout()
            column.setSize(scroller.viewport.extentSize.width, column.preferredSize.height)
            column.doLayout()
            assertTrue(text.width <= scroller.viewport.width)
        }
    }
}
