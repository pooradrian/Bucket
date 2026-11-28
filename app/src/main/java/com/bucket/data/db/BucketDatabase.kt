package com.bucket.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        CharacterEntity::class, FolderEntity::class, GroupChatEntity::class, GroupChatMemberEntity::class,
        ChatSessionEntity::class, ChatMessageEntity::class, QuickCharacterEntity::class,
        LorebookEntity::class, LorebookEntryEntity::class, MemoryEntity::class, KvEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class BucketDatabase : RoomDatabase() {
    abstract fun homeDao(): HomeDao
    abstract fun kvDao(): KvDao
    abstract fun chatDao(): ChatDao
    abstract fun libraryDao(): LibraryDao
    abstract fun transferDao(): TransferDao

    companion object {
        /** Separate from the 1.x `files/bucket`, which stays untouched. */
        const val NAME = "bucket-next.db"

        fun open(context: Context): BucketDatabase =
            Room.databaseBuilder(context, BucketDatabase::class.java, NAME).build()
    }
}
