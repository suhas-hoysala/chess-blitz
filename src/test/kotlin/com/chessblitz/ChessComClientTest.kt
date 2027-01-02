package com.chessblitz

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import com.fasterxml.jackson.databind.ObjectMapper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChessComClientTest {
    @Test
    fun `imports an archive game and parses its played positions for analysis`() {
        val mateInTwoFen = "k7/7p/1QK5/8/8/8/P7/8 w - - 0 1"
        val pgn = """[White "alice"]
[Black "bob"]
[SetUp "1"]
[FEN "$mateInTwoFen"]

1. Kd5 *"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val response = when (exchange.requestURI.path) {
                "/pub/player/alice" -> """{}"""
                "/pub/player/alice/games/archives" ->
                    """{"archives":["http://127.0.0.1:${server.address.port}/archive"]}"""
                "/archive" -> ObjectMapper().writeValueAsString(
                    mapOf(
                        "games" to (1..151).map { index ->
                            mapOf(
                                "url" to "https://www.chess.com/game/$index",
                                "pgn" to pgn,
                                "end_time" to 1_700_000_000 + index,
                                "white" to mapOf("username" to "alice", "result" to "win", "rating" to 1680),
                                "black" to mapOf("username" to "bob", "result" to "checkmated", "rating" to 1700),
                                "time_class" to "blitz",
                            )
                        } + listOf(
                            mapOf("url" to "https://www.chess.com/game/variant-1", "pgn" to pgn, "rules" to "chess960"),
                            mapOf("url" to "https://www.chess.com/game/variant-2", "pgn" to "[Variant \"Chess960\"]\n$pgn"),
                        ),
                    ),
                )
                else -> """{}"""
            }.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val client = ChessComClient(
                requestIntervalMillis = 0,
                apiBaseUrl = "http://127.0.0.1:${server.address.port}/pub",
            )
            val imported = client.fetchSampledGames("alice", archiveCount = null, seed = 41L)

            assertEquals(151, imported.size)
            assertEquals(imported.map(ChessGame::id),
                client.fetchSampledGames("alice", archiveCount = null, seed = 41L).map(ChessGame::id))
            assertTrue(imported.map(ChessGame::id) !=
                client.fetchSampledGames("alice", archiveCount = null, seed = 42L).map(ChessGame::id))
            assertEquals("https://www.chess.com/game/1", imported.single { it.id.endsWith("/1") }.id)
            assertEquals("alice", imported.first().white)
            assertEquals(1680, imported.first().whiteRating)
            assertEquals(1700, imported.first().blackRating)
            val positions = PgnPositions.positions(imported.first().pgn)
            assertEquals(1, positions.size)
            assertEquals("c6d5", positions.single().moveUci)
            val engine = object : AnalysisEngine {
                override fun analyze(fen: String, depth: Int): EngineResult =
                    if (fen == mateInTwoFen) {
                        EngineResult("b6a6", mateIn = 2, principalVariation = listOf("b6a6", "a8b8", "a6b7"))
                    } else {
                        EngineResult("a8b8", centipawns = 0)
                    }
            }
            val puzzles = imported.take(3).flatMap { PuzzleAnalyzer(engine).analyzeGame(it, "alice") }

            assertEquals(3, puzzles.size)
            assertEquals(3, puzzles.map(Puzzle::gameId).distinct().size)
            assertTrue(puzzles.all { it.mateIn == 2 })
            assertTrue(puzzles.all { puzzle ->
                puzzle.mateIn?.let { MatePuzzleVerifier.verifies(puzzle.fen, puzzle.solutionLine, it) } == true
            })
        } finally {
            server.stop(0)
        }
    }
}
