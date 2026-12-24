package com.bucket.debug

import com.bucket.AppContainer
import com.bucket.chat.ChatTurn
import com.bucket.chat.EndpointConfig
import com.bucket.chat.LocalNetwork
import com.bucket.data.chat.ChatMessage
import com.bucket.data.chat.ChatRepository.Companion.newId
import com.bucket.data.chat.promptVisibleMessages
import com.bucket.data.crash.CrashManager
import com.bucket.data.db.ChatMessageEntity
import com.bucket.data.db.ChatSessionEntity
import com.bucket.data.db.KvEntity
import com.bucket.data.library.EditableCharacter
import com.bucket.data.library.EditableGroup
import com.bucket.data.providers.ProviderRepository
import com.bucket.data.rag.BackfillInput
import com.bucket.data.rag.MIN_SIMILARITY
import com.bucket.data.rag.MemoryContextInput
import com.bucket.data.rag.embeddingKey
import com.bucket.data.rag.getMemoryConfig
import com.bucket.data.rag.memoryRagConfig
import com.bucket.data.rag.memoryScopeId
import com.bucket.data.rag.rankLorebookEntries
import com.bucket.data.rag.rankMemories
import com.bucket.data.worldinfo.WorldInfoChatState
import com.bucket.prompt.PromptConfig
import com.bucket.prompt.PromptEngine
import com.bucket.prompt.WorldInfoScanner
import com.bucket.prompt.WorldScanInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

enum class DebuggerLogType { Input, Info, Output, Error }

interface DebuggerIO {
    fun log(type: DebuggerLogType, text: String)
    fun clear()
}

interface VerboseController {
    fun enable()
    fun disable()
    fun isEnabled(): Boolean
}

data class CommandResult(val ok: Boolean, val text: String)

object DebuggerEngine {
    private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val IDENT_RE = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    private val CLEAR_WORDS = setOf("", "none", "-")

    suspend fun runHeadless(container: AppContainer, cmd: String): CommandResult {
        val lines = mutableListOf<Pair<DebuggerLogType, String>>()
        val io = object : DebuggerIO {
            override fun log(type: DebuggerLogType, text: String) { lines += type to text }
            override fun clear() {}
        }
        val unsupported = object : VerboseController {
            override fun enable() = io.log(DebuggerLogType.Error, "verbose needs the debugger screen open")
            override fun disable() = io.log(DebuggerLogType.Error, "verbose needs the debugger screen open")
            override fun isEnabled() = false
        }
        runCatching { execute(container, cmd, io, unsupported) }
            .onFailure { io.log(DebuggerLogType.Error, it.message ?: it.toString()) }
        val body = lines.filter { it.first != DebuggerLogType.Input }
        return CommandResult(
            ok = body.none { it.first == DebuggerLogType.Error },
            text = body.joinToString("\n") { (type, text) -> if (type == DebuggerLogType.Error) "! $text" else text },
        )
    }

    fun toastText(cmd: String, result: CommandResult): String {
        val first = result.text.lineSequence().firstOrNull { it.isNotBlank() } ?: "done"
        val msg = "USB ${if (result.ok) "✓" else "✗"} ${cmd.trim()}: ${first.removePrefix("! ")}"
        return if (msg.length > 120) msg.take(119) + "…" else msg
    }

    suspend fun execute(
        container: AppContainer,
        raw: String,
        io: DebuggerIO,
        verbose: VerboseController,
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val args = DebuggerArgs.parseArgs(trimmed)
        val cmd = args.firstOrNull()?.lowercase() ?: return
        val rest = args.drop(1)
        val sensitive = cmd == "encrypt" || cmd == "decrypt"
        io.log(
            DebuggerLogType.Input,
            if (sensitive) "$ $cmd ${"*".repeat((trimmed.length - cmd.length).coerceAtLeast(0))}" else "$ $trimmed",
        )

        try {
            when (cmd) {
                "help" -> helpCommand(rest, io)
                "verbose" -> verboseCommand(rest, verbose)
                "clear" -> io.clear()
                "chars" -> charsCommand(container, io)
                "char" -> charCommand(container, rest, io)
                "prompt" -> promptCommand(container, rest, io)
                "send" -> sendCommand(container, rest, io)
                "history" -> historyCommand(container, rest, io)
                "msg.add" -> msgAddCommand(container, rest, io)
                "char.new" -> charNewCommand(container, rest, io)
                "char.set" -> charSetCommand(container, rest, io)
                "char.delete" -> charDeleteCommand(container, rest, io)
                "groups" -> groupsCommand(container, io)
                "group.new" -> groupNewCommand(container, rest, io)
                "group.delete" -> groupDeleteCommand(container, rest, io)
                "folders" -> foldersCommand(container, io)
                "folder.new" -> folderNewCommand(container, rest, io)
                "folder.delete" -> folderDeleteCommand(container, rest, io)
                "config" -> configCommand(container, io)
                "config.set" -> configSetCommand(container, rest, io)
                "storage" -> storageCommand(container, rest, io)
                "storage.set" -> storageCommand(container, listOf("set") + rest, io)
                "storage.keys" -> storageCommand(container, listOf("keys"), io)
                "providers" -> providersCommand(container, io)
                "provider" -> providerCommand(container, rest, io)
                "provider.active" -> providerCommand(container, listOf("active"), io)
                "provider.key" -> providerCommand(container, listOf("key") + rest, io)
                "lorebooks" -> lorebooksCommand(container, io)
                "lorebook" -> lorebookCommand(container, rest, io)
                "worldbooks" -> worldBooksCommand(container, io)
                "worldbook" -> worldBookCommand(container, rest, io)
                "worldscan" -> worldScanCommand(container, rest, io)
                "embed" -> embedCommand(container, rest, io)
                "rag" -> ragCommand(container, rest, io)
                "mem" -> memCommand(container, rest, io)
                "mem.list" -> memCommand(container, listOf("list") + rest, io)
                "mem.add" -> memCommand(container, listOf("add") + rest, io)
                "mem.del" -> memCommand(container, listOf("del") + rest, io)
                "mem.clear" -> memCommand(container, listOf("clear") + rest, io)
                "mem.rank" -> memCommand(container, listOf("rank") + rest, io)
                "mem.context" -> memCommand(container, listOf("context") + rest, io)
                "mem.extract" -> memCommand(container, listOf("extract") + rest, io)
                "settings" -> settingsCommand(container, rest, io)
                "settings.set" -> settingsSetCommand(container, rest, io)
                "test" -> testCommand(container, rest, io, verbose)
                "api" -> apiCommand(container, rest, io)
                "tiktoken" -> tiktokenCommand(rest, io)
                "crash" -> crashCommand(container, io)
                "unlock" -> unlockCommand(container, rest, io)
                "activity" -> activityCommand(container, rest, io)
                "encrypt" -> encryptCommand(container, rest, io)
                "decrypt" -> encryptCommand(container, listOf("decrypt") + rest, io)
                "db" -> dbCommand(container, rest, io)
                else -> io.log(DebuggerLogType.Error, "Unknown command: \"$cmd\". Type \"help\" for available commands.")
            }
        } catch (e: Exception) {
            io.log(DebuggerLogType.Error, "Error: ${e.message ?: e}")
        }
    }

    private fun verboseCommand(rest: List<String>, verbose: VerboseController) {
        when (rest.firstOrNull()?.lowercase()) {
            "on", "1", "true" -> verbose.enable()
            "off", "0", "false" -> verbose.disable()
            else -> if (verbose.isEnabled()) verbose.disable() else verbose.enable()
        }
    }

    private suspend fun findCharacter(container: AppContainer, query: String) = run {
        val list = container.db.transferDao().characters()
        val match = list.firstOrNull { it.id == query }
            ?: list.firstOrNull { it.name.equals(query, ignoreCase = true) }
            ?: list.firstOrNull { it.name.startsWith(query, ignoreCase = true) }
        match?.let { container.chats.character(it.id) }
    }

