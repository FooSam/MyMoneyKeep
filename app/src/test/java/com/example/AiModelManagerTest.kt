package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.db.AppDatabase
import com.example.data.model.AiModelStatus
import com.example.data.network.AiExecutionMode
import com.example.data.network.AiModelManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AiModelManagerTest {

    @Test
    fun testParseModelsFromJsonFiltersAndSorts() {
        val sampleJson = """
            {
              "models": [
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "displayName": "Gemini 3.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-4-neon",
                  "displayName": "Gemini 4 Neon",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.8-flash",
                  "displayName": "Gemini 3.8 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.8-tts",
                  "displayName": "Gemini 3.8 TTS",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val models = AiModelManager.parseModelsFromJson(sampleJson, nowMs = 123456L)
        val ids = models.map { it.modelId }

        assertEquals(3, ids.size)
        assertFalse(ids.contains("gemini-2.5-flash"))
        assertFalse(ids.contains("text-embedding-004"))
        assertFalse(ids.contains("gemini-3.8-tts"))
        // 4.0 neon 與 3.8 flash 應排在 3.5 flash-lite 之前
        assertEquals("gemini-4-neon", ids[0])
        assertEquals("gemini-3.8-flash", ids[1])
        assertEquals("gemini-3.5-flash-lite", ids[2])
    }

    @Test
    fun testRoomSeedingSelfHealingAndManualSelection(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = context.getSharedPreferences("test_ai_models_${System.nanoTime()}", Context.MODE_PRIVATE)
        val manager = AiModelManager(db.aiModelConfigDao(), prefs)

        // 1. 自動播種
        val initial = manager.getOrderedCandidateModels(nowMs = 1000L)
        assertEquals("gemini-3.8-flash", initial.first().modelId)
        assertTrue(initial.any { it.modelId == "gemini-3.5-flash-lite" })
        assertTrue(initial.any { it.modelId == "gemini-4-neon" })

        // 2. 標記 404 DEPRECATED 後應被排除
        manager.markDeprecated("gemini-3.8-flash", nowMs = 2000L)
        val afterDeprecate = manager.getOrderedCandidateModels(nowMs = 2000L)
        assertFalse(afterDeprecate.any { it.modelId == "gemini-3.8-flash" })
        assertEquals("gemini-4-neon", afterDeprecate.first().modelId)

        // 3. 標記 429 COOLDOWN 後應移至隊尾
        manager.markCooldown("gemini-4-neon", durationMs = 60_000L, nowMs = 2000L)
        val duringCooldown = manager.getOrderedCandidateModels(nowMs = 10_000L)
        assertEquals("gemini-3.5-flash", duringCooldown.first().modelId)
        assertEquals("gemini-4-neon", duringCooldown.last().modelId)

        // 冷卻時間過後自動恢復順位
        val afterCooldown = manager.getOrderedCandidateModels(nowMs = 70_000L)
        assertEquals("gemini-4-neon", afterCooldown.first().modelId)

        // 4. 參數不支援旗標持久化
        manager.markParameterUnsupported("gemini-3.5-flash", thinkingUnsupported = true, temperatureUnsupported = true)
        val updated = db.aiModelConfigDao().getById("gemini-3.5-flash")
        assertNotNull(updated)
        assertFalse(updated!!.supportsThinkingLevel)
        assertFalse(updated.supportsTemperature)

        // 5. 手動指定模型應置頂
        manager.setManualModelId("gemini-3.5-flash-lite")
        val pinned = manager.getOrderedCandidateModels(nowMs = 70_000L)
        assertEquals("gemini-3.5-flash-lite", pinned.first().modelId)

        // 6. AI 執行模式預設與持久化切換
        assertEquals(AiExecutionMode.AUTO, manager.getExecutionMode())
        manager.setExecutionMode(AiExecutionMode.PREFER_NANO)
        assertEquals(AiExecutionMode.PREFER_NANO, manager.getExecutionMode())
        manager.setExecutionMode(AiExecutionMode.OFFLINE_ONLY)
        assertEquals(AiExecutionMode.OFFLINE_ONLY, manager.getExecutionMode())

        db.close()
    }

    @Test
    fun testDatabaseMigration1To2PreservesTransactions(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_${System.nanoTime()}.db"

        // 建立 v1 資料庫並寫入一筆既有交易
        val helperConfig = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `transactions` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `itemNo` INTEGER NOT NULL,
                            `date` TEXT NOT NULL,
                            `title` TEXT NOT NULL,
                            `category` TEXT NOT NULL,
                            `income` REAL,
                            `expense` REAL,
                            `subtotal` REAL NOT NULL,
                            `timestamp` INTEGER NOT NULL,
                            `isSynced` INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `transactions` (`itemNo`, `date`, `title`, `category`, `income`, `expense`, `subtotal`, `timestamp`, `isSynced`)
                        VALUES (1, '2026/12/22', '機車加油', 'C', NULL, 125.0, -125.0, 1700000000000, 0)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val v1Helper = FrameworkSQLiteOpenHelperFactory().create(helperConfig)
        v1Helper.writableDatabase.close()

        // 以 Room v2 + MIGRATION_1_2 開啟
        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        // 驗證既有交易資料 100% 保留
        assertEquals(1, migratedDb.transactionDao().getCount())
        val tx = migratedDb.transactionDao().getTransactionById(1L)
        assertNotNull(tx)
        assertEquals("機車加油", tx!!.title)
        assertEquals(125.0, tx.expense ?: 0.0, 0.001)

        // 驗證新表 ai_model_config 可正常寫入與查詢
        migratedDb.aiModelConfigDao().upsertAll(AiModelManager.DEFAULT_SEED_MODELS)
        val savedModels = migratedDb.aiModelConfigDao().getAll()
        assertEquals(AiModelManager.DEFAULT_SEED_MODELS.size, savedModels.size)
        assertEquals(AiModelStatus.ACTIVE, savedModels.first().status)

        migratedDb.close()
        context.deleteDatabase(dbName)
    }
}
