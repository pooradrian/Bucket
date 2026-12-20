package com.bucket.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bucket.AppContainer
import com.bucket.chat.LocalNetwork
import com.bucket.data.db.KvEntity
import com.bucket.data.chat.ChatRepository.Companion.newId
import com.bucket.data.chat.isSummaryMessage
import com.bucket.data.home.HomeCharacter
import com.bucket.data.home.HomeData
import com.bucket.data.home.WELCOME_ID
import com.bucket.data.library.EditableGroup
import com.bucket.ui.chat.CarouselOverlay
import com.bucket.ui.chat.ChatController
import com.bucket.ui.chat.ChatScreen
import com.bucket.ui.chat.ChatTarget
import com.bucket.ui.chat.HistorySheet
import com.bucket.ui.chat.NamePopup
import com.bucket.ui.debug.DebuggerScreen
import com.bucket.ui.debug.SysStatsOverlay
import com.bucket.ui.editor.CharacterEditorScreen
import com.bucket.ui.editor.FolderPickerSheet
import com.bucket.ui.editor.GroupEditorSheet
import com.bucket.ui.home.HomeActions
import com.bucket.ui.home.MenuList
import com.bucket.ui.home.TabBar
import com.bucket.ui.home.WelcomeGuide
import com.bucket.ui.settings.SettingsScreen
import com.bucket.ui.theme.Bucket
import com.bucket.ui.transfer.CrashBackupsScreen
import com.bucket.ui.transfer.TransferScreen
import kotlinx.coroutines.launch

private enum class Route { Home, Settings, LegacyProbe, Editor, Transfer, CrashBackups, Debugger }

private sealed interface OpenChat {
    data object Welcome : OpenChat
    data class Chat(val target: ChatTarget) : OpenChat
}

private sealed interface GroupSheet {
    data class Edit(val group: EditableGroup, val creating: Boolean = false) : GroupSheet
    data class Convert(val characterId: String, val name: String, val sessionId: String) : GroupSheet
}

private const val ASKED_NOTIFICATIONS_KEY = "__next.askedNotifications"

/**
 * Reports `height - imePx`: the view stays pinned to the screen bottom and is uncovered by the IME's own
 * window, instead of jumping when the window is resized and flagged by `isImeVisible` afterwards.
 */