    private suspend fun resolveCharacterExact(container: AppContainer, query: String): Result<String> {
        val list = container.db.transferDao().characters()
        list.firstOrNull { it.id == query }?.let { return Result.success(it.id) }
        val byName = list.filter { it.name.equals(query, ignoreCase = true) }
        return when {
            byName.size == 1 -> Result.success(byName[0].id)
            byName.size > 1 -> Result.failure(IllegalArgumentException(
                "${byName.size} characters are named \"$query\"; use an id:\n" +
                    byName.joinToString("\n") { "  [${it.id}] ${it.name}" },
            ))
            else -> Result.failure(IllegalArgumentException("Character \"$query\" not found (exact id or name)"))
        }
    }

    private suspend fun charsCommand(container: AppContainer, io: DebuggerIO) {
        val list = container.db.transferDao().characters()
        if (list.isEmpty()) {
            io.log(DebuggerLogType.Info, "No characters found.")
        } else {
            val lines = list.map { c ->
                val desc = runCatching { container.crypto.decrypt(c.description) }.getOrDefault("")
                "  [${c.id}] ${c.name}${if (desc.isNotEmpty()) " - " + desc.take(60) else ""}"
            }
            io.log(DebuggerLogType.Output, "Characters (${list.size}):\n${lines.joinToString("\n")}")
        }
    }

