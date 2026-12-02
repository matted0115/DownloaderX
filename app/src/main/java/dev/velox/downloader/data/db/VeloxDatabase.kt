package dev.velox.downloader.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.velox.downloader.data.model.BrowserHistoryEntity
import dev.velox.downloader.data.model.DownloadCategory
import dev.velox.downloader.data.model.DownloadSegmentEntity
import dev.velox.downloader.data.model.DownloadStatus
import dev.velox.downloader.data.model.DownloadTaskEntity
import dev.velox.downloader.data.model.SegmentState

class VeloxTypeConverters {
    @TypeConverter
    fun fromStatus(value: DownloadStatus): String = value.name

    @TypeConverter
    fun toStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.PAUSED)

    @TypeConverter
    fun fromCategory(value: DownloadCategory): String = value.name

    @TypeConverter
    fun toCategory(value: String): DownloadCategory =
        runCatching { DownloadCategory.valueOf(value) }.getOrDefault(DownloadCategory.OTHER)

    @TypeConverter
    fun fromSegmentState(value: SegmentState): String = value.name

    @TypeConverter
    fun toSegmentState(value: String): SegmentState =
        runCatching { SegmentState.valueOf(value) }.getOrDefault(SegmentState.PENDING)
}

@Database(
    entities = [DownloadTaskEntity::class, DownloadSegmentEntity::class, BrowserHistoryEntity::class],
    version = 4,
    exportSchema = false
)
@TypeConverters(VeloxTypeConverters::class)
abstract class VeloxDatabase : RoomDatabase() {
    abstract fun veloxDao(): VeloxDao

    companion object {
        @Volatile
        private var instance: VeloxDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN cookieHeader TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN isHlsStream INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN isDashStream INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN streamConfigJson TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `browser_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `url` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `host` TEXT NOT NULL,
                        `visitedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_browser_history_visitedAt` ON `browser_history` (`visitedAt`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_browser_history_url` ON `browser_history` (`url`)")
            }
        }

        fun getInstance(context: Context): VeloxDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    VeloxDatabase::class.java,
                    "velox_engine.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
