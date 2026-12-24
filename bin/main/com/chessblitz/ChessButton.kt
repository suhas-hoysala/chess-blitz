package com.chessblitz

import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JButton
import javax.swing.BorderFactory

class ChessButton(text: String, private val primary: Boolean = false) : JButton(text) {
    init {
        isOpaque = false
        isContentAreaFilled = false
        isBorderPainted = false
        isFocusPainted = false
        isRolloverEnabled = true
        foreground = Color(0xF5, 0xF7, 0xF2)
        font = font.deriveFont(java.awt.Font.BOLD, 13f)
        border = BorderFactory.createEmptyBorder(11, 18, 11, 18)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = when {
            !isEnabled -> Color(0x3B, 0x46, 0x40)
            model.isPressed -> if (primary) Color(0x3D, 0x7C, 0x65) else Color(0x32, 0x40, 0x38)
            model.isRollover -> if (primary) Color(0x6C, 0xB7, 0x92) else Color(0x3A, 0x50, 0x43)
            primary -> Color(0x54, 0x9B, 0x78)
            else -> Color(0x2C, 0x3B, 0x32)
        }
        g.fillRoundRect(0, 0, width, height, 14, 14)
        g.dispose()
        super.paintComponent(graphics)
    }
}
