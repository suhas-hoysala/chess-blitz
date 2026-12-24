package com.chessblitz

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ChessBoardPanelTest {
    @Test
    fun `hinted square is painted with a yellow overlay`() {
        val panel = ChessBoardPanel().apply {
            setSize(480, 480)
            setPosition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", false, true) {}
        }
        val before = paint(panel).getRGB(244, 364)

        panel.setHintSquares(setOf("E2"))

        val after = paint(panel).getRGB(244, 364)
        assertNotEquals(before, after)
        assertTrue((after shr 16 and 0xFF) > (before shr 16 and 0xFF))
    }

    @Test
    fun `wrong move source square flashes red`() {
        val panel = ChessBoardPanel().apply {
            setSize(480, 480)
            setPosition("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1", false, true) {}
            flashWrongSquare("E2")
        }

        val pixel = paint(panel).getRGB(245, 365)
        val red = pixel shr 16 and 0xFF
        val green = pixel shr 8 and 0xFF
        val blue = pixel and 0xFF
        assertTrue(red > green * 1.4)
        assertTrue(red > blue * 1.4)
    }

    private fun paint(panel: ChessBoardPanel): BufferedImage {
        val image = BufferedImage(480, 480, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        panel.paint(graphics)
        graphics.dispose()
        return image
    }
}
