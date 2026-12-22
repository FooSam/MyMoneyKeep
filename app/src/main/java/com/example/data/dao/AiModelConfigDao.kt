package com.example.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.model.AiModelConfigEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AiModelConfigDao {
    @Query("SELECT * FROM ai_model_config ORDER BY priority ASC, modelId DESC")
    fun observeAll(): Flow<List<AiModelConfigEntity>>

    @Query("SELECT * FROM ai_model_config ORDER BY priority ASC, modelId DESC")
    suspend fun getAll(): List<AiModelConfigEntity>

    @Query("SELECT * FROM ai_model_config WHERE modelId = :modelId LIMIT 1")
    suspend fun getById(modelId: String): AiModelConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(models: List<AiModelConfigEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: AiModelConfigEntity)

    @Query("UPDATE ai_model_config SET status = :status, cooldownUntil = :cooldownUntil, lastCheckedAt = :checkedAt WHERE modelId = :modelId")
    suspend fun updateStatus(modelId: String, status: String, cooldownUntil: Long, checkedAt: Long)

    @Query("UPDATE ai_model_config SET supportsThinkingLevel = :supportsThinkingLevel, supportsTemperature = :supportsTemperature WHERE modelId = :modelId")
    suspend fun updateCapabilities(modelId: String, supportsThinkingLevel: Boolean, supportsTemperature: Boolean)

    @Query("SELECT COUNT(*) FROM ai_model_config")
    suspend fun getCount(): Int
}
