package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.dao.AiModelConfigDao
import com.example.data.dao.TransactionDao
import com.example.data.model.AiModelConfigEntity
import com.example.data.model.TransactionEntity

@Database(
    entities = [TransactionEntity::class, AiModelConfigEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun aiModelConfigDao(): AiModelConfigDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ai_model_config` (
                        `modelId` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `priority` INTEGER NOT NULL,
                        `supportsThinkingLevel` INTEGER NOT NULL,
                        `supportsTemperature` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `cooldownUntil` INTEGER NOT NULL,
                        `lastCheckedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`modelId`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "mymoneykeep.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
