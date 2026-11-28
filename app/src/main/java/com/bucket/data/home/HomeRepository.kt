package com.bucket.data.home

import android.util.Log
import com.bucket.data.crypto.FieldCrypto
import com.bucket.data.db.BucketDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

class HomeRepository(private val db: BucketDatabase, private val crypto: FieldCrypto) {
    private fun decryptOrBlank(stored: String, what: String): String = try {
        crypto.decrypt(stored)
    } catch (e: Exception) {
        Log.w("BucketHome", "Could not decrypt $what", e)
        ""
    }

    fun observe(): Flow<HomeData> {
        val dao = db.homeDao()
        return combine(
            dao.observeCharacters(),
            dao.observeGroups(),
            dao.observeGroupMembers(),
            dao.observeFolders(),
            db.kvDao().observe("welcome_dismissed"),
        ) { chars, groups, members, folders, welcome ->
            val byGroup = members.groupBy({ it.group_chat_id }, { it.character_id })
            HomeData(
                characters = chars.map {
                    HomeCharacter(it.id, it.name, decryptOrBlank(it.description, "character ${it.id}"), it.icon, it.folder_id)
                },
                groups = groups.map {
                    HomeGroup(it.id, it.name, decryptOrBlank(it.description, "group ${it.id}"), byGroup[it.id].orEmpty())
                },
                folders = folders.map { HomeFolder(it.id, it.name) },
                welcomeDismissed = welcome == "true",
            )
        }.flowOn(Dispatchers.Default)
    }
}
