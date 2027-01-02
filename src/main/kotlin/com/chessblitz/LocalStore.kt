package com.chessblitz

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class LocalStore(private val dataDirectory: Path) {
    private val file: Path = dataDirectory.resolve("chessblitz.json")
    private val mapper = jacksonObjectMapper()
    private val compatibleMapper = mapper.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)

    @Synchronized
    fun load(readOnly: Boolean = false): PersistentState {
        if (!Files.exists(file)) return PersistentState()
        val json = Files.readString(file)
        val root = mapper.readTree(json)
        val state: PersistentState = try {
            mapper.treeToValue(root, PersistentState::class.java)
        } catch (_: UnrecognizedPropertyException) {
            // Legacy versions may have stored additional metadata. Keep a copy
            // before migrating/saving with the current schema, so it is recoverable.
            val compatibleState = compatibleMapper.treeToValue(root, PersistentState::class.java)
            if (!readOnly) {
                val backup = Files.createTempFile(dataDirectory, "chessblitz-legacy-", ".json")
                Files.writeString(backup, json)
            }
            compatibleState
        }
        val storedRulesVersion = root.path("puzzleRulesVersion").takeIf { it.isInt }?.asInt() ?: 0
        val migrated = if (storedRulesVersion != CURRENT_PUZZLE_RULES_VERSION) {
            state.copy(
                puzzles = emptyList(),
                analyzedGameIds = emptySet(),
                puzzleRulesVersion = CURRENT_PUZZLE_RULES_VERSION,
            )
        } else {
            val validPuzzles = state.puzzles.filter(Puzzle::isVerifiedMatePuzzle)
            val retainedGameIds = validPuzzles.mapTo(mutableSetOf(), Puzzle::gameId)
            val removedGameIds = state.puzzles.asSequence()
                .filterNot(Puzzle::isVerifiedMatePuzzle)
                .map(Puzzle::gameId)
                .toSet() - retainedGameIds
            state.copy(
                puzzles = validPuzzles,
                analyzedGameIds = state.analyzedGameIds - removedGameIds,
            )
        }
        if (!readOnly && migrated != state) save(migrated)
        return migrated
    }

    @Synchronized
    fun save(state: PersistentState) {
        Files.createDirectories(dataDirectory)
        val temporary = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(temporary, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state))
        try {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val CURRENT_PUZZLE_RULES_VERSION = 3
    }
}
