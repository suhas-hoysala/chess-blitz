package com.chessblitz

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

interface CloudSync {
    fun isConfigured(): Boolean
    fun sync(snapshot: CloudSnapshot): String
}

class FirebaseRestSync(
    private val databaseUrl: String?,
    private val authToken: String?,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build(),
) : CloudSync {
    private val mapper = jacksonObjectMapper()

    override fun isConfigured(): Boolean = !databaseUrl.isNullOrBlank()

    override fun sync(snapshot: CloudSnapshot): String {
        val base = databaseUrl?.trimEnd('/')
            ?: return "Cloud sync is not configured; data remains local."
        val user = URLEncoder.encode(snapshot.username.lowercase(), StandardCharsets.UTF_8)
        val tokenQuery = authToken?.takeIf(String::isNotBlank)?.let {
            "?auth=${URLEncoder.encode(it, StandardCharsets.UTF_8)}"
        }.orEmpty()
        val request = HttpRequest.newBuilder(URI.create("$base/users/$user.json$tokenQuery"))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(snapshot)))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("Firebase sync failed (${response.statusCode()}). Check database URL and security rules.")
        }
        return "Cloud sync complete."
    }
}
