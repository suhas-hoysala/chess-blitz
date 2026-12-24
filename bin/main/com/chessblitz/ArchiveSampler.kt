package com.chessblitz

import java.util.Random

object ArchiveSampler {
    /**
     * Chooses one archive uniformly from each chronological stratum. A fixed seed makes
     * repeated imports reproducible while spreading the sample across the full archive.
     */
    fun sampleArchives(archives: List<String>, count: Int, seed: Long): List<String> {
        if (count <= 0 || archives.isEmpty()) return emptyList()
        if (archives.size <= count) return archives.toList()
        val sampleCount = count.coerceAtMost(archives.size)
        val random = Random(seed)
        return (0 until sampleCount).map { stratum ->
            val start = stratum * archives.size / sampleCount
            val end = (stratum + 1) * archives.size / sampleCount
            archives[random.nextInt(start, end)]
        }
    }

    fun sampleGames(games: List<ChessGame>, limit: Int, seed: Long): List<ChessGame> =
        games.distinctBy(ChessGame::id).shuffled(Random(seed)).take(limit.coerceAtLeast(0))

    fun reservoirSample(games: Sequence<ChessGame>, limit: Int, seed: Long): List<ChessGame> {
        val capacity = limit.coerceAtLeast(0)
        if (capacity == 0) return emptyList()
        val random = Random(seed)
        val sample = ArrayList<ChessGame>(capacity)
        var seen = 0L
        for (game in games) {
            seen++
            if (sample.size < capacity) {
                sample += game
            } else {
                val slot = random.nextLong(seen)
                if (slot < capacity) sample[slot.toInt()] = game
            }
        }
        return sample
    }
}
