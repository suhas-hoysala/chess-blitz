package com.chessblitz

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/** Read-only deployment client. Database credentials never belong in distributed apps. */
class PuzzleCatalogClient(private val endpoint: String,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build()) {
    private data class Catalog(val puzzles: List<Puzzle>)
    fun fetch(usernames: List<String>): List<Puzzle> {
        val base = URI.create(endpoint)
        require(base.scheme == "https" || (base.scheme == "http" && base.host in setOf("localhost", "127.0.0.1", "[::1]"))) {
            "Puzzle catalog requires HTTPS or a local development URL."
        }
        require(base.rawFragment == null && base.rawUserInfo == null)
        val tags = URLEncoder.encode(usernames.joinToString(","), StandardCharsets.UTF_8)
        val uri = URI.create(endpoint + (if (base.rawQuery == null) "?" else "&") + "usernames=$tags&limit=500")
        val response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET().build(),
            HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Puzzle catalog request failed." }
        return jacksonObjectMapper().readValue<Catalog>(response.body()).puzzles
    }
}
