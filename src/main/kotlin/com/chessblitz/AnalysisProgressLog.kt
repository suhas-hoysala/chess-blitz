package com.chessblitz

class AnalysisProgressLog(private val capacity: Int = 300) {
    private val lines = ArrayDeque<String>()

    init {
        require(capacity > 0)
    }

    @Synchronized
    fun append(message: String): List<String> {
        lines.addLast(message)
        while (lines.size > capacity) lines.removeFirst()
        return lines.toList()
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()
}
