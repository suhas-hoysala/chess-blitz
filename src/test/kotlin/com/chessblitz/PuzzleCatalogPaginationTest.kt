package com.chessblitz

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PuzzleCatalogPaginationTest {
    @Test fun `client follows every online catalog page past 500 puzzles`() {
        val requests = mutableListOf<String>()
        val mapper = jacksonObjectMapper()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/puzzles") { exchange ->
            val query = exchange.requestURI.rawQuery
            requests.add(query)
            val page = when {
                "cursor=second" in query -> mapOf("puzzles" to (501..1000).map(::puzzle), "nextCursor" to "third")
                "cursor=third" in query -> mapOf("puzzles" to listOf(puzzle(1000), puzzle(1001)), "nextCursor" to null)
                else -> mapOf("puzzles" to (1..500).map(::puzzle), "nextCursor" to "second")
            }
            val response = mapper.writeValueAsBytes(page)
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val puzzles = PuzzleCatalogClient("http://127.0.0.1:${server.address.port}/puzzles").fetch(listOf("alice"))
            assertEquals(1001, puzzles.size)
            assertEquals("p1001", puzzles.last().id)
            assertEquals(3, requests.size)
            assertEquals(true, requests.all { "usernames=alice" in it })
        } finally {
            server.stop(0)
        }
    }

    @Test fun `a repeated cursor fails rather than fetching forever`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val bytes = """{"puzzles":[],"nextCursor":"repeat"}""".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            assertFailsWith<IllegalStateException> {
                PuzzleCatalogClient("http://127.0.0.1:${server.address.port}/").fetch(emptyList())
            }
        } finally {
            server.stop(0)
        }
    }

    private fun puzzle(index: Int) = Puzzle(
        id = "p$index", gameId = "game-$index", fen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1",
        solutionUci = "b6a6", kind = PuzzleKind.MISSED_MATE, ply = 0, playedAt = index.toLong(),
        result = "win", opponent = "bob", gameUrl = "https://www.chess.com/game/test",
        explanation = "Mate in two", solutionLine = listOf("b6a6", "a8b8", "a6b7"), mateIn = 2,
    )
}
