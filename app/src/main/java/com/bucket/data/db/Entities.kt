package com.bucket.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

// Mirrors the 1.x schema v19 column for column so rows (ciphertext included) copy verbatim.
// "enc" = FieldCipher ciphertext.

@Entity(tableName = "characters", indices = [Index("name"), Index("folder_id")])
data class CharacterEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "", // enc
    @ColumnInfo(name = "initial_message") val initialMessage: String = "", // enc
    @ColumnInfo(name = "writing_style") val writingStyle: String = "", // enc
    val personality: String = "", // enc
    val scenario: String = "", // enc
    @ColumnInfo(name = "example_messages") val exampleMessages: String = "", // enc
    val icon: String = "",
    @ColumnInfo(name = "lorebook_id") val lorebookId: String = "",
    @ColumnInfo(name = "custom_fields") val customFields: String = "", // enc
    @ColumnInfo(name = "persona_id") val personaId: String = "",
    @ColumnInfo(name = "folder_id") val folderId: String = "",
    @ColumnInfo(name = "world_book_ids", defaultValue = "''") val worldBookIds: String = "",
)

@Entity(tableName = "folders")
data class FolderEntity(@PrimaryKey val id: String, val name: String)

@Entity(tableName = "group_chats")
data class GroupChatEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "", // enc
    val icon: String = "",
)

@Entity(
    tableName = "group_chat_members",
    primaryKeys = ["group_chat_id", "character_id"],
    foreignKeys = [
        ForeignKey(GroupChatEntity::class, ["id"], ["group_chat_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(CharacterEntity::class, ["id"], ["character_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("group_chat_id"), Index("character_id")],
)
data class GroupChatMemberEntity(
    @ColumnInfo(name = "group_chat_id") val groupChatId: String,
    @ColumnInfo(name = "character_id") val characterId: String,
    val position: Int = 0,
)

@Entity(tableName = "chat_sessions", indices = [Index("character_id"), Index("group_chat_id")])
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "character_id") val characterId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "group_chat_id") val groupChatId: String = "",
    @ColumnInfo(name = "last_reply_character_id") val lastReplyCharacterId: String = "",
    val name: String = "",
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [ForeignKey(ChatSessionEntity::class, ["id"], ["session_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("session_id")],
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val role: String,
    val content: String, // enc
    val timestamp: Long,
    val variants: String = "", // JSON, each variant's content enc
    @ColumnInfo(name = "request_info") val requestInfo: String = "", // enc
    @ColumnInfo(name = "thinking_ms") val thinkingMs: Long = 0,
    val seq: Long = 0,
    @ColumnInfo(name = "character_id") val characterId: String = "",
    @ColumnInfo(name = "speaker_name") val speakerName: String = "",
    val attachments: String = "", // enc JSON
)

@Entity(tableName = "quick_characters", indices = [Index("session_id"), Index("character_id")])
data class QuickCharacterEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "character_id") val characterId: String = "",
    val name: String,
    val description: String = "", // enc
    val personality: String = "", // enc
    val starred: Int = 0,
    val icon: String = "",
)

@Entity(tableName = "lorebooks")
data class LorebookEntity(@PrimaryKey val id: String, @ColumnInfo(name = "file_name") val fileName: String)

@Entity(
    tableName = "lorebook_entries",
    foreignKeys = [ForeignKey(LorebookEntity::class, ["id"], ["lorebook_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("lorebook_id")],
)
data class LorebookEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "lorebook_id") val lorebookId: String,
    @ColumnInfo(name = "entry_index") val entryIndex: Int,
    val text: String, // enc
)

@Entity(tableName = "world_books")
data class WorldBookEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0,
)

@Entity(
    tableName = "world_entries",
    foreignKeys = [ForeignKey(WorldBookEntity::class, ["id"], ["world_book_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("world_book_id")],
)
data class WorldEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "world_book_id") val worldBookId: String,
    @ColumnInfo(name = "entry_index") val entryIndex: Int,
    val data: String, // enc
)

@Entity(tableName = "memories", indices = [Index("scope_id")])
data class MemoryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "scope_id") val scopeId: String,
    val text: String, // enc
    val vector: String = "", // enc JSON
    @ColumnInfo(name = "vector_key") val vectorKey: String = "",
    @ColumnInfo(name = "source_session_id") val sourceSessionId: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long = 0,
    val pinned: Int = 0,
)

@Entity(tableName = "kv_store")
data class KvEntity(@PrimaryKey val key: String, val value: String)
