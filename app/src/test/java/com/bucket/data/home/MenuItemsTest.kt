package com.bucket.data.home

import org.junit.Assert.assertEquals
import org.junit.Test

class MenuItemsTest {
    private fun ch(id: String, name: String, desc: String = "", folder: String = "") = HomeCharacter(id, name, desc, "", folder)

    private val data = HomeData(
        characters = listOf(ch("a", "Alice", "a detective", "f1"), ch("b", "Bob"), ch("c", "Cara", folder = "gone")),
        groups = listOf(HomeGroup("g", "Crew", "the gang", listOf("a", "b"))),
        folders = listOf(HomeFolder("f1", "Mysteries")),
        welcomeDismissed = false,
    )

    private fun keys(items: List<MenuItem>) = items.map { it.key }

    @Test fun foldersFirstThenLooseCharactersThenGroups() {
        // Cara's folder no longer exists, so she is listed at top level (RN behavior).
        assertEquals(listOf("folder:f1", "b", "c", "g"), keys(buildMenuItems(data, "", emptySet())))
    }

    @Test fun expandedFolderNestsItsCharacters() {
        val items = buildMenuItems(data, "", setOf("f1"))
        assertEquals(listOf("folder:f1", "a", "b", "c", "g"), keys(items))
        assertEquals(true, (items[1] as MenuItem.Character).nested)
        assertEquals(1, (items[0] as MenuItem.Folder).characterCount)
    }

    @Test fun searchIsFlatAndMatchesDescriptions() {
        assertEquals(listOf("a"), keys(buildMenuItems(data, "DETECT", emptySet())))
        assertEquals(listOf("g"), keys(buildMenuItems(data, "gang", emptySet())))
        assertEquals(emptyList<String>(), keys(buildMenuItems(data, "zzz", emptySet())))
    }

    @Test fun welcomeCardOnlyWhenNoCharactersAndNotDismissed() {
        val empty = data.copy(characters = emptyList())
        assertEquals(WELCOME_ID, buildMenuItems(empty, "", emptySet()).first().key)
        assertEquals("folder:f1", buildMenuItems(empty.copy(welcomeDismissed = true), "", emptySet()).first().key)
        assertEquals("folder:f1", buildMenuItems(data, "", emptySet()).first().key)
    }
}
