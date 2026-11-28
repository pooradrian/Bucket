package com.bucket.data.home

data class HomeCharacter(
    val id: String,
    val name: String,
    val description: String,
    val icon: String,
    val folderId: String,
)

data class HomeGroup(val id: String, val name: String, val description: String, val memberIds: List<String>)

data class HomeFolder(val id: String, val name: String)

data class HomeData(
    val characters: List<HomeCharacter>,
    val groups: List<HomeGroup>,
    val folders: List<HomeFolder>,
    val welcomeDismissed: Boolean,
)

sealed interface MenuItem {
    val key: String

    data class Folder(val folder: HomeFolder, val characterCount: Int, val expanded: Boolean) : MenuItem {
        override val key get() = "folder:${folder.id}"
    }

    data class Character(val character: HomeCharacter, val nested: Boolean = false) : MenuItem {
        override val key get() = character.id
    }

    data class Group(val group: HomeGroup) : MenuItem {
        override val key get() = group.id
    }
}

const val WELCOME_ID = "__welcome__"

val WELCOME_CHARACTER = HomeCharacter(
    id = WELCOME_ID,
    name = "Welcome to Bucket!",
    description = "Click on me for a quick guide!",
    icon = "",
    folderId = "",
)

fun buildMenuItems(data: HomeData, query: String, expandedFolders: Set<String>): List<MenuItem> {
    val items = mutableListOf<MenuItem>()
    val q = query.trim().lowercase()
    if (q.isNotEmpty()) {
        data.characters.filter { it.name.lowercase().contains(q) || it.description.lowercase().contains(q) }
            .mapTo(items) { MenuItem.Character(it) }
        data.groups.filter { it.name.lowercase().contains(q) || it.description.lowercase().contains(q) }
            .mapTo(items) { MenuItem.Group(it) }
        return items
    }
    if (!data.welcomeDismissed && data.characters.isEmpty()) items += MenuItem.Character(WELCOME_CHARACTER)
    val folderIds = data.folders.mapTo(HashSet()) { it.id }
    for (folder in data.folders) {
        val members = data.characters.filter { it.folderId == folder.id }
        val expanded = folder.id in expandedFolders
        items += MenuItem.Folder(folder, members.size, expanded)
        if (expanded) members.mapTo(items) { MenuItem.Character(it, nested = true) }
    }
    data.characters.filter { it.folderId.isEmpty() || it.folderId !in folderIds }.mapTo(items) { MenuItem.Character(it) }
    data.groups.mapTo(items) { MenuItem.Group(it) }
    return items
}
