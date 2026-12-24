package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArchiveSamplerTest {
    @Test
    fun `archive sampling is reproducible and spans chronological strata`() {
        val archives = (0 until 120).map { "archive-$it" }

        val first = ArchiveSampler.sampleArchives(archives, count = 4, seed = 41L)
        val repeated = ArchiveSampler.sampleArchives(archives, count = 4, seed = 41L)

        assertEquals(first, repeated)
        assertEquals(4, first.distinct().size)
        assertTrue(first != ArchiveSampler.sampleArchives(archives, count = 4, seed = 42L))
        first.forEachIndexed { index, archive ->
            val archiveIndex = archives.indexOf(archive)
            assertTrue(archiveIndex in index * 30 until (index + 1) * 30)
        }
    }

    @Test
    fun `game sampling is reproducible and respects limit`() {
        val games = (0 until 40).map(::game)

        val sampled = ArchiveSampler.sampleGames(games, limit = 7, seed = 9L)

        assertEquals(7, sampled.size)
        assertEquals(sampled, ArchiveSampler.sampleGames(games, limit = 7, seed = 9L))
    }

    @Test
    fun `reservoir sampling is deterministic and bounded while consuming a sequence`() {
        var consumed = 0
        val games = sequence {
            repeat(10_000) {
                consumed++
                yield(game(it))
            }
        }

        val sampled = ArchiveSampler.reservoirSample(games, limit = 150, seed = 9L)

        assertEquals(150, sampled.size)
        assertEquals(10_000, consumed)
        assertEquals(
            sampled.map(ChessGame::id),
            ArchiveSampler.reservoirSample(sequence { yieldAll((0 until 10_000).map(::game)) }, 150, 9L)
                .map(ChessGame::id),
        )
    }

    private fun game(index: Int) = ChessGame(
        id = "game-$index",
        url = "https://www.chess.com/game/$index",
        pgn = "",
        endTime = index.toLong(),
        white = "alice",
        black = "opponent",
        whiteResult = "win",
        blackResult = "checkmated",
        timeClass = "blitz",
    )
}
