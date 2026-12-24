package com.bucket.data.worldinfo

import kotlinx.serialization.json.JsonObject

enum class WorldPosition(val st: Int) {
    BeforeChar(0),
    AfterChar(1),
    AntTop(2),
    AntBottom(3),
    AtDepth(4),
    ExampleTop(5),
    ExampleBottom(6),
    Outlet(7),
    ;

    companion object {
        fun from(st: Int): WorldPosition = entries.firstOrNull { it.st == st } ?: BeforeChar
    }
}

enum class WorldRole(val st: Int) {
    System(0),
    User(1),
    Assistant(2),
    ;

    companion object {
        fun from(st: Int): WorldRole = entries.firstOrNull { it.st == st } ?: System
    }
}

enum class SelectiveLogic(val st: Int) {
    AndAny(0),
    NotAll(1),
    NotAny(2),
    AndAll(3),
    ;

    companion object {
        fun from(st: Int): SelectiveLogic = entries.firstOrNull { it.st == st } ?: AndAny
    }
}

data class WorldEntry(
    val uid: Int,
    val comment: String = "",
    val content: String = "",
    val keys: List<String> = emptyList(),
    val secondaryKeys: List<String> = emptyList(),
    val constant: Boolean = false,
    val disabled: Boolean = false,
    val selective: Boolean = true,
    val selectiveLogic: SelectiveLogic = SelectiveLogic.AndAny,
    val order: Int = 100,
    val position: WorldPosition = WorldPosition.BeforeChar,
    val depth: Int = 4,
    val role: WorldRole = WorldRole.System,
    val probability: Int = 100,
    val useProbability: Boolean = true,
    val caseSensitive: Boolean? = null,
    val matchWholeWords: Boolean? = null,
    val scanDepth: Int? = null,
    val group: String = "",
    val groupOverride: Boolean = false,
    val groupWeight: Int = 100,
    val useGroupScoring: Boolean? = null,
    val excludeRecursion: Boolean = false,
    val preventRecursion: Boolean = false,
    val delayUntilRecursion: Int = 0,
    val sticky: Int = 0,
    val cooldown: Int = 0,
    val delay: Int = 0,
    val displayIndex: Int = 0,
    val addMemo: Boolean = true,
    val outletName: String = "",
    val extra: JsonObject = JsonObject(emptyMap()),
) {
    fun outlet(): String = outletName.ifEmpty { comment }
}

data class WorldBook(
    val id: String,
    val name: String,
    val entries: List<WorldEntry> = emptyList(),
)

data class WorldInfoSettings(
    val enabled: Boolean = true,
    val scanDepth: Int = 2,
    val budgetTokens: Int = 4096,
    val maxRecursionSteps: Int = 0,
    val caseSensitive: Boolean = false,
    val matchWholeWords: Boolean = true,
)

data class WorldInfoChatState(
    val turn: Int = 0,
    val lastFired: Map<String, Int> = emptyMap(),
    val disabledBooks: Set<String> = emptySet(),
    val disabledEntries: Set<String> = emptySet(),
)

fun entryKey(bookId: String, uid: Int): String = "$bookId:$uid"

fun csvIds(value: String): List<String> = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

fun idsCsv(ids: List<String>): String = ids.filter { it.isNotBlank() }.distinct().joinToString(",")
