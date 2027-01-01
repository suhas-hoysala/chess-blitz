package com.chessblitz

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/** Same environment contract as the website, with an explicit desktop/server production opt-in. */
class PostgresConfig private constructor(
    private val jdbcUrl: String,
    private val properties: Properties,
) {
    fun connect(): Connection = DriverManager.getConnection(jdbcUrl, properties)

    companion object {
        fun from(values: Map<String, String>): PostgresConfig? {
            val url = values["POSTGRES_URL"]?.trim()?.takeIf { it.isNotEmpty() && it != "postgres://" }
                ?: values["POSTGRES_URL_NON_POOLING"]?.trim()?.takeIf { it.isNotEmpty() && it != "postgres://" }
                ?: return null
            val uri = try { URI.create(url) } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Invalid POSTGRES_URL.")
            }
            require(uri.scheme in setOf("postgres", "postgresql") && !uri.host.isNullOrBlank() &&
                !uri.path.isNullOrBlank() && uri.path != "/") { "POSTGRES_URL must be a PostgreSQL connection URL with a database." }
            val host = uri.host
            val local = host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
            val production = values["APP_ENV"] == "production" ||
                (values["VERCEL"] == "1" && values["NODE_ENV"] == "production")
            require(local || production) {
                "Local runs require a loopback PostgreSQL host. Set APP_ENV=production only on a trusted deployment."
            }
            val props = Properties()
            val userInfo = uri.rawUserInfo?.split(":", limit = 2)
            fun decode(value: String): String = URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8)
            (userInfo?.getOrNull(0)?.let(::decode) ?: values["POSTGRES_USER"])?.let { props.setProperty("user", it) }
            (userInfo?.getOrNull(1)?.let(::decode) ?: values["POSTGRES_PASSWORD"])?.let { props.setProperty("password", it) }
            // Never silently permit an unencrypted connection to a hosted database.
            val params = uri.rawQuery.orEmpty().split("&").filter { it.isNotBlank() }
                .map { it.split("=", limit = 2) }.associate { decode(it[0]) to decode(it.getOrElse(1) { "" }) }
            val requestedSsl = params["sslmode"]
            require(local || requestedSsl == null || requestedSsl in setOf("require", "verify-ca", "verify-full")) {
                "Hosted PostgreSQL requires sslmode=require, verify-ca, or verify-full."
            }
            props.setProperty("sslmode", requestedSsl ?: if (local) "disable" else "verify-full")
            props.setProperty("connectTimeout", "8")
            props.setProperty("socketTimeout", "30")
            // Allow common provider TLS/channel-binding parameters, not arbitrary JDBC options.
            params["channel_binding"]?.let { props.setProperty("channelBinding", it) }
            listOf("channelBinding", "sslrootcert", "sslcert", "sslkey").forEach { key ->
                params[key]?.let { props.setProperty(key, it) }
            }
            val port = if (uri.port == -1) 5432 else uri.port
            return PostgresConfig("jdbc:postgresql://$host:$port${uri.rawPath}", props)
        }
    }
}
