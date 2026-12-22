package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

object AiModelStatus {
    const val ACTIVE = "ACTIVE"
    const val DEPRECATED = "DEPRECATED"
    const val COOLDOWN = "COOLDOWN"
}

/**
 * 本機快取的 Gemini AI 模型設定表，支援連網自動更新與執行期自我修復。
 */
@Entity(tableName = "ai_model_config")
data class AiModelConfigEntity(
    @PrimaryKey
    val modelId: String,
    val displayName: String,
    val priority: Int,
    val supportsThinkingLevel: Boolean = true,
    val supportsTemperature: Boolean = true,
    val status: String = AiModelStatus.ACTIVE,
    val cooldownUntil: Long = 0L,
    val lastCheckedAt: Long = 0L
)