private fun Modifier.imeCollapse(imePx: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, (placeable.height - imePx).coerceAtLeast(0)) { placeable.place(0, 0) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun App(container: AppContainer) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var route by rememberSaveable { mutableStateOf(Route.Home) }
    var openChat by remember { mutableStateOf<OpenChat?>(null) }
    val expandedFolders = rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf(emptySet<String>()) }
    var chatTab by remember { mutableStateOf(false) }
    var lastBack by remember { mutableLongStateOf(0L) }
    val home: HomeData? by remember { container.home.observe() }.collectAsStateWithLifecycle(null)
    val runs by container.generation.runs.collectAsStateWithLifecycle()
    val errors by container.generation.errors.collectAsStateWithLifecycle()
    val warnings by container.generation.warnings.collectAsStateWithLifecycle()
    val summarizing by container.generation.summarizing.collectAsStateWithLifecycle()
    val showSysStats by container.showSysStats.collectAsStateWithLifecycle()

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    var editorCharacterId by rememberSaveable { mutableStateOf<String?>(null) }
    var groupSheet by remember { mutableStateOf<GroupSheet?>(null) }
    var movingCharacter by remember { mutableStateOf<HomeCharacter?>(null) }
    var renamingFolder by remember { mutableStateOf<Pair<String, String>?>(null) }

    val chatTarget = (openChat as? OpenChat.Chat)?.target
    val chatController = remember(chatTarget) { chatTarget?.let { ChatController(container, it) } }
    DisposableEffect(chatController) { onDispose { chatController?.close() } }

    // LAN providers need ACCESS_LOCAL_NETWORK (targetSdk 37); notifications are asked for once.
    var pendingRequest by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingNeedsLocal by remember { mutableStateOf(false) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = pendingRequest
        pendingRequest = null
        if (action == null) return@rememberLauncherForActivityResult
        if (pendingNeedsLocal && result[LocalNetwork.PERMISSION] == false) {
            toast("Local network access denied. Allow Nearby devices for Bucket in Android settings to reach LAN servers.")
            return@rememberLauncherForActivityResult
        }
        action()
    }
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    fun guardRequest(action: () -> Unit) {
        scope.launch {
            val url = container.prompts.load().apiUrl
            val needLocal = Build.VERSION.SDK_INT >= 37 && LocalNetwork.isLocalNetworkUrl(url) && !granted(LocalNetwork.PERMISSION)
            val askNotif = Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS) &&
                container.db.kvDao().get(ASKED_NOTIFICATIONS_KEY) == null
            if (!needLocal && !askNotif) {
                action()
                return@launch
            }
            if (askNotif) container.db.kvDao().put(KvEntity(ASKED_NOTIFICATIONS_KEY, "1"))
            pendingRequest = action
            pendingNeedsLocal = needLocal
            permLauncher.launch(
                buildList {
                    if (needLocal) add(LocalNetwork.PERMISSION)
                    if (askNotif) add(Manifest.permission.POST_NOTIFICATIONS)
                }.toTypedArray(),
            )
        }
    }

    when (route) {
        Route.Settings -> {
            val localLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            SettingsScreen(
                container = container,
                onClose = { route = Route.Home },
                onTransfer = { route = Route.Transfer },
                onLegacyProbe = { route = Route.LegacyProbe },
                onOpenDebugger = { route = Route.Debugger },
                onLocalUrlSaved = { url ->
                    if (Build.VERSION.SDK_INT >= 37 && LocalNetwork.isLocalNetworkUrl(url) && !granted(LocalNetwork.PERMISSION)) {
                        localLauncher.launch(LocalNetwork.PERMISSION)
                    }
                },
            )
            return
        }
        Route.Transfer -> {
            BackHandler { route = Route.Settings }
            TransferScreen(container, onBack = { route = Route.Settings }, onCrashBackups = { route = Route.CrashBackups })
            return
        }
        Route.CrashBackups -> {
            BackHandler { route = Route.Transfer }
            CrashBackupsScreen(container, onBack = { route = Route.Transfer })
            return
        }
        Route.Debugger -> {
            BackHandler { route = Route.Settings }
            DebuggerScreen(container, onClose = { route = Route.Settings })
            return
        }
        Route.LegacyProbe -> {
            BackHandler { route = Route.Settings }
            LegacyScreen(onBack = { route = Route.Settings })
            return
        }
        Route.Editor -> {
            CharacterEditorScreen(
                container = container,
                characterId = editorCharacterId,
                home = home,
                onClose = { route = Route.Home },
                onSaved = { route = Route.Home },
            )
            return
        }
        Route.Home -> Unit
    }

    fun stopSessions(ids: List<String>) = ids.forEach {
        container.generation.stop(it)
        container.generation.clearError(it)
    }

    BackHandler {
        val now = System.currentTimeMillis()
        if (now - lastBack < 2000) {
            (ctx as? android.app.Activity)?.finish()
        } else {
            lastBack = now
            toast("Press back again to exit")
        }
    }

    val hasChat = openChat != null
    val isChat = chatTab && hasChat
    fun closeChatIf(target: ChatTarget) {
        if ((openChat as? OpenChat.Chat)?.target?.let { it == target || (it is ChatTarget.Group && target is ChatTarget.Group && it.id == target.id) } == true) {
            openChat = null
            chatTab = false
        }
    }
    val actions = remember {
        HomeActions(
            openCharacter = { ch ->
                openChat = if (ch.id == WELCOME_ID) OpenChat.Welcome else OpenChat.Chat(ChatTarget.Character(ch.id))
                chatTab = true
            },
            openGroup = { g -> openChat = OpenChat.Chat(ChatTarget.Group(g.id)); chatTab = true },
            dismissWelcome = {
                scope.launch { container.db.kvDao().put(KvEntity("welcome_dismissed", "true")) }
                if (openChat == OpenChat.Welcome) { openChat = null; chatTab = false }
            },
            editCharacter = { ch -> editorCharacterId = ch.id; route = Route.Editor },
            moveCharacter = { ch -> movingCharacter = ch },
            deleteCharacter = { ch ->
                closeChatIf(ChatTarget.Character(ch.id))
                scope.launch { stopSessions(container.library.deleteCharacter(ch.id)) }
            },
            renameFolder = { f -> renamingFolder = f.id to f.name },
            deleteFolder = { f -> scope.launch { container.library.deleteFolder(f.id) } },
            editGroup = { g -> groupSheet = GroupSheet.Edit(EditableGroup(g.id, g.name, g.description, g.memberIds)) },
            deleteGroup = { g ->
                closeChatIf(ChatTarget.Group(g.id))
                scope.launch { stopSessions(container.library.deleteGroup(g.id)) }
            },
        )
    }
    val keyboard = WindowInsets.isImeVisible
    val imePx = WindowInsets.ime.getBottom(LocalDensity.current)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(Bucket.colors.bgPrimary).statusBarsPadding().imePadding()) {
            Box(Modifier.weight(1f)) {
                if (isChat) {
                    when (val oc = openChat) {
                        OpenChat.Welcome -> WelcomeGuide()
                        is OpenChat.Chat -> chatController?.let { cc ->
                            val sid = cc.sessionId
                            ChatScreen(
                                controller = cc,
                                run = sid?.let { runs[it] },
                                error = sid?.let { errors[it] }?.takeIf { it.isNotEmpty() },
                                summarizing = sid != null && sid in summarizing,
                                warnings = sid?.let { warnings[it] }.orEmpty(),
                                keyboardVisible = keyboard,
                                guard = ::guardRequest,
                                onToast = ::toast,
                            )
                        }
                        null -> Unit
                    }
                } else {
                    MenuList(
                        data = home,
                        actions = actions,
                        expandedFolders = expandedFolders.value,
                        onToggleFolder = { id ->
                            expandedFolders.value =
                                if (id in expandedFolders.value) expandedFolders.value - id
                                else expandedFolders.value + id
                        },
                    )
                }
            }
            TabBar(
                hasChat = hasChat,
                isChat = isChat,
                onSettings = { route = Route.Settings },
                onNewCharacter = { editorCharacterId = null; route = Route.Editor },
                onNewGroup = { groupSheet = GroupSheet.Edit(EditableGroup(newId(), "", "", emptyList()), creating = true) },
                onMenu = { chatTab = false },
                onChat = { chatTab = true },
                onCloseChat = { openChat = null; chatTab = false },
                modifier = Modifier.navigationBarsPadding().imeCollapse(if (isChat) imePx else 0),
            )
        }
        val history = chatController?.takeIf { isChat && it.historyOpen }
        if (history != null) {
            HistorySheet(
                history,
                onClose = { history.historyOpen = false },
                onEditGroup = {
                    history.historyOpen = false
                    val g = history.group
                    val stored = home?.groups?.firstOrNull { it.id == g?.id }
                    if (g != null) groupSheet = GroupSheet.Edit(EditableGroup(g.id, g.name, g.description, stored?.memberIds ?: g.members.map { it.id }))
                },
                onConvertToGroup = {
                    val ch = history.character
                    val sid = history.sessionId
                    if (ch != null && sid != null) groupSheet = GroupSheet.Convert(ch.id, ch.name, sid)
                },
            )
        }
        val activeChat = chatController?.takeIf { isChat }
        val carouselId = activeChat?.carouselMessageId
        if (activeChat != null && carouselId != null) {
            val msgs = activeChat.displayed
            val targetMsg = msgs.firstOrNull { it.id == carouselId }
            val sid = activeChat.sessionId
            val activeRun = sid?.let { runs[it] }
            val sending = activeRun != null || activeChat.isBusy()
            val lastAssistantId = msgs.lastOrNull()?.takeIf { it.role == "assistant" && !it.isSummaryMessage }?.id
            if (targetMsg != null) {
                CarouselOverlay(
                    message = targetMsg,
                    liveRun = activeRun,
                    isLastAssistant = targetMsg.id == lastAssistantId,
                    sending = sending,
                    controller = activeChat,
                    error = sid?.let { errors[it] }?.takeIf { it.isNotEmpty() },
                    depth = msgs.indexOfFirst { it.id == targetMsg.id }.let { if (it < 0) 0 else msgs.lastIndex - it },
                    origin = activeChat.carouselOrigin,
                    onReady = { activeChat.carouselReady = true },
                    onRetry = { guardRequest(activeChat::retry) },
                    onRegenerate = { guardRequest(activeChat::regenerate) },
                    onOpenAttachment = { idx -> activeChat.viewerTarget = targetMsg.id to idx },
                    onClose = activeChat::closeCarousel,
                )
            } else {
                SideEffect { activeChat.closeCarousel() }
            }
        }
        when (val gs = groupSheet) {
            is GroupSheet.Edit -> GroupEditorSheet(
                characters = home?.characters.orEmpty(),
                group = gs.group,
                title = if (gs.creating) "Create Group Chat" else "Edit Group Chat",
                saveLabel = if (gs.creating) "Create Group" else "Save Group",
                onClose = { groupSheet = null },
                onSave = { g ->
                    groupSheet = null
                    scope.launch { container.library.saveGroup(g) }
                },
            )
            is GroupSheet.Convert -> GroupEditorSheet(
                characters = home?.characters.orEmpty(),
                group = null,
                fixedMemberId = gs.characterId,
                defaultName = gs.name,
                title = "Convert to Group Chat",
                saveLabel = "Convert",
                onClose = { groupSheet = null },
                onSave = { g ->
                    groupSheet = null
                    scope.launch {
                        container.library.convertSessionToGroup(gs.sessionId, g)
                        openChat = OpenChat.Chat(ChatTarget.Group(g.id, gs.sessionId))
                        chatTab = true
                    }
                },
            )
            null -> Unit
        }
        movingCharacter?.let { ch ->
            FolderPickerSheet(
                folders = home?.folders.orEmpty(),
                selectedId = ch.folderId,
                onSelect = { folderId ->
                    movingCharacter = null
                    scope.launch { container.library.moveCharacter(ch.id, folderId) }
                },
                onCreate = { name ->
                    movingCharacter = null
                    val id = newId()
                    scope.launch {
                        container.library.saveFolder(id, name)
                        container.library.moveCharacter(ch.id, id)
                    }
                },
                onClose = { movingCharacter = null },
            )
        }
        renamingFolder?.let { (id, draft) ->
            BackHandler { renamingFolder = null }
            Box(Modifier.fillMaxSize().imePadding()) {
                NamePopup(
                    title = "Rename Folder",
                    placeholder = "Folder name...",
                    draft = draft,
                    onDraft = { renamingFolder = id to it },
                    onCancel = { renamingFolder = null },
                    onSave = {
                        if (draft.isNotBlank()) {
                            renamingFolder = null
                            scope.launch { container.library.saveFolder(id, draft.trim()) }
                        }
                    },
                )
            }
        }
        SysStatsOverlay(showSysStats) { container.closeSysStats() }
    }
}
