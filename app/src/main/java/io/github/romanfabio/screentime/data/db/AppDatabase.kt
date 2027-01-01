package io.github.romanfabio.screentime.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AppSessionEntity::class,
        DeviceIntervalEntity::class,
        UnlockEventEntity::class,
        NotificationEventEntity::class,
        HourlyAppUsageEntity::class,
        DailyDeviceEntity::class,
        AppInfoEntity::class,
        DailyAppOverrideEntity::class,
        ExcludedAppEntity::class,
        SyncStateEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun usageDao(): UsageDao

    companion object {
        /** `app_info` is only a cache of PackageManager data: add the column and let it be re-resolved. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_info ADD COLUMN hasLauncherIcon INTEGER NOT NULL DEFAULT 1")
                db.execSQL("DELETE FROM app_info")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS daily_app_override (" +
                        "packageName TEXT NOT NULL, date TEXT NOT NULL, foregroundMs INTEGER NOT NULL, " +
                        "PRIMARY KEY(packageName, date))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS excluded_app (" +
                        "packageName TEXT NOT NULL, PRIMARY KEY(packageName))",
                )
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "screentime.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
