package com.bucket.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        CharacterEntity::class, FolderEntity::class, GroupChatEntity::class, GroupChatMemberEntity::class,
        ChatSessionEntity::class, ChatMessageEntity::class, QuickCharacterEntity::class,
        LorebookEntity::class, LorebookEntryEntity::class, WorldBookEntity::class, WorldEntryEntity::class,
        MemoryEntity::class, KvEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class BucketDatabase : RoomDatabase() {
    abstract fun homeDao(): HomeDao
    abstract fun kvDao(): KvDao
    abstract fun chatDao(): ChatDao
    abstract fun libraryDao(): LibraryDao
    abstract fun transferDao(): TransferDao
    abstract fun worldDao(): WorldDao

    companion object {
        /** Separate from the 1.x `files/bucket`, which stays untouched. */
        const val NAME = "bucket-next.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `world_books` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `world_entries` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`world_book_id` TEXT NOT NULL, `entry_index` INTEGER NOT NULL, `data` TEXT NOT NULL, " +
                        "FOREIGN KEY(`world_book_id`) REFERENCES `world_books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_world_entries_world_book_id` ON `world_entries` (`world_book_id`)")
                db.execSQL("ALTER TABLE `characters` ADD COLUMN `world_book_ids` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun open(context: Context): BucketDatabase =
            Room.databaseBuilder(context, BucketDatabase::class.java, NAME).addMigrations(MIGRATION_1_2).build()
    }
}
