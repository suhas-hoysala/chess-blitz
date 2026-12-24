package com.chessblitz

import java.awt.Color
import java.awt.Dimension
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.RenderingHints
import javax.swing.JPanel

class ChessHeroBanner(private val image: Image?) : JPanel() {
    init {
        isOpaque = true
        background = Color(0x15, 0x20, 0x1B)
        preferredSize = Dimension(0, 136)
    }

    override fun paintComponent(graphics: Graphics) {
        super.paintComponent(graphics)
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        image?.let {
            val scale = maxOf(width.toDouble() / it.getWidth(null), height.toDouble() / it.getHeight(null))
            val imageWidth = (it.getWidth(null) * scale).toInt()
            val imageHeight = (it.getHeight(null) * scale).toInt()
            g.drawImage(it, (width - imageWidth) / 2, (height - imageHeight) / 2, imageWidth, imageHeight, null)
        }
        g.paint = GradientPaint(
            0f, 0f, Color(0x10, 0x1A, 0x16, 238),
            width.toFloat(), 0f, Color(0x10, 0x1A, 0x16, 105),
        )
        g.fillRect(0, 0, width, height)
        g.dispose()
    }
}