    private suspend fun charCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: char <id|name>")
        val c = findCharacter(container, query) ?: return io.log(DebuggerLogType.Error, "Character \"$query\" not found.")
        val sessions = container.db.transferDao().sessionsForCharacter(c.id)
        val lorebooks = container.db.transferDao().lorebooks()
        val lbMap = lorebooks.associateBy { it.id }
        val assigned = c.lorebookIds.mapNotNull { id -> lbMap[id] }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        io.log(
            DebuggerLogType.Output,
            listOf(
                "ID:          ${c.id}",
                "Name:        ${c.name}",
                "Description: ${c.description.ifEmpty { "(none)" }}",
                "Personality: ${c.personality.ifEmpty { "(none)" }}",
                "Writing:     ${c.writingStyle.ifEmpty { "(none)" }}",
                "Scenario:    ${c.scenario.ifEmpty { "(none)" }}",
                "First Msg:   ${c.initialMessage.ifEmpty { "(none)" }}",
                "Examples:    ${if (c.exampleMessages.isNotEmpty()) c.exampleMessages.take(80) + (if (c.exampleMessages.length > 80) "..." else "") else "(none)"}",
                "Lorebooks:   ${if (assigned.isNotEmpty()) assigned.joinToString(", ") { it.fileName } else "(none)"}",
                "Sessions:    ${sessions.size}",
                "Last Active: ${if (sessions.isNotEmpty()) fmt.format(Date(sessions[0].updatedAt)) else "never"}",
            ).joinToString("\n"),
        )
    }

    private suspend fun promptCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.firstOrNull()
        val message = rest.drop(1).joinToString(" ")
        if (query.isNullOrEmpty() || message.isEmpty()) {
            io.log(DebuggerLogType.Error, "Usage: prompt <id|name> <message>")
            return
        }
        val c = findCharacter(container, query) ?: return io.log(DebuggerLogType.Error, "Character \"$query\" not found.")
        val config = container.prompts.load()
        val t0 = System.nanoTime()
        val turns = PromptEngine.buildPrompt(c.toPrompt(), message, emptyList(), config)
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        val arr = JsonArray(turns.map { t -> buildJsonObject { put("role", t.role); put("content", t.content) } })
        io.log(DebuggerLogType.Output, "${prettyJson.encodeToString(JsonArray.serializer(), arr)}\n\nPrompt built in ${String.format(Locale.US, "%.1f", ms)}ms")
    }

    private suspend fun sendCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.firstOrNull()
        val message = rest.drop(1).joinToString(" ")
        if (query.isNullOrEmpty() || message.isEmpty()) {
            io.log(DebuggerLogType.Error, "Usage: send <id|name> <message>")
            return
        }
        val c = findCharacter(container, query) ?: return io.log(DebuggerLogType.Error, "Character \"$query\" not found.")
        io.log(DebuggerLogType.Info, "Sending to LLM...")
        val config = container.prompts.load()
        val sid = container.chats.latestSessionId(c.id)
        val history = if (sid != null) container.chats.observeMessages(sid).first().promptVisibleMessages().map { it.toPrompt() } else emptyList()
        val t0 = System.nanoTime()
        val turns = PromptEngine.buildPrompt(c.toPrompt(), message, history, config)
        val buildMs = (System.nanoTime() - t0) / 1_000_000.0
        val req = container.endpoint.buildRequest(
            turns,
            EndpointConfig(config.apiUrl, config.apiKey, config.model, config.temperature, config.topP, config.extraBody, config.apiType),
        )
        val res = container.endpoint.stream(req, config.apiKey, message) {}
        io.log(
            DebuggerLogType.Output,
            listOf(
                "─".repeat(40),
                res.content,
                "─".repeat(40),
                "  Prompt build:  ${String.format(Locale.US, "%.1f", buildMs)}ms",
                "  TTFB (ack):    ${res.ttfbMs}ms",
                "  Total:         ${res.totalMs}ms",
            ).joinToString("\n"),
        )
    }

    private suspend fun historyCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: history <id|name>")
        val c = findCharacter(container, query) ?: return io.log(DebuggerLogType.Error, "Character \"$query\" not found.")
        val sid = container.chats.latestSessionId(c.id)
        val msgs = if (sid != null) container.chats.observeMessages(sid).first() else emptyList()
        if (msgs.isEmpty()) {
            io.log(DebuggerLogType.Info, "No chat history for this character.")
        } else {
            val lines = msgs.map { m -> "[${m.role}] ${m.content.take(120)}${if (m.content.length > 120) "..." else ""}" }
            io.log(DebuggerLogType.Output, "History for ${c.name} (${msgs.size} messages):\n${lines.joinToString("\n")}")
        }
    }

    private suspend fun msgAddCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.getOrNull(0)
        val roleArg = rest.getOrNull(1)?.lowercase()
        val text = rest.drop(2).joinToString(" ")
        val role = when (roleArg) {
            "user", "u" -> "user"
            "assistant", "a", "char", "bot" -> "assistant"
            else -> null
        }
        if (query.isNullOrEmpty() || role == null || text.isBlank()) {
            io.log(DebuggerLogType.Error, "Usage: msg.add <char id|name> <user|assistant> <text>")
            return
        }
        val charId = resolveCharacterExact(container, query).getOrElse {
            io.log(DebuggerLogType.Error, it.message ?: "Not found")
            return
        }
        val c = container.chats.character(charId) ?: return io.log(DebuggerLogType.Error, "Character not found")
        val now = System.currentTimeMillis()
        val existingSid = container.chats.latestSessionId(charId)
        val replyCharId = if (role == "assistant") charId else ""
        if (existingSid != null) {
            container.chats.appendMessage(existingSid, role, text, now, characterId = replyCharId)
            val count = container.chats.observeMessages(existingSid).first().size
            io.log(DebuggerLogType.Output, "Added $role message to ${c.name} (session $existingSid, $count messages)")
        } else {
            val greeting = container.chats.newGreeting(c, now - 1)
            val added = ChatMessage(newId(), role, text, now, characterId = replyCharId)
            val msgs = listOfNotNull(greeting, added)
            val sid = container.chats.createSession(charId, msgs, now)
            io.log(DebuggerLogType.Output, "Started a chat for ${c.name} (session $sid, ${msgs.size} messages)")
        }
    }

    private suspend fun applyCharacterField(
        container: AppContainer,
        char: EditableCharacter,
        field: String,
        value: String,
    ): Result<EditableCharacter> {
        val v = value.trim()
        return when (field.lowercase()) {
            "name" -> if (v.isEmpty()) Result.failure(IllegalArgumentException("name cannot be empty")) else Result.success(char.copy(name = v))
            "description", "desc" -> Result.success(char.copy(description = v))
            "personality" -> Result.success(char.copy(personality = v))
            "scenario" -> Result.success(char.copy(scenario = v))
            "first", "greeting", "initialmessage" -> Result.success(char.copy(initialMessage = v))
            "examples", "examplemessages" -> Result.success(char.copy(exampleMessages = v))
            "writing", "writingstyle" -> Result.success(char.copy(writingStyle = v))
            "persona" -> Result.success(char.copy(personaId = if (v.lowercase() in CLEAR_WORDS) "" else v))
            "folder" -> {
                if (v.lowercase() in CLEAR_WORDS) return Result.success(char.copy(folderId = ""))
                val folders = container.db.transferDao().folders()
                val match = folders.firstOrNull { it.id == v } ?: folders.firstOrNull { it.name.equals(v, ignoreCase = true) }
                    ?: return Result.failure(IllegalArgumentException("No folder \"$v\""))
                Result.success(char.copy(folderId = match.id))
            }
            "lorebooks" -> {
                if (v.lowercase() in CLEAR_WORDS) return Result.success(char.copy(lorebookIds = emptyList()))
                val ids = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val valid = container.db.transferDao().lorebooks().map { it.id }.toSet()
                val missing = ids.filter { it !in valid }
                if (missing.isNotEmpty()) Result.failure(IllegalArgumentException("Unknown lorebook id(s): ${missing.joinToString(", ")}"))
                else Result.success(char.copy(lorebookIds = ids))
            }
            else -> Result.failure(IllegalArgumentException("Unknown field \"$field\" (help char)"))
        }
    }

    private suspend fun charNewCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val parsed = DebuggerArgs.parseFlags(rest)
        val name = parsed.positional.joinToString(" ").trim()
        if (name.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: char.new <name> [--<field> <value> ...]")
        var ch = EditableCharacter(id = newId(), name = name)
        for ((k, v) in parsed.flags) {
            ch = applyCharacterField(container, ch, k, v).getOrElse {
                io.log(DebuggerLogType.Error, it.message ?: "Invalid field")
                return
            }
        }
        container.library.saveCharacter(ch)
        io.log(DebuggerLogType.Output, "Created [${ch.id}] ${ch.name}")
    }

    private suspend fun charSetCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.getOrNull(0)
        val field = rest.getOrNull(1)
        val value = rest.drop(2).joinToString(" ")
        if (query.isNullOrEmpty() || field.isNullOrEmpty() || rest.size < 3) {
            io.log(DebuggerLogType.Error, "Usage: char.set <id|name> <field> <value>")
            return
        }
        val id = resolveCharacterExact(container, query).getOrElse {
            io.log(DebuggerLogType.Error, it.message ?: "Not found")
            return
        }
        val ch = container.library.editable(id) ?: return io.log(DebuggerLogType.Error, "Character not found")
        val updated = applyCharacterField(container, ch, field, value).getOrElse {
            io.log(DebuggerLogType.Error, it.message ?: "Invalid field")
            return
        }
        container.library.saveCharacter(updated)
        io.log(DebuggerLogType.Output, "Updated [${updated.id}] ${updated.name}: $field")
    }

    private suspend fun charDeleteCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.joinToString(" ").trim()
        if (query.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: char.delete <id|exact name>")
        val id = resolveCharacterExact(container, query).getOrElse {
            io.log(DebuggerLogType.Error, it.message ?: "Not found")
            return
        }
        val name = container.chats.character(id)?.name ?: id
        container.library.deleteCharacter(id).forEach { sid ->
            container.generation.stop(sid)
            container.generation.clearError(sid)
        }
        io.log(DebuggerLogType.Output, "Deleted [$id] $name")
    }

    private suspend fun groupsCommand(container: AppContainer, io: DebuggerIO) {
        val dao = container.db.transferDao()
        val groups = dao.groups()
        if (groups.isEmpty()) return io.log(DebuggerLogType.Info, "No group chats.")
        val names = dao.characters().associate { it.id to it.name }
        val members = dao.groupMembers().groupBy { it.groupChatId }
        val lines = groups.map { g ->
            val m = members[g.id].orEmpty().joinToString(", ") { names[it.characterId] ?: "?${it.characterId}" }
            "  [${g.id}] ${g.name}: $m"
        }
        io.log(DebuggerLogType.Output, "Groups (${groups.size}):\n${lines.joinToString("\n")}")
    }

    private suspend fun groupNewCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val parsed = DebuggerArgs.parseFlags(rest)
        val name = parsed.positional.joinToString(" ").trim()
        val memberQueries = parsed.flags["members"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (name.isEmpty() || memberQueries.isEmpty()) {
            io.log(DebuggerLogType.Error, "Usage: group.new <name> --members <a,b,...> [--desc <text>]")
            return
        }
        val ids = mutableListOf<String>()
        for (q in memberQueries) {
            val id = resolveCharacterExact(container, q).getOrElse {
                io.log(DebuggerLogType.Error, it.message ?: "Not found")
                return
            }
            if (id !in ids) ids += id
        }
        val id = newId()
        val desc = (parsed.flags["desc"] ?: parsed.flags["description"] ?: "").trim()
        container.library.saveGroup(EditableGroup(id, name, desc, ids))
        io.log(DebuggerLogType.Output, "Created group [$id] $name")
    }

    private suspend fun groupDeleteCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.joinToString(" ").trim()
        if (query.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: group.delete <id|exact name>")
        val groups = container.db.transferDao().groups()
        val match = groups.firstOrNull { it.id == query } ?: run {
            val byName = groups.filter { it.name.equals(query, ignoreCase = true) }
            when {
                byName.size == 1 -> byName[0]
                byName.size > 1 -> return io.log(DebuggerLogType.Error, "${byName.size} Groups are named \"$query\"; use an id")
                else -> return io.log(DebuggerLogType.Error, "Group \"$query\" not found (exact id or name)")
            }
        }
        container.library.deleteGroup(match.id).forEach { sid ->
            container.generation.stop(sid)
            container.generation.clearError(sid)
        }
        io.log(DebuggerLogType.Output, "Deleted group [${match.id}] ${match.name}")
    }

    private suspend fun foldersCommand(container: AppContainer, io: DebuggerIO) {
        val dao = container.db.transferDao()
        val folders = dao.folders()
        if (folders.isEmpty()) return io.log(DebuggerLogType.Info, "No folders.")
        val chars = dao.characters()
        val lines = folders.map { f -> "  [${f.id}] ${f.name} (${chars.count { it.folderId == f.id }} characters)" }
        io.log(DebuggerLogType.Output, "Folders (${folders.size}):\n${lines.joinToString("\n")}")
    }

    private suspend fun folderNewCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val name = rest.joinToString(" ").trim()
        if (name.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: folder.new <name>")
        val id = newId()
        container.library.saveFolder(id, name)
        io.log(DebuggerLogType.Output, "Created folder [$id] $name")
    }

    private suspend fun folderDeleteCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.joinToString(" ").trim()
        if (query.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: folder.delete <id|exact name>")
        val folders = container.db.transferDao().folders()
        val match = folders.firstOrNull { it.id == query } ?: run {
            val byName = folders.filter { it.name.equals(query, ignoreCase = true) }
            when {
                byName.size == 1 -> byName[0]
                byName.size > 1 -> return io.log(DebuggerLogType.Error, "${byName.size} Folders are named \"$query\"; use an id")
                else -> return io.log(DebuggerLogType.Error, "Folder \"$query\" not found (exact id or name)")
            }
        }
        container.library.deleteFolder(match.id)
        io.log(DebuggerLogType.Output, "Deleted folder [${match.id}] ${match.name}")
    }

    private suspend fun configCommand(container: AppContainer, io: DebuggerIO) {
        val c = container.prompts.load()
        val persona = c.activePersonaId?.let { id -> c.personas.firstOrNull { it.id == id }?.name ?: id }
        val keyPreview = if (c.apiKey.isNotEmpty()) "****${c.apiKey.takeLast(4)}" else "(not set)"
        io.log(
            DebuggerLogType.Output,
            listOf(
                "Prefix:          ${c.prefix}",
                "Suffix:          ${c.suffix}",
                "User Desc:       ${c.userDescription.ifEmpty { "(empty)" }}",
                "Active Persona:  ${persona ?: "(none)"}",
                "Cutoff Mode:     ${c.historyCutoffMode}",
                "Cutoff Amount:   ${c.historyCutoffAmount}",
                "Provider ID:     ${c.providerId.ifEmpty { "(none)" }}",
                "API URL:         ${c.apiUrl.ifEmpty { "(not set)" }}",
                "API Key:         $keyPreview",
                "Model:           ${c.model}",
                "Temperature:     ${c.temperature.ifEmpty { "(default)" }}",
                "Top P:           ${c.topP.ifEmpty { "(default)" }}",
                "Embedding Model: ${c.ragModel.ifEmpty { "(uses main model)" }}",
                "RAG Source:      ${c.ragSource.ifEmpty { "api" }}",
                "RAG GGUF:        ${c.ragLocalModel.ifEmpty { "(none imported)" }}",
                "RAG Max Entry:   ${c.ragMaxEntriesToSend}",
                "RAG Max Res:     ${c.ragMaxResults}",
                "Strip Thinking:  ${if (c.stripThinkingFromHistory) "on" else "off"}",
            ).joinToString("\n"),
        )
    }

    private suspend fun configSetCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val key = rest.getOrNull(0)?.lowercase()
        val value = rest.drop(1).joinToString(" ")
        if (key.isNullOrEmpty() || rest.size < 2) {
            io.log(DebuggerLogType.Error, "Usage: config.set <prefix|suffix|usr|model|apiurl|apikey|cutoffmode|cutoffamount|ragmodel|ragsource|ragfile> <value>")
            return
        }
        val c = container.prompts.load()
        val next = when (key) {
            "prefix" -> c.with("prefix" to value)
            "suffix" -> c.with("suffix" to value)
            "usr", "user", "userdescription" -> c.with("userDescription" to value)
            "model" -> c.with("model" to value)
            "apiurl", "url" -> c.with("apiUrl" to value)
            "apikey", "key" -> c.with("apiKey" to value)
            "cutoffmode", "mode" -> {
                if (value != "tokens" && value != "messages") return io.log(DebuggerLogType.Error, "cutoffmode must be \"tokens\" or \"messages\"")
                c.with("historyCutoffMode" to value)
            }
            "cutoffamount", "amount" -> c.with("historyCutoffAmount" to value)
            "ragmodel", "embedmodel" -> c.with("ragModel" to value)
            "ragsource", "embedsource" -> {
                if (value != "api" && value != "local") return io.log(DebuggerLogType.Error, "ragsource must be \"api\" or \"local\"")
                c.with("ragSource" to value)
            }
            "ragfile", "embedfile" -> c.with("ragLocalModel" to value)
            else -> return io.log(
                DebuggerLogType.Error,
                "Unknown key \"$key\". Use: prefix, suffix, usr, model, apiurl, apikey, cutoffmode, cutoffamount, ragmodel, ragsource, ragfile",
            )
        }
        container.prompts.save(next)
        io.log(DebuggerLogType.Output, "Updated $key.")
    }

    private suspend fun storageCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val kv = container.db.kvDao()
        val sub = rest.firstOrNull()
        when (sub?.lowercase()) {
            "set" -> {
                val key = rest.getOrNull(1)
                val value = rest.drop(2).joinToString(" ")
                if (key.isNullOrEmpty() || rest.size < 3) return io.log(DebuggerLogType.Error, "Usage: storage.set <key> <value>")
                kv.put(KvEntity(key, value))
                io.log(DebuggerLogType.Output, "Set \"$key\" = \"$value\"")
            }
            "keys" -> {
                val keys = kv.keys()
                io.log(DebuggerLogType.Output, "Keys (${keys.size}):\n${keys.joinToString("\n") { "  $it" }}")
            }
            null -> io.log(DebuggerLogType.Error, "Usage: storage <key> | storage.set <key> <value> | storage.keys")
            else -> {
                val value = kv.get(sub)
                io.log(DebuggerLogType.Output, if (value != null) "$sub = $value" else "$sub not found")
            }
        }
    }

    private suspend fun providersCommand(container: AppContainer, io: DebuggerIO) {
        val list = container.providers.providers()
        val activeId = container.providers.activeId()
        if (list.isEmpty()) return io.log(DebuggerLogType.Info, "No providers configured.")
        val lines = list.map { p ->
            val key = container.providers.getKey(p.id)
            val masked = if (key.isNotEmpty()) ProviderRepository.maskKey(key) else "(none)"
            val active = if (p.id == activeId) " [ACTIVE]" else ""
            "  [${p.id}] ${p.name}$active\n    URL: ${p.url}\n    Key: $masked"
        }
        io.log(DebuggerLogType.Output, "Providers (${list.size}):\n${lines.joinToString("\n")}")
    }

    private suspend fun providerCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        when (rest.firstOrNull()?.lowercase()) {
            "active" -> {
                val activeId = container.providers.activeId()
                if (activeId.isNullOrEmpty()) return io.log(DebuggerLogType.Info, "No active provider set.")
                val p = container.providers.providers().firstOrNull { it.id == activeId }
                    ?: return io.log(DebuggerLogType.Output, "Active ID: $activeId (provider not found)")
                val key = container.providers.getKey(p.id)
                io.log(DebuggerLogType.Output, "Active: ${p.name}\nURL: ${p.url}\nKey: ${if (key.isNotEmpty()) ProviderRepository.maskKey(key) else "(none)"}")
            }
            "key" -> {
                val id = rest.getOrNull(1) ?: return io.log(DebuggerLogType.Error, "Usage: provider.key <id>")
                val key = container.providers.getKey(id)
                io.log(DebuggerLogType.Output, if (key.isNotEmpty()) "Key: ${ProviderRepository.maskKey(key)}\nLength: ${key.length}" else "No key found for this provider.")
            }
            else -> io.log(DebuggerLogType.Error, "Usage: provider <active|key <id>>")
        }
    }

    private suspend fun lorebooksCommand(container: AppContainer, io: DebuggerIO) {
        val list = container.library.observeLorebooks().first()
        if (list.isEmpty()) return io.log(DebuggerLogType.Info, "No lorebooks found.")
        io.log(DebuggerLogType.Output, "Lorebooks (${list.size}):\n${list.joinToString("\n") { "  [${it.id}] ${it.fileName} — ${it.entryCount} entries" }}")
    }

    private suspend fun lorebookCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val id = rest.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: lorebook <id>")
        val list = container.library.observeLorebooks().first()
        val lb = list.firstOrNull { it.id == id || it.fileName.startsWith(id, ignoreCase = true) }
            ?: return io.log(DebuggerLogType.Error, "Lorebook \"$id\" not found.")
        val entries = container.library.lorebookEntries(lb.id)
        val lines = entries.mapIndexed { i, text -> "  ${i + 1}. ${text.take(100)}${if (text.length > 100) "..." else ""}" }
        io.log(DebuggerLogType.Output, "${lb.fileName} (${entries.size} entries):\n${lines.joinToString("\n")}")
    }

    private suspend fun worldBooksCommand(container: AppContainer, io: DebuggerIO) {
        val list = container.worldInfo.observeSummaries().first()
        if (list.isEmpty()) return io.log(DebuggerLogType.Info, "No world books found.")
        io.log(
            DebuggerLogType.Output,
            "World books (${list.size}):\n" + list.joinToString("\n") { "  [${it.id}] ${it.name} — ${it.entryCount} entries" },
        )
    }

    private suspend fun worldBookCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.joinToString(" ").trim()
        if (query.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: worldbook <id|name>")
        val summaries = container.worldInfo.observeSummaries().first()
        val match = summaries.firstOrNull { it.id == query } ?: run {
            val byName = summaries.filter { it.name.equals(query, ignoreCase = true) }
            when {
                byName.size == 1 -> byName[0]
                byName.size > 1 -> return io.log(DebuggerLogType.Error, "${byName.size} world books are named \"$query\"; use an id")
                else -> return io.log(DebuggerLogType.Error, "World book \"$query\" not found (exact id or name)")
            }
        }
        val book = container.worldInfo.loadBook(match.id)
            ?: return io.log(DebuggerLogType.Error, "World book \"$query\" not found.")
        val lines = book.entries.map { e ->
            val flags = buildList {
                if (e.disabled) add("disabled")
                add(e.position.name)
                if (e.constant) add("constant") else if (e.keys.isNotEmpty()) add("keys=${e.keys.joinToString("|")}")
                if (e.position == com.bucket.data.worldinfo.WorldPosition.AtDepth) add("depth=${e.depth}/${e.role.name}")
                if (e.position == com.bucket.data.worldinfo.WorldPosition.Outlet) add("outlet=${e.outlet()}")
                if (e.group.isNotEmpty()) add("group=${e.group}")
            }.joinToString(" · ")
            "  [${e.uid}] ${e.comment.ifEmpty { "(untitled)" }} — $flags"
        }
        io.log(DebuggerLogType.Output, "${book.name} (${book.entries.size} entries):\n${lines.joinToString("\n")}")
    }

    private suspend fun worldScanCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val query = rest.firstOrNull()
        val message = rest.drop(1).joinToString(" ").trim()
        if (query.isNullOrEmpty() || message.isEmpty()) {
            io.log(DebuggerLogType.Error, "Usage: worldscan <id|name> <message>")
            return
        }
        val character = findCharacter(container, query)
            ?: return io.log(DebuggerLogType.Error, "Character \"$query\" not found.")
        val config = container.prompts.load()
        val books = container.worldInfo.loadBooks(character.worldBookIds)
        if (books.isEmpty()) return io.log(DebuggerLogType.Info, "No world books are linked to ${character.name}.")
        val session = container.db.transferDao().sessionsForCharacter(character.id).firstOrNull()
        val state = session?.let { container.worldChat.load(it.id) } ?: WorldInfoChatState()
        val personaId = character.personaId.ifEmpty { config.activePersonaId.orEmpty() }
        val userName = config.personas.firstOrNull { it.id == personaId }?.name?.takeIf { it.isNotBlank() } ?: "User"
        val scan = WorldInfoScanner.scan(
            WorldScanInput(
                history = emptyList(),
                userMessage = message,
                books = books,
                settings = config.worldInfoSettings(),
                chatState = state,
                charName = character.name,
                userName = userName,
                seed = message.hashCode().toLong(),
            ),
        )
        val lines = scan.trace.map { t ->
            val mark = if (t.activated) "✓" else "·"
            val keys = if (t.matchedKeys.isNotEmpty()) " [${t.matchedKeys.joinToString(",")}]" else ""
            "  $mark [${t.bookId}:${t.entry.uid}] ${t.entry.comment.ifEmpty { "(untitled)" }} — ${t.reason}$keys · ${t.tokens}tok"
        }
        io.log(
            DebuggerLogType.Output,
            "Scan for ${character.name} (turn ${state.turn + 1}, ${books.size} books, ${scan.activated.size} activated):\n${lines.joinToString("\n")}",
        )
    }

    private suspend fun embedCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val text = rest.joinToString(" ").ifEmpty { "The quick brown fox jumps over the lazy dog." }
        val config = container.prompts.load()
        val local = config.ragSource == "local"
        if (!local && config.apiUrl.isBlank()) return io.log(DebuggerLogType.Error, "No API URL configured. Run: config.set apiurl <url>")
        val rag = memoryRagConfig(config)
        val model = if (local) config.ragLocalModel else config.ragModel.trim().ifEmpty { config.model }
        io.log(
            DebuggerLogType.Info,
            if (local) "On-device model: ${model.ifEmpty { "(none selected)" }}\nInput: \"$text\""
            else "POST ${ProviderRepository.let { com.bucket.data.providers.ProviderUrls.embeddingsUrl(config.apiUrl) }}\nModel: $model\nInput: \"$text\"",
        )
        try {
            val t0 = System.nanoTime()
            val vec = container.embedder.embed(listOf(text), rag, config)[0]
            val ms = (System.nanoTime() - t0) / 1_000_000
            val sample = vec.take(8).joinToString(", ") { String.format(Locale.US, "%.4f", it) }
            io.log(
                DebuggerLogType.Output,
                "OK: 1 vector in ${ms}ms\nDimensions: ${vec.size}\nFirst values: [$sample${if (vec.size > 8) ", ..." else ""}]",
            )
        } catch (e: Exception) {
            io.log(DebuggerLogType.Error, "Embeddings failed: ${e.message ?: e}")
            io.log(
                DebuggerLogType.Info,
                if (local) "Install the on-device runtime and import a GGUF model in Settings → Lorebooks & RAG."
                else "Set an embedding model with config.set ragmodel <name> — your server must expose the /embeddings endpoint.",
            )
        }
    }

    private suspend fun ragCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val id = rest.firstOrNull()
        val query = rest.drop(1).joinToString(" ")
        if (id.isNullOrEmpty() || query.isBlank()) return io.log(DebuggerLogType.Error, "Usage: rag <lorebook-id> <query>")
        val lb = container.library.observeLorebooks().first().firstOrNull { it.id == id || it.fileName.startsWith(id, ignoreCase = true) }
            ?: return io.log(DebuggerLogType.Error, "Lorebook \"$id\" not found.")
        val entries = container.chats.lorebookEntries(listOf(lb.id))
        if (entries.isEmpty()) return io.log(DebuggerLogType.Info, "${lb.fileName} has no entries.")
        val config = container.prompts.load()
        val rag = memoryRagConfig(config)
        val maxResults = rag.maxResults.toIntOrNull() ?: 5
        val t0 = System.nanoTime()
        val ranked = rankLorebookEntries(query, entries, rag, config, container.embedder)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val lines = ranked.mapIndexed { i, r ->
            val mark = if (i < maxResults && r.score >= MIN_SIMILARITY) "=> " else "   "
            val snippet = r.entry.text.take(60) + if (r.entry.text.length > 60) "..." else ""
            "  $mark${String.format(Locale.US, "%.4f", r.score)}  #${r.entry.id + 1}  $snippet"
        }
        val above = ranked.count { it.score >= MIN_SIMILARITY }
        io.log(
            DebuggerLogType.Output,
            (listOf("Scores in ${ms}ms (cosine; threshold $MIN_SIMILARITY, max results $maxResults):") + lines + listOf("", "$above/${ranked.size} entries above threshold — injecting top ${minOf(maxResults, above)}."))
                .joinToString("\n"),
        )
    }

    private suspend fun memCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val sub = rest.firstOrNull()?.lowercase() ?: "list"
        val args = rest.drop(1)
        when (sub) {
            "help" -> io.log(DebuggerLogType.Info, MEMORY_HELP_TEXT)
            "list" -> {
                val scopeId = args.firstOrNull()
                if (scopeId == null) {
                    val counts = container.memories.allMemories().groupingBy { it.scopeId }.eachCount().toSortedMap()
                    if (counts.isEmpty()) return io.log(DebuggerLogType.Info, "No memories stored.")
                    io.log(DebuggerLogType.Output, counts.entries.joinToString("\n") { "  ${it.key}: ${it.value}" })
                    return
                }
                val list = container.memories.memoriesForScope(scopeId)
                if (list.isEmpty()) return io.log(DebuggerLogType.Info, "No memories in $scopeId.")
                val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                io.log(
                    DebuggerLogType.Output,
                    list.joinToString("\n") { m ->
                        "  ${m.id}\n    ${m.text}\n    created ${fmt.format(Date(m.createdAt))} · ${if (m.vector.isNotEmpty()) "indexed" else "not indexed"}${if (m.pinned) " · pinned" else ""}"
                    },
                )
            }
            "add" -> {
                val scopeId = args.firstOrNull()
                val text = args.drop(1).joinToString(" ").trim()
                if (scopeId.isNullOrEmpty() || text.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: mem.add <scope> <text>")
                val stored = container.memories.saveIndexed(scopeId, text, container.prompts.load(), "")
                io.log(if (stored) DebuggerLogType.Output else DebuggerLogType.Info, if (stored) "Stored and indexed in $scopeId." else "Duplicate memory ignored.")
            }
            "del" -> {
                val id = args.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: mem.del <id>")
                container.memories.delete(id)
                io.log(DebuggerLogType.Output, "Deleted $id.")
            }
            "clear" -> {
                val scopeId = args.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: mem.clear <scope>")
                container.db.chatDao().deleteMemoriesForScope(scopeId)
                io.log(DebuggerLogType.Output, "Cleared $scopeId.")
            }
            "rank" -> {
                val scopeId = args.firstOrNull()
                val query = args.drop(1).joinToString(" ")
                if (scopeId.isNullOrEmpty() || query.isBlank()) return io.log(DebuggerLogType.Error, "Usage: mem.rank <scope> <query>")
                val config = container.prompts.load()
                val rag = memoryRagConfig(config)
                val key = embeddingKey(rag, config)
                val list = container.memories.memoriesForScope(scopeId).filter { it.vectorKey == key && it.vector.isNotEmpty() }
                if (list.isEmpty()) return io.log(DebuggerLogType.Info, "No indexed memories in $scopeId.")
                val t0 = System.nanoTime()
                val vectors = container.embedder.embed(listOf(query), rag, config)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val mc = getMemoryConfig(container.memories.loadSettings(), config)
                val ranked = rankMemories(vectors, list, -1.0, list.size)
                io.log(
                    DebuggerLogType.Output,
                    (listOf("Ranked ${ranked.size} memories in ${ms}ms (inject >= ${mc.minSimilarity}):") +
                        ranked.map { (m, score) ->
                            val mark = if (score >= mc.minSimilarity) "=>" else "  "
                            "  $mark ${String.format(Locale.US, "%.4f", score)}  ${m.text.take(90)}"
                        }).joinToString("\n"),
                )
            }
            "context" -> {
                val sessionId = args.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: mem.context <sessionId> <text>")
                val text = args.drop(1).joinToString(" ")
                val charId = sessionCharacterId(container, sessionId) ?: return io.log(DebuggerLogType.Error, "Session $sessionId not found.")
                val config = container.prompts.load()
                val settings = container.memories.effectiveSettings(charId)
                val mc = getMemoryConfig(settings, config)
                val scopeId = memoryScopeId(mc.scope, charId, sessionId)
                val msgs = container.chats.observeMessages(sessionId).first()
                val block = container.memories.buildContext(MemoryContextInput(scopeId, sessionId, msgs.lastOrNull()?.id, text, settings, config))
                io.log(DebuggerLogType.Output, block.block.ifEmpty { "(nothing injected)" })
            }
            "extract" -> {
                val sessionId = args.firstOrNull() ?: return io.log(DebuggerLogType.Error, "Usage: mem.extract <sessionId> [messagesPerCall]")
                val chunk = args.getOrNull(1)?.toIntOrNull() ?: 0
                val charId = sessionCharacterId(container, sessionId) ?: return io.log(DebuggerLogType.Error, "Session $sessionId not found.")
                val config = container.prompts.load()
                val settings = container.memories.effectiveSettings(charId)
                val mc = getMemoryConfig(settings, config)
                val charName = container.chats.character(charId)?.name ?: "Character"
                val scopeId = memoryScopeId(mc.scope, charId, sessionId)
                val msgs = container.chats.observeMessages(sessionId).first()
                io.log(DebuggerLogType.Info, "Backfilling ${msgs.size} messages into $scopeId...")
                val out = container.memories.backfill(
                    BackfillInput(
                        sessionId = sessionId,
                        characterName = charName,
                        scopeId = scopeId,
                        messages = msgs,
                        settings = settings,
                        config = config,
                        chunkSize = chunk,
                        onProgress = { p -> io.log(DebuggerLogType.Info, "  chunk ${p.done}/${p.total} · ${p.facts} facts") },
                        cancelled = { false },
                    ),
                )
                io.log(DebuggerLogType.Output, if (out.cancelled) "Cancelled." else "Done: ${out.facts} facts from ${out.calls} calls.")
            }
            else -> io.log(DebuggerLogType.Error, "Unknown mem subcommand: \"$sub\". Type: help mem")
        }
    }

    private suspend fun sessionCharacterId(container: AppContainer, sessionId: String): String? = withContext(Dispatchers.IO) {
        container.db.openHelper.readableDatabase.query("SELECT character_id FROM chat_sessions WHERE id = ?", arrayOf(sessionId)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private suspend fun settingsCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val s = container.settings.first()
        val filter = rest.firstOrNull()?.lowercase()
        val keys = if (filter != null) DebuggerArgs.SETTING_KEYS.filter { it.lowercase().contains(filter) } else DebuggerArgs.SETTING_KEYS
        if (keys.isEmpty()) return io.log(DebuggerLogType.Error, "No setting matches \"${rest[0]}\"")
        val width = keys.maxOf { it.length }
        io.log(DebuggerLogType.Output, keys.joinToString("\n") { k -> "${k.padEnd(width)} = ${DebuggerArgs.settingValue(s, k)}" })
    }

    private suspend fun settingsSetCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val key = DebuggerArgs.resolveSettingKey(rest.firstOrNull())
        val value = rest.drop(1).joinToString(" ")
        if (key == null || rest.size < 2) {
            io.log(
                DebuggerLogType.Error,
                if (rest.isNotEmpty() && key == null) "Unknown setting \"${rest[0]}\" (run \"settings\" for the list)"
                else "Usage: settings.set <key> <value>",
            )
            return
        }
        val current = container.settings.first()
        val next = DebuggerArgs.applySettingValue(current, key, value).getOrElse {
            io.log(DebuggerLogType.Error, it.message ?: "Invalid setting")
            return
        }
        container.settingsStore.save(next)
        io.log(DebuggerLogType.Output, "$key: ${DebuggerArgs.settingValue(current, key)} -> ${DebuggerArgs.settingValue(next, key)}")
    }

    private suspend fun testCommand(container: AppContainer, rest: List<String>, io: DebuggerIO, verbose: VerboseController) {
        if ("--verbose" in rest && !verbose.isEnabled()) verbose.enable()
        val config = container.prompts.load()
        val url = config.apiUrl.trim()
        val key = config.apiKey.trim()
        io.log(DebuggerLogType.Info, "Running diagnostics...")
        if (url.isEmpty()) return io.log(DebuggerLogType.Error, "FAIL: No API URL configured. Run: config.set apiurl <url>")
        io.log(DebuggerLogType.Info, "URL:  $url")
        io.log(DebuggerLogType.Info, "Key:  ${if (key.length > 12) key.take(8) + "..." + key.takeLast(4) else if (key.isEmpty()) "(none)" else "***"}")
        io.log(DebuggerLogType.Info, "Model: ${config.model}")
        val baseUrl = url.replace(Regex("/chat/completions/?$"), "").replace(Regex("/v1/?$"), "")
        io.log(DebuggerLogType.Info, "\nTesting connectivity to $baseUrl ...")
        if (LocalNetwork.isLocalNetworkUrl(baseUrl)) {
            io.log(DebuggerLogType.Info, "Local network host detected.")
        }
        withContext(Dispatchers.IO) {
            val client = container.endpoint.rawHttpClient().newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
            try {
                val t0 = System.nanoTime()
                client.newCall(Request.Builder().url(baseUrl).get().build()).execute().use { resp ->
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    io.log(DebuggerLogType.Output, "Connected in ${ms}ms — status ${resp.code}")
                }
            } catch (e: Exception) {
                io.log(DebuggerLogType.Error, "FAIL: Could not reach server — ${e.message ?: e}")
                return@withContext
            }
        }
        io.log(DebuggerLogType.Info, "\nSending minimal test POST (streaming)...")
        var chunks = 0
        var firstTokenMs: Long? = null
        val t0 = System.nanoTime()
        try {
            val req = container.endpoint.buildRequest(
                listOf(ChatTurn("user", "hi")),
                EndpointConfig(url, key, config.model.ifEmpty { "gpt-4o" }, extraBody = """{"max_tokens":5}""", apiType = config.apiType),
            )
            container.endpoint.stream(req, key, "hi") {
                chunks++
                if (firstTokenMs == null) {
                    firstTokenMs = (System.nanoTime() - t0) / 1_000_000
                    io.log(DebuggerLogType.Output, "First token in ${firstTokenMs}ms")
                }
            }
            val ms = (System.nanoTime() - t0) / 1_000_000
            io.log(DebuggerLogType.Output, "\nDone in ${ms}ms ($chunks chunks) — streaming works.")
        } catch (e: Exception) {
            io.log(DebuggerLogType.Error, "FAIL: POST failed — ${e.message ?: e}")
        }
    }

    private suspend fun apiCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val method = rest.getOrNull(0)?.uppercase()
        val url = rest.getOrNull(1)
        if (method.isNullOrEmpty() || url.isNullOrEmpty()) {
            io.log(DebuggerLogType.Error, "Usage: api <GET|POST|PUT|DELETE> <url> [--body <json>]")
            return
        }
        val bodyIdx = rest.indexOf("--body")
        val bodyText = if (bodyIdx >= 0) rest.drop(bodyIdx + 1).joinToString(" ") else null
        io.log(DebuggerLogType.Info, "$method $url${if (bodyText != null) "\nBody: $bodyText" else ""}")
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url)
            if (bodyText != null && method != "GET") {
                builder.method(method, bodyText.toRequestBody("application/json; charset=utf-8".toMediaType()))
            } else {
                builder.method(method, null)
            }
            container.endpoint.rawHttpClient().newCall(builder.build()).execute().use { resp ->
                val text = resp.body.string()
                val formattedBody = runCatching {
                    val el = Json.parseToJsonElement(text)
                    prettyJson.encodeToString(JsonElement.serializer(), el)
                }.getOrDefault(text)
                io.log(DebuggerLogType.Output, "Status: ${resp.code} ${resp.message}\n\n$formattedBody")
            }
        }
    }

    private fun tiktokenCommand(rest: List<String>, io: DebuggerIO) {
        val text = rest.joinToString(" ").ifEmpty { "The quick brown fox jumps over the lazy dog. Hello world!" }
        val tokens = ceil(text.length / 4.0).toInt()
        io.log(DebuggerLogType.Output, "Text length: ${text.length} chars\nToken estimate (ceil(len/4)): $tokens tokens")
    }

    private suspend fun crashCommand(container: AppContainer, io: DebuggerIO) {
        io.log(DebuggerLogType.Info, "Triggering crash backup...")
        val dir = File(container.appContext.cacheDir, "crash_debug").apply { deleteRecursively() }
        val report = CrashManager.buildReport("crash", RuntimeException("Debugger crash test"), "Debugger", CrashManager.appVersion(container.appContext))
        val out = withContext(Dispatchers.IO) {
            val built = CrashManager.buildCrashExport(container.transfer, dir, report, container.events)
            container.crashBackups.store(built.file, built.suggestedName)
        }
        dir.deleteRecursively()
        io.log(DebuggerLogType.Output, "Crash backup saved to: ${out.absolutePath}")
    }

    private fun unlockCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        if (rest.firstOrNull()?.lowercase() == "sysstats") {
            container.toggleSysStats()
            io.log(DebuggerLogType.Output, "System stats overlay toggled.")
        } else {
            io.log(DebuggerLogType.Error, "Usage: unlock sysstats")
        }
    }

    private suspend fun activityCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val sub = rest.firstOrNull()?.lowercase()
        when (sub) {
            "clear" -> {
                container.events.clear()
                io.log(DebuggerLogType.Output, "Activity log cleared.")
            }
            "status" -> io.log(
                DebuggerLogType.Output,
                if (container.events.enabled) "Activity logging is ON (toggle in Settings > Developer)."
                else "Activity logging is OFF (toggle in Settings > Developer).",
            )
            else -> {
                val limit = sub?.toIntOrNull()?.coerceIn(1, 200) ?: 20
                val mem = container.events.recent(limit)
                val all = if (mem.isNotEmpty()) mem else container.events.loadPersisted().takeLast(limit).reversed()
                if (all.isEmpty()) {
                    io.log(
                        DebuggerLogType.Info,
                        if (container.events.enabled) "No activity yet. Perform some actions and they will appear here."
                        else "Activity logging is disabled. Enable it in Settings > Developer first.",
                    )
                } else {
                    val fmt = DateFormat.getTimeInstance(DateFormat.MEDIUM)
                    io.log(DebuggerLogType.Output, "Activity (last ${all.size}):\n" + all.joinToString("\n") { "  ${fmt.format(Date(it.timestamp))}  ${it.summary}" })
                }
            }
        }
    }

    private fun encryptCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val sub = rest.firstOrNull()?.lowercase()
        if (sub.isNullOrEmpty() || sub == "help") {
            io.log(DebuggerLogType.Info, "Encryption Commands:\n  encrypt <text>\n  decrypt <hex>\n  encrypt roundtrip <text>\n  encrypt test")
            return
        }
        when (sub) {
            "test" -> {
                val cases = listOf("Hello, world!", "", "Special !@#\$%^&*()", "Unicode: 你好世界 🎉 émojis ñ", "a".repeat(1000))
                var passed = 0
                var failed = 0
                for (tc in cases) {
                    val enc = container.crypto.encrypt(tc)
                    val dec = container.crypto.decrypt(enc)
                    if (dec == tc) passed++ else {
                        failed++
                        io.log(DebuggerLogType.Error, "FAIL: roundtrip mismatch for \"${tc.take(50)}...\"")
                    }
                }
                io.log(DebuggerLogType.Output, "Encryption test: $passed passed, $failed failed")
            }
            "roundtrip" -> {
                val text = rest.drop(1).joinToString(" ")
                if (text.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: encrypt roundtrip <text>")
                val enc = container.crypto.encrypt(text)
                val dec = container.crypto.decrypt(enc)
                io.log(DebuggerLogType.Output, "Encrypted:  ${enc.take(80)}${if (enc.length > 80) "..." else ""} (${enc.length} chars)\nDecrypted:  $dec\nRoundtrip:  ${if (dec == text) "OK" else "MISMATCH"}")
            }
            "decrypt" -> {
                val hex = rest.drop(1).joinToString(" ")
                if (hex.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: encrypt decrypt <hex>")
                io.log(DebuggerLogType.Output, "Decrypted: ${container.crypto.decrypt(hex)}")
            }
            else -> {
                val text = rest.joinToString(" ")
                val enc = container.crypto.encrypt(text)
                io.log(DebuggerLogType.Output, "Encrypted: $enc\nLength:    ${enc.length} chars")
            }
        }
    }

    private suspend fun dbCommand(container: AppContainer, rest: List<String>, io: DebuggerIO) {
        val sub = rest.firstOrNull()?.lowercase()
        if (sub == null || sub == "help") return io.log(DebuggerLogType.Info, DB_HELP_TEXT)
        val sqlDb = container.db.openHelper.readableDatabase
        when (sub) {
            "info" -> withContext(Dispatchers.IO) {
                val sessions = sqlDb.query("SELECT COUNT(*) FROM chat_sessions").use { if (it.moveToFirst()) it.getInt(0) else 0 }
                val msgs = sqlDb.query("SELECT COUNT(*) FROM chat_messages").use { if (it.moveToFirst()) it.getInt(0) else 0 }
                val mode = sqlDb.query("PRAGMA journal_mode").use { if (it.moveToFirst()) it.getString(0) else "?" }
                io.log(DebuggerLogType.Output, "Sessions: $sessions\nMessages: $msgs\nJournal:  $mode")
            }
            "tables" -> withContext(Dispatchers.IO) {
                val names = mutableListOf<String>()
                sqlDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%' ORDER BY name").use { c ->
                    while (c.moveToNext()) names += c.getString(0)
                }
                val lines = names.map { n ->
                    require(IDENT_RE.matches(n)) { "Invalid identifier: $n" }
                    val cnt = sqlDb.query("SELECT COUNT(*) FROM \"$n\"").use { if (it.moveToFirst()) it.getInt(0) else 0 }
                    "  $n: $cnt rows"
                }
                io.log(DebuggerLogType.Output, "Tables:\n${lines.joinToString("\n")}")
            }
            "schema" -> {
                val table = rest.getOrNull(1) ?: return io.log(DebuggerLogType.Error, "Usage: db schema <table>")
                require(IDENT_RE.matches(table)) { "Invalid identifier: \"$table\"" }
                withContext(Dispatchers.IO) {
                    val lines = mutableListOf<String>()
                    sqlDb.query("PRAGMA table_info(\"$table\")").use { c ->
                        while (c.moveToNext()) {
                            val name = c.getString(c.getColumnIndexOrThrow("name"))
                            val type = c.getString(c.getColumnIndexOrThrow("type"))
                            val notNull = c.getInt(c.getColumnIndexOrThrow("notnull")) != 0
                            val dflt = c.getString(c.getColumnIndexOrThrow("dflt_value"))
                            val pk = c.getInt(c.getColumnIndexOrThrow("pk")) != 0
                            lines += "  $name $type${if (notNull) " NOT NULL" else ""}${if (dflt != null) " DEFAULT $dflt" else ""}${if (pk) " PRIMARY KEY" else ""}"
                        }
                    }
                    if (lines.isEmpty()) io.log(DebuggerLogType.Error, "Table \"$table\" not found.")
                    else io.log(DebuggerLogType.Output, "Schema for $table:\n${lines.joinToString("\n")}")
                }
            }
            "lookat" -> {
                val query = rest.getOrNull(1) ?: return io.log(DebuggerLogType.Error, "Usage: db lookat <character>")
                val c = findCharacter(container, query) ?: return io.log(DebuggerLogType.Error, "Character \"$query\" not found.")
                val sessions = container.db.transferDao().sessionsForCharacter(c.id)
                if (sessions.isEmpty()) return io.log(DebuggerLogType.Info, "No session for ${c.name}.")
                val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                val blocks = sessions.map { s ->
                    val cnt = container.db.transferDao().messages(s.id).size
                    "Session:    ${s.id}\nCreated:    ${fmt.format(Date(s.createdAt))}\nUpdated:    ${fmt.format(Date(s.updatedAt))}\nMessages:   $cnt"
                }
                io.log(DebuggerLogType.Output, "Character: ${c.name} (${c.id})\n\n${blocks.joinToString("\n\n")}")
            }
            "lookfor" -> {
                val query = rest.drop(1).joinToString(" ")
                if (query.isEmpty()) return io.log(DebuggerLogType.Error, "Usage: db lookfor <query>")
                val matches = withContext(Dispatchers.IO) {
                    val out = mutableListOf<Pair<String, String>>()
                    sqlDb.query("SELECT role, content FROM chat_messages ORDER BY timestamp DESC").use { cur ->
                        while (cur.moveToNext() && out.size < 50) {
                            val role = cur.getString(0)
                            val text = runCatching { container.crypto.decrypt(cur.getString(1)) }.getOrDefault("")
                            if (text.contains(query, ignoreCase = true)) out += role to text
                        }
                    }
                    out
                }
                if (matches.isEmpty()) io.log(DebuggerLogType.Info, "No messages matching \"$query\".")
                else io.log(DebuggerLogType.Output, "Results (${matches.size}):\n" + matches.joinToString("\n") { (r, t) -> "  [$r] ${t.take(100)}${if (t.length > 100) "..." else ""}" })
            }
            "sessions" -> withContext(Dispatchers.IO) {
                val names = container.db.transferDao().characters().associate { it.id to it.name }
                val groups = container.db.transferDao().groups().associate { it.id to it.name }
                val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                val lines = mutableListOf<String>()
                sqlDb.query(
                    "SELECT s.id, s.character_id, s.group_chat_id, s.updated_at, COUNT(m.id) FROM chat_sessions s LEFT JOIN chat_messages m ON m.session_id = s.id GROUP BY s.id ORDER BY s.updated_at DESC",
                ).use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getString(0)
                        val cid = cur.getString(1)
                        val gid = cur.getString(2)
                        val updated = cur.getLong(3)
                        val cnt = cur.getInt(4)
                        val label = if (gid.isNotEmpty()) groups[gid] ?: gid else names[cid] ?: "?"
                        lines += "  [$id] $label — $cnt msgs — updated ${fmt.format(Date(updated))}"
                    }
                }
                if (lines.isEmpty()) io.log(DebuggerLogType.Info, "No sessions found.")
                else io.log(DebuggerLogType.Output, "Sessions (${lines.size}):\n${lines.joinToString("\n")}")
            }
            else -> io.log(DebuggerLogType.Error, "Unknown DB subcommand: \"$sub\". Type \"help db\" for available commands.")
        }
    }

    private fun helpCommand(rest: List<String>, io: DebuggerIO) {
        val text = when (rest.firstOrNull()?.lowercase()) {
            "db" -> DB_HELP_TEXT
            "provider" -> PROVIDER_HELP
            "lorebook" -> LOREBOOK_HELP
            "worldbook", "worldbooks", "worldscan" -> WORLD_HELP
            "rag", "embed" -> RAG_HELP
            "char", "chars" -> CHAR_EDIT_HELP
            "group", "groups", "folder" -> GROUP_HELP
            "msg" -> MSG_HELP
            "settings" -> SETTINGS_HELP
            "mem", "memory" -> MEMORY_HELP_TEXT
            else -> GENERAL_HELP
        }
        io.log(DebuggerLogType.Info, text)
    }

    private const val DB_HELP_TEXT = """DB Commands:
  db                                Show this help
  db info                           Show DB info (row counts, journal mode)
  db lookat <character>             Show session info for a character
  db lookfor <query>                Search messages for text
  db sessions                       List all sessions with message counts
  db tables                         List all tables and row counts
  db schema <table>                 Show table schema"""

    private const val PROVIDER_HELP = """Provider Commands:
  providers                         List all API providers
  provider.active                   Show the active provider
  provider.key <id>                 Show masked API key for a provider"""

    private const val LOREBOOK_HELP = """Lorebook Commands:
  lorebooks                         List all lorebooks
  lorebook <id>                     Show lorebook entries"""

    private const val WORLD_HELP = """World Info Commands:
  worldbooks                        List all world books
  worldbook <id|exact name>         Show world book entries
  worldscan <char id|name> <text>   Run the World Info scan for a character (no LLM call)"""

    private val RAG_HELP = """RAG / Embedding Commands:
  embed [text]                      Test embeddings (API or on-device); shows model, dims and latency
  rag <id> <query>                  Rank a lorebook's entries against the query by cosine similarity
  Entries scoring >= $MIN_SIMILARITY are injected, at most "max results" of them."""

    private const val CHAR_EDIT_HELP = """Character Editing:
  char.new <name> [--<field> <value> ...]   Create a character; prints its id
  char.set <id|name> <field> <value>        Change one field
  char.delete <id|exact name>               Delete a character

  Fields: name, description (desc), personality, scenario,
          first (greeting), examples, writing, folder (name|id|none),
          persona (id|none), lorebooks (comma-separated ids|none)"""

    private const val GROUP_HELP = """Groups & Folders:
  groups                                    List group chats
  group.new <name> --members <a,b,...>      Create a group (members: ids or exact names)
     [--desc <text>]
  group.delete <id|exact name>              Delete a group chat
  folders                                   List folders
  folder.new <name>                         Create a folder
  folder.delete <id|exact name>             Delete a folder"""

    private const val MSG_HELP = """Message Commands:
  msg.add <char id|name> <user|assistant> <text>
      Append a message to the character's latest chat (no LLM call)."""

    private const val SETTINGS_HELP = """Settings Commands:
  settings [filter]                 List settings (key = value), optionally filtered
  settings.set <key> <value>        Change a setting live
  settings.set <key> default        Reset a setting to its default"""

    private const val MEMORY_HELP_TEXT = """Memory Commands:
  mem                               List memory scopes and counts
  mem.list <scope>                  List memories in a scope
  mem.add <scope> <text>            Store a memory (indexed immediately)
  mem.del <id>                      Delete a memory by id
  mem.rank <scope> <query>          Rank memories against a query
  mem.context <sessionId> <text>    Show the block retrieval would inject
  mem.extract <sessionId> [chunk]   Backfill memories from a session
  mem.clear <scope>                 Delete every memory in a scope"""

    private val GENERAL_HELP = """General:
  help [topic]                      Show help (db, provider, lorebook, worldbook, rag, char, group, msg, settings, mem)
  verbose [on|off]                  Toggle HTTP request logging
  test [--verbose]                  Diagnose API connection
  clear                             Clear terminal output

Characters & Chat:
  chars / char <id|name>            List or inspect characters
  prompt <id|name> <message>        Build prompt and show messages
  send <id|name> <message>          Build prompt and send to LLM
  history <id|name>                 Show chat history
  msg.add / char.new / char.set / char.delete
  groups / group.new / group.delete / folders / folder.new / folder.delete

Providers & Config:
  providers / provider.active / provider.key <id>
  config / config.set <key> <value>
  storage <key> / storage.set <key> <value> / storage.keys
  lorebooks / lorebook <id> / worldbooks / worldbook <id|name> / worldscan <char> <text>
  embed [text] / rag <id> <query> / mem [sub]

Theme & Tools:
  settings [filter] / settings.set <key> <value>
  api <METHOD> <url> [--body <json>]
  crash / activity [N|clear|status] / encrypt [test|roundtrip|decrypt|<text>] / unlock sysstats
  db [info|tables|schema|lookat|lookfor|sessions]"""
}
