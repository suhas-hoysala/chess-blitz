package com.chessblitz

/** Stable, versioned keys: a new condition (or changed definition) is independently pending. */
enum class PuzzleCondition(val kind: PuzzleKind? = null) {
    MATE,
    PREVENT_MATE,
    FORK(PuzzleKind.FORK),
    PIN(PuzzleKind.PIN),
    SKEWER(PuzzleKind.SKEWER),
    DISCOVERED_ATTACK(PuzzleKind.DISCOVERED_ATTACK),
    DISCOVERED_CHECK(PuzzleKind.DISCOVERED_CHECK),
    DOUBLE_CHECK(PuzzleKind.DOUBLE_CHECK),
    FORCED_DRAW(PuzzleKind.FORCED_DRAW),
    AVOID_STALEMATE(PuzzleKind.AVOID_STALEMATE);

    val key: String get() = "${name}:1"

    companion object {
        val legacy = setOf(MATE, PREVENT_MATE)
        val all = entries.toSet()
        val tactical = all - legacy
        fun forKind(kind: PuzzleKind) = tactical.firstOrNull { it.kind == kind }
        fun decode(value: String?) = value.orEmpty().split('|').filter(String::isNotBlank).toSet()
        fun encode(keys: Set<String>) = if (keys.isEmpty()) "" else keys.sorted().joinToString("|", "|", "|")
        fun completed(value: String?) = all.filterTo(mutableSetOf()) { it.key in decode(value) }
    }
}
