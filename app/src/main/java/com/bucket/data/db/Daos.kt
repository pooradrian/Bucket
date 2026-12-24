package com.bucket.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class CharacterListRow(
    val id: String,
    val name: String,
    val description: String,
    val icon: String,
    val folder_id: String,
)

data class GroupListRow(val id: String, val name: String, val description: String, val icon: String)

data class GroupMemberRow(val group_chat_id: String, val character_id: String)

@Dao
interface HomeDao {
    // Binary collation (case-sensitive), same order as 1.x.
    @Query("SELECT id, name, description, icon, folder_id FROM characters ORDER BY name")
    fun observeCharacters(): Flow<List<CharacterListRow>>

    @Query("SELECT * FROM folders ORDER BY name")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT id, name, description, icon FROM group_chats ORDER BY name")
    fun observeGroups(): Flow<List<GroupListRow>>

    @Query("SELECT group_chat_id, character_id FROM group_chat_members ORDER BY group_chat_id, position")
    fun observeGroupMembers(): Flow<List<GroupMemberRow>>
}

@Dao
interface KvDao {
    @Query("SELECT value FROM kv_store WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Query("SELECT value FROM kv_store WHERE `key` = :key")
    fun observe(key: String): Flow<String?>

    @Query("SELECT `key` FROM kv_store ORDER BY `key`")
    suspend fun keys(): List<String>

    @Upsert
    suspend fun put(entry: KvEntity)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM characters WHERE id = :id")
    suspend fun character(id: String): CharacterEntity?

    @Query("SELECT * FROM characters WHERE id = :id")
    fun observeCharacter(id: String): Flow<CharacterEntity?>

    @Query("SELECT id FROM chat_sessions WHERE character_id = :characterId ORDER BY updated_at DESC LIMIT 1")
    suspend fun latestSessionId(characterId: String): String?

    @Query("SELECT id FROM chat_sessions WHERE group_chat_id = :groupId ORDER BY updated_at DESC LIMIT 1")
    suspend fun latestGroupSessionId(groupId: String): String?

    @Query("SELECT * FROM group_chats WHERE id = :id")
    fun observeGroup(id: String): Flow<GroupChatEntity?>

    @Query("SELECT c.* FROM group_chat_members m JOIN characters c ON c.id = m.character_id WHERE m.group_chat_id = :groupId ORDER BY m.position")
    fun observeGroupMembers(groupId: String): Flow<List<CharacterEntity>>

    @Query("SELECT last_reply_character_id FROM chat_sessions WHERE id = :sessionId")
    suspend fun lastReplyCharacterId(sessionId: String): String?

    @Query("UPDATE chat_sessions SET last_reply_character_id = :characterId WHERE id = :sessionId")
    suspend fun setLastReplyCharacterId(sessionId: String, characterId: String)

    @Query(
        """SELECT id, session_id, role, content, timestamp, variants, (request_info <> '') AS has_request_info,
                  thinking_ms, character_id, speaker_name, attachments
           FROM chat_messages WHERE session_id = :sessionId ORDER BY seq ASC, rowid ASC""",
    )
    fun observeMessages(sessionId: String): Flow<List<ChatMessageRow>>

    @Query(
        """SELECT id, session_id, role, content, timestamp, variants, (request_info <> '') AS has_request_info,
                  thinking_ms, character_id, speaker_name, attachments
           FROM chat_messages WHERE session_id = :sessionId ORDER BY seq ASC, rowid ASC""",
    )
    suspend fun messages(sessionId: String): List<ChatMessageRow>

    @Query(
        """SELECT id, session_id, role, content, timestamp, variants, (request_info <> '') AS has_request_info,
                  thinking_ms, character_id, speaker_name, attachments
           FROM chat_messages WHERE id = :id""",
    )
    suspend fun message(id: String): ChatMessageRow?

    @Query("SELECT request_info FROM chat_messages WHERE id = :id")
    suspend fun requestInfo(id: String): String?

    @androidx.room.Insert
    suspend fun insertSession(session: ChatSessionEntity)

    @Query(
        """INSERT INTO chat_messages (id, session_id, role, content, timestamp, seq, variants, request_info, thinking_ms, character_id, speaker_name, attachments)
           VALUES (:id, :sessionId, :role, :content, :timestamp,
                   (SELECT COALESCE(MAX(seq), 0) + 1 FROM chat_messages WHERE session_id = :sessionId),
                   :variants, :requestInfo, :thinkingMs, :characterId, :speakerName, :attachments)""",
    )
    suspend fun appendMessage(
        id: String,
        sessionId: String,
        role: String,
        content: String,
        timestamp: Long,
        variants: String,
        requestInfo: String,
        thinkingMs: Long,
        characterId: String,
        speakerName: String,
        attachments: String,
    )

    @Query("UPDATE chat_sessions SET updated_at = :updatedAt WHERE id = :sessionId")
    suspend fun touchSession(sessionId: String, updatedAt: Long)

    // request_info is only replaced when a new one is given (1.x COALESCE); character_id always follows the reply.
    @Query(
        """UPDATE chat_messages SET content = :content, timestamp = :timestamp, variants = :variants,
           request_info = COALESCE(:requestInfo, request_info), thinking_ms = :thinkingMs,
           character_id = :characterId, speaker_name = :speakerName WHERE id = :id""",
    )
    suspend fun updateReply(
        id: String,
        content: String,
        timestamp: Long,
        variants: String,
        requestInfo: String?,
        thinkingMs: Long,
        characterId: String,
        speakerName: String,
    )

    @Query("SELECT attachments FROM chat_messages WHERE attachments <> '' AND id = :id")
    suspend fun attachmentsOfMessage(id: String): List<String>

    @Query("SELECT attachments FROM chat_messages WHERE attachments <> '' AND session_id = :sessionId")
    suspend fun attachmentsOfSession(sessionId: String): List<String>

    @Query("DELETE FROM chat_messages WHERE id = :id")
    suspend fun deleteMessage(id: String)

    @Query("UPDATE chat_messages SET attachments = :attachments WHERE id = :id")
    suspend fun setAttachments(id: String, attachments: String)

    @Query(
        """SELECT s.id, s.name, s.created_at, s.updated_at, COUNT(m.id) AS message_count,
             (SELECT content FROM chat_messages WHERE session_id = s.id ORDER BY seq DESC, rowid DESC LIMIT 1) AS last_content
           FROM chat_sessions s LEFT JOIN chat_messages m ON m.session_id = s.id
           WHERE s.character_id = :characterId GROUP BY s.id ORDER BY s.updated_at DESC""",
    )
    fun observeSessions(characterId: String): Flow<List<SessionSummaryRow>>

    @Query(
        """SELECT s.id, s.name, s.created_at, s.updated_at, COUNT(m.id) AS message_count,
             (SELECT content FROM chat_messages WHERE session_id = s.id ORDER BY seq DESC, rowid DESC LIMIT 1) AS last_content
           FROM chat_sessions s LEFT JOIN chat_messages m ON m.session_id = s.id
           WHERE s.group_chat_id = :groupId GROUP BY s.id ORDER BY s.updated_at DESC""",
    )
    fun observeGroupSessions(groupId: String): Flow<List<SessionSummaryRow>>

    @Query("UPDATE chat_sessions SET name = :name WHERE id = :id")
    suspend fun renameSession(id: String, name: String)

    @Query("DELETE FROM quick_characters WHERE session_id = :sessionId AND starred = 0")
    suspend fun deleteUnstarredQuickCharacters(sessionId: String)

    @Query("DELETE FROM memories WHERE scope_id = :scopeId")
    suspend fun deleteMemoriesForScope(scopeId: String)

    @Query("DELETE FROM kv_store WHERE `key` IN (:keys)")
    suspend fun deleteKv(keys: List<String>)

    @Query("DELETE FROM chat_messages WHERE session_id = :sessionId")
    suspend fun deleteMessagesOfSession(sessionId: String)

    @Query("DELETE FROM chat_sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    @Query(
        """SELECT * FROM quick_characters
           WHERE (:characterId <> '' AND character_id = :characterId)
              OR (:sessionId <> '' AND session_id = :sessionId)
           ORDER BY rowid""",
    )
    fun observeQuickCharacters(characterId: String, sessionId: String): Flow<List<QuickCharacterEntity>>

    @Upsert
    suspend fun upsertQuickCharacter(qc: QuickCharacterEntity)

    @Query("DELETE FROM quick_characters WHERE id = :id")
    suspend fun deleteQuickCharacter(id: String)

    @Query("SELECT id, character_id, speaker_name, variants FROM chat_messages WHERE character_id = :speakerId OR (variants <> '' AND instr(variants, :speakerId) > 0)")
    suspend fun messagesMentioningSpeaker(speakerId: String): List<SpeakerRefRow>

    @Query("UPDATE chat_messages SET speaker_name = :speakerName, variants = :variants WHERE id = :id")
    suspend fun stampSpeaker(id: String, speakerName: String, variants: String)

    @Query("SELECT seq FROM chat_messages WHERE id = :id")
    suspend fun seqOfMessage(id: String): Long?

    @Query("SELECT MAX(seq) FROM chat_messages WHERE session_id = :sessionId")
    suspend fun maxSeq(sessionId: String): Long?

    @Query("UPDATE chat_messages SET seq = seq + 1 WHERE session_id = :sessionId AND seq > :afterSeq")
    suspend fun shiftSeqAfter(sessionId: String, afterSeq: Long)

    @Query(
        """INSERT INTO chat_messages (id, session_id, role, content, timestamp, seq, variants, request_info, thinking_ms, character_id, speaker_name, attachments)
           VALUES (:id, :sessionId, :role, :content, :timestamp, :seq, '', '', 0, '', '', '')""",
    )
    suspend fun insertMessageAt(id: String, sessionId: String, role: String, content: String, timestamp: Long, seq: Long)

    @Query("UPDATE chat_messages SET content = :content WHERE id = :id")
    suspend fun updateMessageContent(id: String, content: String)

    @Query("SELECT entry_index, text FROM lorebook_entries WHERE lorebook_id IN (:ids) ORDER BY lorebook_id, entry_index")
    suspend fun lorebookEntries(ids: List<String>): List<LorebookEntryRow>

    @Query("SELECT * FROM memories WHERE scope_id = :scopeId ORDER BY created_at")
    suspend fun memoriesForScope(scopeId: String): List<MemoryEntity>

    @Query("SELECT * FROM memories ORDER BY created_at DESC, id")
    suspend fun allMemories(): List<MemoryEntity>

    @Query("SELECT COUNT(*) FROM memories WHERE scope_id = :scopeId")
    suspend fun memoryCount(scopeId: String): Int

    @Upsert
    suspend fun upsertMemory(memory: MemoryEntity)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteMemory(id: String)

    @Query("UPDATE memories SET text = :text, vector = '', vector_key = '', updated_at = :updatedAt WHERE id = :id")
    suspend fun updateMemoryText(id: String, text: String, updatedAt: Long)

    @Query("UPDATE memories SET vector = :vector, vector_key = :vectorKey, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateMemoryVector(id: String, vector: String, vectorKey: String, updatedAt: Long)

    @Query("UPDATE memories SET pinned = :pinned, updated_at = :updatedAt WHERE id = :id")
    suspend fun setMemoryPinned(id: String, pinned: Int, updatedAt: Long)

    @Query("UPDATE memories SET last_used_at = :at WHERE id IN (:ids)")
    suspend fun touchMemories(ids: List<String>, at: Long)

    @Query(
        """DELETE FROM memories WHERE scope_id = :scopeId AND pinned = 0 AND id NOT IN (
             SELECT id FROM memories WHERE scope_id = :scopeId
             ORDER BY pinned DESC, last_used_at DESC, created_at DESC LIMIT :keep)""",
    )
    suspend fun pruneMemories(scopeId: String, keep: Int): Int

    @Query(
        """SELECT * FROM memories WHERE scope_id = :scopeId AND (vector = '' OR vector_key <> :vectorKey)
           ORDER BY created_at DESC LIMIT :limit""",
    )
    suspend fun memoriesMissingVector(scopeId: String, vectorKey: String, limit: Int): List<MemoryEntity>
}

data class ChatMessageRow(
    val id: String,
    val session_id: String,
    val role: String,
    val content: String,
    val timestamp: Long,
    val variants: String,
    val has_request_info: Boolean,
    val thinking_ms: Long,
    val character_id: String,
    val speaker_name: String,
    val attachments: String,
)

data class LorebookEntryRow(val entry_index: Int, val text: String)

data class SessionSummaryRow(
    val id: String,
    val name: String,
    val created_at: Long,
    val updated_at: Long,
    val message_count: Int,
    val last_content: String?,
)

data class LorebookRow(val id: String, val file_name: String, val entry_count: Int)

@Dao
interface LibraryDao {
    @Upsert
    suspend fun upsertCharacter(c: CharacterEntity)

    @Query("UPDATE characters SET folder_id = :folderId WHERE id = :id")
    suspend fun setCharacterFolder(id: String, folderId: String)

    @Query("DELETE FROM characters WHERE id = :id")
    suspend fun deleteCharacter(id: String)

    @Upsert
    suspend fun upsertFolder(f: FolderEntity)

    @Query("UPDATE characters SET folder_id = '' WHERE folder_id = :folderId")
    suspend fun clearFolder(folderId: String)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolder(id: String)

    @Query("SELECT icon FROM group_chats WHERE id = :id")
    suspend fun groupIcon(id: String): String?

    @Upsert
    suspend fun upsertGroup(g: GroupChatEntity)

    @Query("DELETE FROM group_chat_members WHERE group_chat_id = :groupId")
    suspend fun deleteMembersOfGroup(groupId: String)

    @Query("DELETE FROM group_chat_members WHERE character_id = :characterId")
    suspend fun deleteMembershipsOf(characterId: String)

    @androidx.room.Insert
    suspend fun insertMembers(members: List<GroupChatMemberEntity>)

    @Query("DELETE FROM group_chats WHERE id = :id")
    suspend fun deleteGroup(id: String)

    @Query("SELECT id FROM chat_sessions WHERE character_id = :characterId AND (group_chat_id IS NULL OR group_chat_id = '')")
    suspend fun soloSessionIds(characterId: String): List<String>

    @Query("SELECT id FROM chat_sessions WHERE group_chat_id = :groupId")
    suspend fun groupSessionIds(groupId: String): List<String>

    @Query("DELETE FROM quick_characters WHERE character_id = :characterId OR session_id IN (:sessionIds)")
    suspend fun deleteQuickCharactersOf(characterId: String, sessionIds: List<String>)

    @Query("DELETE FROM quick_characters WHERE session_id IN (:sessionIds)")
    suspend fun deleteQuickCharactersOfSessions(sessionIds: List<String>)

    @Query("DELETE FROM memories WHERE scope_id IN (:scopes)")
    suspend fun deleteMemoriesForScopes(scopes: List<String>)

    @Query("DELETE FROM kv_store WHERE `key` IN (:keys)")
    suspend fun deleteKv(keys: List<String>)

    @Query("SELECT attachments FROM chat_messages WHERE attachments <> '' AND session_id IN (:sessionIds)")
    suspend fun attachmentsOfSessions(sessionIds: List<String>): List<String>

    @Query("DELETE FROM chat_messages WHERE session_id IN (:sessionIds)")
    suspend fun deleteMessagesOfSessions(sessionIds: List<String>)

    @Query("DELETE FROM chat_sessions WHERE id IN (:sessionIds)")
    suspend fun deleteSessions(sessionIds: List<String>)

    @Query("UPDATE chat_sessions SET character_id = '', group_chat_id = :groupId WHERE id = :sessionId")
    suspend fun migrateSessionToGroup(sessionId: String, groupId: String)

    @Query(
        """SELECT l.id, l.file_name, (SELECT COUNT(*) FROM lorebook_entries e WHERE e.lorebook_id = l.id) AS entry_count
           FROM lorebooks l ORDER BY l.file_name""",
    )
    fun observeLorebooks(): Flow<List<LorebookRow>>

    @Query("SELECT entry_index, text FROM lorebook_entries WHERE lorebook_id = :id ORDER BY entry_index")
    suspend fun lorebookEntries(id: String): List<LorebookEntryRow>

    @Upsert
    suspend fun upsertLorebook(lorebook: LorebookEntity)

    @Query("DELETE FROM lorebook_entries WHERE lorebook_id = :id")
    suspend fun deleteLorebookEntries(id: String)

    @androidx.room.Insert
    suspend fun insertLorebookEntries(entries: List<LorebookEntryEntity>)

    @Query("DELETE FROM lorebooks WHERE id = :id")
    suspend fun deleteLorebook(id: String)
}

data class SpeakerRefRow(val id: String, val character_id: String, val speaker_name: String, val variants: String)

data class WorldBookRow(val id: String, val name: String, val entry_count: Int)

@Dao
interface WorldDao {
    @Query(
        """SELECT b.id, b.name, (SELECT COUNT(*) FROM world_entries e WHERE e.world_book_id = b.id) AS entry_count
           FROM world_books b ORDER BY b.name""",
    )
    fun observeBooks(): Flow<List<WorldBookRow>>

    @Query("SELECT * FROM world_books WHERE id = :id")
    suspend fun book(id: String): WorldBookEntity?

    @Query("SELECT * FROM world_books")
    suspend fun allBooks(): List<WorldBookEntity>

    @Query("SELECT * FROM world_entries WHERE world_book_id = :bookId ORDER BY entry_index")
    suspend fun entries(bookId: String): List<WorldEntryEntity>

    @Upsert
    suspend fun upsertBook(book: WorldBookEntity)

    @Query("DELETE FROM world_entries WHERE world_book_id = :bookId")
    suspend fun deleteEntries(bookId: String)

    @androidx.room.Insert
    suspend fun insertEntries(entries: List<WorldEntryEntity>)

    @Query("DELETE FROM world_books WHERE id = :id")
    suspend fun deleteBook(id: String)
}

/** Raw rows for .buk import/export: ciphertext in, ciphertext out, ids and timestamps preserved. */
@Dao
interface TransferDao {
    @Query("SELECT * FROM characters ORDER BY name")
    suspend fun characters(): List<CharacterEntity>

    @Query("SELECT * FROM folders ORDER BY name")
    suspend fun folders(): List<FolderEntity>

    @Query("SELECT * FROM group_chats ORDER BY name")
    suspend fun groups(): List<GroupChatEntity>

    @Query("SELECT * FROM group_chat_members ORDER BY group_chat_id, position")
    suspend fun groupMembers(): List<GroupChatMemberEntity>

    @Query("SELECT * FROM lorebooks ORDER BY file_name")
    suspend fun lorebooks(): List<LorebookEntity>

    @Query("SELECT * FROM lorebook_entries WHERE lorebook_id = :lorebookId ORDER BY entry_index")
    suspend fun lorebookEntries(lorebookId: String): List<LorebookEntryEntity>

    @Query("SELECT * FROM world_books ORDER BY name")
    suspend fun worldBooks(): List<WorldBookEntity>

    @Query("SELECT * FROM world_entries WHERE world_book_id = :bookId ORDER BY entry_index")
    suspend fun worldEntries(bookId: String): List<WorldEntryEntity>

    @Query("SELECT * FROM chat_sessions WHERE character_id = :characterId ORDER BY updated_at DESC")
    suspend fun sessionsForCharacter(characterId: String): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions WHERE group_chat_id = :groupId ORDER BY updated_at DESC")
    suspend fun sessionsForGroup(groupId: String): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY seq ASC, rowid ASC")
    suspend fun messages(sessionId: String): List<ChatMessageEntity>

    @Query(
        """SELECT * FROM quick_characters
           WHERE (:characterId <> '' AND character_id = :characterId)
              OR (:sessionId <> '' AND session_id = :sessionId)
           ORDER BY rowid""",
    )
    suspend fun quickCharacters(characterId: String, sessionId: String): List<QuickCharacterEntity>

    @Query("SELECT * FROM quick_characters WHERE session_id = :sessionId ORDER BY rowid")
    suspend fun quickCharactersForSession(sessionId: String): List<QuickCharacterEntity>

    @Query("SELECT * FROM memories")
    suspend fun memories(): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE scope_id = :scopeId")
    suspend fun memoriesForScope(scopeId: String): List<MemoryEntity>

    @Query("SELECT id FROM characters")
    suspend fun characterIds(): List<String>

    @Query("SELECT id FROM group_chats")
    suspend fun groupIds(): List<String>

    @Query("SELECT id FROM chat_sessions")
    suspend fun sessionIds(): List<String>

    @Query("SELECT id FROM quick_characters")
    suspend fun quickCharacterIds(): List<String>

    @Upsert
    suspend fun upsertCharacter(character: CharacterEntity)

    @Upsert
    suspend fun upsertFolder(folder: FolderEntity)

    @Upsert
    suspend fun upsertGroup(group: GroupChatEntity)

    @Query("DELETE FROM group_chat_members WHERE group_chat_id = :groupId")
    suspend fun deleteGroupMembers(groupId: String)

    @androidx.room.Insert
    suspend fun insertGroupMembers(members: List<GroupChatMemberEntity>)

    @Upsert
    suspend fun upsertLorebook(lorebook: LorebookEntity)

    @Query("DELETE FROM lorebook_entries WHERE lorebook_id = :lorebookId")
    suspend fun deleteLorebookEntries(lorebookId: String)

    @androidx.room.Insert
    suspend fun insertLorebookEntries(entries: List<LorebookEntryEntity>)

    @Upsert
    suspend fun upsertWorldBook(book: WorldBookEntity)

    @Query("DELETE FROM world_entries WHERE world_book_id = :bookId")
    suspend fun deleteWorldEntries(bookId: String)

    @androidx.room.Insert
    suspend fun insertWorldEntries(entries: List<WorldEntryEntity>)

    @androidx.room.Insert
    suspend fun insertSession(session: ChatSessionEntity)

    @androidx.room.Insert
    suspend fun insertMessage(message: ChatMessageEntity)

    @androidx.room.Insert
    suspend fun insertMemory(memory: MemoryEntity)

    @Upsert
    suspend fun upsertQuickCharacter(quickCharacter: QuickCharacterEntity)

    @Query("UPDATE characters SET folder_id = :folderId WHERE id = :id")
    suspend fun setCharacterFolder(id: String, folderId: String)
}
