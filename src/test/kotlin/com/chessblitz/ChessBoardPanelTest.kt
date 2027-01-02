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

    @Test
    fun `last move highlights source and destination and clears when a new position is loaded`() {
        val panel = ChessBoardPanel().apply { setSize(480, 480) }
        val fen = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"
        panel.setPosition(fen, false, false) {}
        val before = paint(panel)
        panel.setLastMove("e2e4")
        val highlighted = paint(panel)
        assertNotEquals(before.getRGB(241, 361), highlighted.getRGB(241, 361))
        assertNotEquals(before.getRGB(241, 241), highlighted.getRGB(241, 241))
        panel.setPosition(fen, false, false) {}
        assertTrue(before.getRGB(241, 361) == paint(panel).getRGB(241, 361))
    }

    private fun paint(panel: ChessBoardPanel): BufferedImage {
        val image = BufferedImage(480, 480, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        panel.paint(graphics)
        graphics.dispose()
        return image
    }
}
