package com.chessblitz

import com.chessblitz.domain.ChessPosition
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JPanel
import javax.swing.Timer

class ChessBoardPanel : JPanel() {
    private var board = ChessPosition.initial()
    private var selected: String? = null
    private var legalDestinations: Set<String> = emptySet()
    private var hintedSquares: Set<String> = emptySet()
    private var lastMoveSquares: Set<String> = emptySet()
    private var flashSquare: String? = null
    private var flashVisible = false
    private var flashCount = 0
    private var flashTimer: Timer? = null
    private var blackAtBottom = false
    private var inputEnabled = false
    private var moveListener: ((String) -> Unit)? = null
    private val lightSquare = Color(0xF2, 0xE9, 0xD7)
    private val darkSquare = Color(0x82, 0xA5, 0x92)

    init {
        preferredSize = Dimension(480, 480)
        minimumSize = Dimension(320, 320)
        background = Color(0x17, 0x22, 0x21)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) = onSquareClick(event.x, event.y)
        })
    }

    fun setPosition(fen: String, blackToMove: Boolean, enabled: Boolean, listener: (String) -> Unit) {
        board = ChessPosition.fromFen(fen)
        selected = null
        legalDestinations = emptySet()
        hintedSquares = emptySet()
        lastMoveSquares = emptySet()
        clearWrongMoveFlash()
        blackAtBottom = blackToMove
        inputEnabled = enabled
        moveListener = listener
        repaint()
    }

    fun setInputEnabled(enabled: Boolean) {
        inputEnabled = enabled
        if (!enabled) { selected = null; legalDestinations = emptySet() }
        repaint()
    }

    fun setLastMove(uci: String?) {
        lastMoveSquares = uci?.lowercase()?.takeIf { it.matches(Regex("[a-h][1-8][a-h][1-8][qrbn]?")) }
            ?.let { setOf(it.take(2), it.substring(2, 4)) }.orEmpty()
        repaint()
    }

    fun setHintSquares(squareNames: Set<String>) {
        hintedSquares = squareNames.map(String::lowercase).toSet()
        repaint()
    }

    fun flashWrongSquare(squareName: String) {
        val square = squareName.lowercase().takeIf { it.matches(Regex("[a-h][1-8]")) } ?: return
        flashTimer?.stop()
        flashSquare = square
        flashVisible = true
        flashCount = 0
        val timer = Timer(140) {
            flashCount++
            flashVisible = flashCount % 2 == 0
            if (flashCount >= 3) clearWrongMoveFlash()
            repaint()
        }
        flashTimer = timer
        timer.start()
        repaint()
    }

    private fun clearWrongMoveFlash() {
        flashTimer?.stop()
        flashTimer = null
        flashSquare = null
        flashVisible = false
        flashCount = 0
    }

    override fun paintComponent(graphics: Graphics) {
        super.paintComponent(graphics)
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val cell = minOf(width, height) / 8
        val left = (width - cell * 8) / 2
        val top = (height - cell * 8) / 2
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)

        for (row in 0..7) {
            for (column in 0..7) {
                val square = squareAt(row, column)
                val x = left + column * cell
                val y = top + row * cell
                g.color = if ((row + column) % 2 == 0) lightSquare else darkSquare
                g.fillRect(x, y, cell, cell)
                if (square in lastMoveSquares) {
                    g.color = Color(0xAF, 0xC7, 0x45, 160)
                    g.fillRect(x, y, cell, cell)
                }
                if (square in hintedSquares) {
                    g.color = Color(0xFF, 0xD5, 0x2A, 180)
                    g.fillRect(x, y, cell, cell)
                }
                if (square == flashSquare && flashVisible) {
                    g.color = Color(0xE5, 0x32, 0x32, 190)
                    g.fillRect(x, y, cell, cell)
                }
                if (selected == square) {
                    g.color = Color(0xF5, 0xD0, 0x4F, 155)
                    g.fillRect(x, y, cell, cell)
                }
                val piece = board.pieceAt(square)
                if (square in legalDestinations) {
                    g.color = Color(0x19, 0x2A, 0x20, 105)
                    if (piece == '\u0000') {
                        val radius = cell / 5
                        g.fillOval(x + (cell - radius) / 2, y + (cell - radius) / 2, radius, radius)
                    } else {
                        g.stroke = java.awt.BasicStroke(maxOf(2f, cell / 22f))
                        g.drawOval(x + 3, y + 3, cell - 6, cell - 6)
                    }
                }
                if (piece != '\u0000') {
                    PieceArt.image(piece)?.let { art ->
                        val padding = maxOf(1, (cell * 0.035).toInt())
                        val size = cell - 2 * padding
                        g.drawImage(art, x + padding, y + padding, size, size, null)
                    }
                }
                if (row == 7 || column == 0) {
                    val coordinate = when {
                        row == 7 && column == 0 -> "${square[0]}${square[1]}"
                        row == 7 -> square[0].toString()
                        else -> square[1].toString()
                    }
                    g.font = Font("Dialog", Font.BOLD, maxOf(10, (cell * 0.15).toInt()))
                    g.color = if ((row + column) % 2 == 0) Color(0x38, 0x55, 0x48) else Color(0x20, 0x32, 0x2B)
                    val metrics = g.fontMetrics
                    if (row == 7 && column == 0) {
                        g.drawString(coordinate.first().toString(), x + 3, y + cell - 3)
                        g.drawString(coordinate.last().toString(), x + 3, y + metrics.ascent + 1)
                    } else if (row == 7) {
                        g.drawString(coordinate, x + cell - metrics.stringWidth(coordinate) - 3, y + cell - 3)
                    } else {
                        g.drawString(coordinate, x + 3, y + metrics.ascent + 1)
                    }
                }
            }
        }
        g.dispose()
    }

    private fun onSquareClick(x: Int, y: Int) {
        if (!inputEnabled) return
        val cell = minOf(width, height) / 8
        if (cell <= 0) return
        val left = (width - cell * 8) / 2
        val top = (height - cell * 8) / 2
        if (x < left || y < top || x >= left + cell * 8 || y >= top + cell * 8) return
        val column = (x - left) / cell
        val row = (y - top) / cell
        if (column !in 0..7 || row !in 0..7) return
        val square = squareAt(row, column)
        val selectedSquare = selected
        if (selectedSquare == null) {
            val piece = board.pieceAt(square)
            if (belongsToSideToMove(piece)) {
                selected = square
                legalDestinations = board.legalMovesFrom(square).map { it.to() }.toSet()
            }
        } else {
            val choices = board.legalMoves().filter {
                it.from() == selectedSquare && it.to() == square
            }
            val move = if (choices.size > 1) {
                // Promotions can share source/destination squares. Let the player choose
                // so defensive underpromotions are as playable as queen promotions.
                val names = mapOf('q' to "Queen", 'r' to "Rook", 'b' to "Bishop", 'n' to "Knight")
                val labels = choices.map { names[it.uci().last()] ?: it.uci() }
                val chosen = javax.swing.JOptionPane.showInputDialog(this, "Promote pawn to:",
                    "Choose promotion", javax.swing.JOptionPane.QUESTION_MESSAGE, null,
                    labels.toTypedArray(), labels.first())
                if (chosen == null) return
                choices[labels.indexOf(chosen)]
            } else choices.firstOrNull()
            if (move != null) {
                val uci = move.uci()
                board.play(uci)
                selected = null
                legalDestinations = emptySet()
                repaint()
                moveListener?.invoke(uci)
            } else {
                val piece = board.pieceAt(square)
                if (belongsToSideToMove(piece)) {
                    selected = square
                    legalDestinations = board.legalMovesFrom(square).map { it.to() }.toSet()
                } else {
                    selected = null
                    legalDestinations = emptySet()
                }
            }
        }
        repaint()
    }

    private fun squareAt(row: Int, column: Int): String {
        val file = if (blackAtBottom) 'h' - column else 'a' + column
        val rank = if (blackAtBottom) '1' + row else '8' - row
        return "$file$rank"
    }

    private fun belongsToSideToMove(piece: Char): Boolean =
        piece != '\u0000' && (piece.isUpperCase() == (board.sideToMove() == "WHITE"))

}
