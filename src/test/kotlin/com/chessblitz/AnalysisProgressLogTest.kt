package com.chessblitz

import kotlin.test.Test
import kotlin.test.assertEquals

class AnalysisProgressLogTest {
    @Test
    fun `keeps recent passive analysis progress entries in order`() {
        val log = AnalysisProgressLog(capacity = 3)
        log.append("import started")
        log.append("archive fetched")
        log.append("analysis started")
        val visible = log.append("mate in two verified")

        assertEquals(
            listOf("archive fetched", "analysis started", "mate in two verified"),
            visible,
        )
        assertEquals(visible, log.snapshot())
    }
}
