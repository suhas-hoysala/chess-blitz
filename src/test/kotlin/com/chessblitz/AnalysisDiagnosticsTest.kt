package com.chessblitz

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class AnalysisDiagnosticsTest {
    @TempDir lateinit var directory: Path

    @Test fun `persistent error records root cause and stack while redacting credentials`() {
        val log = AnalysisDiagnostics(directory, "desktop-analysis.log")
        val cause = IllegalStateException("Connection rejected: postgres://alice:supersecret@host/db?auth=topsecret")
        val exception = ExecutionException(IllegalStateException("Game 42 failed: password=hidden", cause))
        val recorded = log.error("Background analysis failed at ply 12", exception)
        assertContains(recorded, "Background analysis failed at ply 12")
        assertContains(recorded, "Caused by: java.lang.IllegalStateException")
        assertContains(recorded, "Connection rejected")
        assertContains(recorded, "postgres://[REDACTED]@host/db?[REDACTED]")
        listOf("supersecret", "topsecret", "hidden").forEach { assertFalse(recorded.contains(it)) }
        assertEquals(recorded, log.lastFailure)
        val saved = Files.readString(log.file)
        assertContains(saved, recorded)
        val reopened = AnalysisDiagnostics(directory, "desktop-analysis.log")
        reopened.info("Next session")
        assertContains(Files.readString(reopened.file), "Background analysis failed")
    }

    @Test fun `logs rotate and unavailable disk does not lose the in-memory error`() {
        val log = AnalysisDiagnostics(directory, "database-builder.log", maxBytes = 140)
        log.info("first entry")
        log.info("second entry".repeat(12))
        assertContains(Files.readString(log.file.resolveSibling("database-builder.log.1")), "first entry")
        assertContains(Files.readString(log.file), "second entry")

        val notDirectory = directory.resolve("file")
        Files.writeString(notDirectory, "not a directory")
        val unavailable = AnalysisDiagnostics(notDirectory, "desktop-analysis.log")
        val report = unavailable.error("Database failed", IllegalStateException("test"))
        assertContains(report, "Database failed")
        assertEquals(report, unavailable.lastFailure)
        assertNotNull(unavailable.writeFailure)
    }
}
