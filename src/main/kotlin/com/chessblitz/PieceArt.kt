package com.chessblitz

import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** Bundled, high-resolution Cburnett art, independent of installed fonts and network. */
object PieceArt {
    private val images: Map<Char, BufferedImage> = "KQRBNPkqrbnp".associateWith { piece ->
        val name = (if (piece.isUpperCase()) "w" else "b") + piece.uppercaseChar()
        val resource = requireNotNull(javaClass.getResource("/pieces/$name.png"))
        ImageIO.read(resource)
    }

    fun image(piece: Char): BufferedImage? = images[piece]
}
