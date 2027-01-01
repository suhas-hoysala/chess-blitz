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
        isFocusPainted = true
        isRolloverEnabled = true
        foreground = if (primary) Color(0x13, 0x28, 0x21) else Color(0xF5, 0xF1, 0xE8)
        font = font.deriveFont(java.awt.Font.BOLD, 13f)
        border = BorderFactory.createEmptyBorder(11, 18, 11, 18)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    }

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = when {
            !isEnabled -> Color(0x3B, 0x46, 0x40)
            model.isPressed -> if (primary) Color(0x6D, 0xA5, 0x88) else Color(0x32, 0x40, 0x38)
            model.isRollover -> if (primary) Color(0xB8, 0xDF, 0xC6) else Color(0x3A, 0x50, 0x43)
            primary -> Color(0x92, 0xC6, 0xAA)
            else -> Color(0x2C, 0x3B, 0x32)
        }
        g.fillRoundRect(0, 0, width, height, 14, 14)
        if (hasFocus()) {
            g.color = Color(0xF5, 0xF1, 0xE8)
            g.drawRoundRect(2, 2, width - 5, height - 5, 10, 10)
        }
        g.dispose()
        super.paintComponent(graphics)
    }
}
