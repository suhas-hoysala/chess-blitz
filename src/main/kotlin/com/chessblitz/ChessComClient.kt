package com.chessblitz

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.TimeUnit

class ChessComClient(
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build(),
    private val mapper: ObjectMapper = ObjectMapper(),
    private val requestIntervalMillis: Long = 1_000,
    private val apiBaseUrl: String = "https://api.chess.com/pub",
) {
    @Volatile
    private var lastRequestNanos = 0L

    fun fetchSampledGames(username: String, archiveCount: Int?, seed: Long): List<ChessGame> =
        fetchGameBatches(username, archiveCount, seed).flatten().distinctBy(ChessGame::id).toList()

    /** Read one complete monthly archive at a time; no per-source game or puzzle cap. */
    fun fetchGameBatches(username: String, archiveCount: Int?, seed: Long): Sequence<List<ChessGame>> = sequence {
        val safeName = username.trim().lowercase()
        require(safeName.matches(Regex("[a-z0-9_-]{1,25}"))) { "Enter a valid Chess.com username." }
        val player = getJson("${apiBaseUrl.trimEnd('/')}/player/${encode(safeName)}")
        if (player.has("error")) throw IllegalStateException(player.path("error").asText("Chess.com player not found."))
        val archiveUrls = getJson("${apiBaseUrl.trimEnd('/')}/player/${encode(safeName)}/games/archives")
            .path("archives")
            .elements()
            .asSequence()
            .toList()
            .map { it.asText() }
            .sorted()
        val archives = (if (archiveCount == null) archiveUrls else
            ArchiveSampler.sampleArchives(archiveUrls, archiveCount, seed))
            .shuffled(java.util.Random(seed xor safeName.hashCode().toLong()))
        for (archive in archives) {
            // Consume and close the HTTP body before yielding, even if an optional
            // caller target stops the import partway through the catalog.
            yield(gamesFromArchive(archive).toList().sortedBy(ChessGame::id)
                .shuffled(java.util.Random(seed xor archive.hashCode().toLong())))
        }
    }

    private fun parseGame(node: JsonNode): ChessGame? {
        val pgn = node.path("pgn").asText("")
        val url = node.path("url").asText("")
        val rules = node.path("rules").asText("")
        if (pgn.isBlank() || url.isBlank() || (rules.isNotBlank() && !rules.equals("chess", true)) ||
            !PgnPositions.isStandardChess(pgn)) return null
        val white = node.path("white").path("username").asText("White")
        val black = node.path("black").path("username").asText("Black")
        return ChessGame(
            id = url,
            url = url,
            pgn = pgn,
            endTime = node.path("end_time").asLong(0),
            white = white,
            black = black,
            whiteResult = node.path("white").path("result").asText(""),
            blackResult = node.path("black").path("result").asText(""),
            timeClass = node.path("time_class").asText("unknown"),
            whiteRating = node.path("white").path("rating").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.intValue(),
            blackRating = node.path("black").path("rating").takeIf { it.isIntegralNumber && it.canConvertToInt() }?.intValue(),
        )
    }

    private fun getJson(url: String): JsonNode {
        val response = http.send(request(url), HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("Chess.com request failed (${response.statusCode()}).")
        }
        return mapper.readTree(response.body())
    }

    private fun gamesFromArchive(url: String): Sequence<ChessGame> = sequence {
        val response = http.send(request(url), HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { body ->
            if (response.statusCode() !in 200..299) {
                throw IllegalStateException("Chess.com request failed (${response.statusCode()}).")
            }
            mapper.factory.createParser(body).use { parser ->
                if (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                    throw IllegalStateException("Chess.com returned an invalid archive.")
                }
                while (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.END_OBJECT) {
                    check(parser.currentToken() != null) { "Chess.com returned a truncated archive." }
                    val field = parser.currentName()
                    val token = parser.nextToken()
                    if (field == "games" && token == com.fasterxml.jackson.core.JsonToken.START_ARRAY) {
                        while (parser.nextToken() != com.fasterxml.jackson.core.JsonToken.END_ARRAY) {
                            check(parser.currentToken() != null) { "Chess.com returned a truncated game list." }
                            val game = parseGame(mapper.readTree(parser))
                            if (game != null) yield(game)
                        }
                    } else {
                        parser.skipChildren()
                    }
                }
            }
        }
    }

    private fun request(url: String): HttpRequest {
        awaitRequestSlot()
        return HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .header("User-Agent", "ChessBlitz/0.1 (public Chess.com game archive client)")
            .header("Accept", "application/json")
            .GET()
            .build()
    }

    @Synchronized
    private fun awaitRequestSlot() {
        if (requestIntervalMillis <= 0 || lastRequestNanos == 0L) {
            lastRequestNanos = System.nanoTime()
            return
        }
        val intervalNanos = TimeUnit.MILLISECONDS.toNanos(requestIntervalMillis)
        val remaining = intervalNanos - (System.nanoTime() - lastRequestNanos)
        if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining)
        lastRequestNanos = System.nanoTime()
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

}
