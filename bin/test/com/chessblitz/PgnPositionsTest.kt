package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertEquals

class PgnPositionsTest {
    @Test
    fun `parses standard mainline SAN into legal UCI moves and before-move FENs`() {
        val pgn = """
            [Event "Test"]
            [Result "*"]

            1. e4 e5 2. Nf3 Nc6 *
        """.trimIndent()

        val positions = PgnPositions.positions(pgn)

        assertEquals(listOf("e2e4", "e7e5", "g1f3", "b8c6"), positions.map(GamePosition::moveUci))
        assertEquals(listOf("white", "black", "white", "black"), positions.map(GamePosition::sideToMove))
        assertEquals(4, positions.map(GamePosition::fen).distinct().size)
    }

    @Test
    fun `uses a FEN setup position when provided`() {
        val pgn = """
            [SetUp "1"]
            [FEN "8/4k3/8/8/8/8/8/4K3 w - - 0 1"]
            [Result "*"]

            1. Kd2 *
        """.trimIndent()

        assertEquals(1, PgnPositions.positions(pgn).size)
    }
}
