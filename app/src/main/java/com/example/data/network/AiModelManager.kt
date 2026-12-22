package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import com.example.data.dao.AiModelConfigDao
import com.example.data.model.AiModelConfigEntity
import com.example.data.model.AiModelStatus
import com.example.util.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AiExecutionMode(val code: String) {
    AUTO("AUTO"),
    PREFER_NANO("PREFER_NANO"),
    OFFLINE_ONLY("OFFLINE_ONLY");

    companion object {
        fun fromCode(code: String?): AiExecutionMode {
            return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: AUTO
        }
    }
}

data class AiModelSyncResult(
    val success: Boolean,
    val syncedCount: Int,
    val activeModelId: String?,
    val message: String
)

/**
 * 本機 AI 模型動態管理器：
 * 1. 內建預設種子清單並儲存於 Room `ai_model_config`。
 * 2. 連網後自動透過官方 `GET /v1beta/models` 同步最新可用文字模型（24 小時節流或手動強制刷新）。
 * 3. 支援執行期自我修復：404 標記 DEPRECATED、429/503 短暫冷卻、400 參數降級記憶。
 */
class AiModelManager(
    private val dao: AiModelConfigDao,
    private val prefs: SharedPreferences,
    private val httpClient: OkHttpClient = NetworkClient.withTimeouts(connectSec = 12, readSec = 15)
) {

    constructor(context: Context, dao: AiModelConfigDao) : this(
        dao = dao,
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    companion object {
        const val PREFS_NAME = "mymoneykeep_ai_models"
        const val KEY_LAST_SYNC_MS = "last_model_sync_ms"
        const val KEY_MANUAL_MODEL_ID = "manual_model_id"
        const val KEY_LAST_ACTIVE_MODEL = "last_active_model"
        const val KEY_EXECUTION_MODE = "ai_execution_mode"
        const val AUTO_MODEL_VALUE = "AUTO"
        const val SYNC_INTERVAL_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_COOLDOWN_MS = 10L * 60L * 1000L

        val DEFAULT_SEED_MODELS: List<AiModelConfigEntity> = listOf(
            AiModelConfigEntity(
                modelId = "gemini-3.8-flash",
                displayName = "Gemini 3.8 Flash",
                priority = 10
            ),
            AiModelConfigEntity(
                modelId = "gemini-4-neon",
                displayName = "Gemini 4 Neon",
                priority = 15
            ),
            AiModelConfigEntity(
                modelId = "gemini-3.5-flash",
                displayName = "Gemini 3.5 Flash",
                priority = 20
            ),
            AiModelConfigEntity(
                modelId = "gemini-3.5-flash-lite",
                displayName = "Gemini 3.5 Flash-Lite",
                priority = 25
            ),
            AiModelConfigEntity(
                modelId = "gemini-4-carbon",
                displayName = "Gemini 4 Carbon",
                priority = 30
            ),
            AiModelConfigEntity(
                modelId = "gemini-3.1-flash",
                displayName = "Gemini 3.1 Flash",
                priority = 40
            ),
            AiModelConfigEntity(
                modelId = "gemini-3.0-flash",
                displayName = "Gemini 3.0 Flash",
                priority = 50
            )
        )

        val DEFAULT_SEED_MODEL_IDS: List<String> = DEFAULT_SEED_MODELS.map { it.modelId }

        private val EXCLUDED_KEYWORDS = listOf(
            "embedding", "imagen", "veo", "tts", "audio", "robotics",
            "aqa", "gemma", "vision-only", "live", "native-audio", "image-generation"
        )

        /**
         * 解析官方 `GET /v1beta/models` 回傳 JSON，篩選適合記帳/對話的 Gemini 文字模型並計算優先序。
         */
        fun parseModelsFromJson(jsonStr: String, nowMs: Long = System.currentTimeMillis()): List<AiModelConfigEntity> {
            val root = JSONObject(jsonStr)
            val modelsArr = root.optJSONArray("models") ?: return emptyList()
            val parsed = mutableListOf<AiModelConfigEntity>()

            for (i in 0 until modelsArr.length()) {
                val item = modelsArr.optJSONObject(i) ?: continue
                val rawName = item.optString("name", "").trim()
                val modelId = rawName.removePrefix("models/").trim()
                if (!isEligibleGeminiTextModel(modelId)) continue

                val methods = item.optJSONArray("supportedGenerationMethods")
                var supportsGenerate = false
                if (methods != null) {
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "generateContent") {
                            supportsGenerate = true
                            break
                        }
                    }
                }
                if (!supportsGenerate) continue

                val displayName = item.optString("displayName", "").ifBlank { formatDisplayName(modelId) }
                parsed.add(
                    AiModelConfigEntity(
                        modelId = modelId,
                        displayName = displayName,
                        priority = computePriority(modelId),
                        supportsThinkingLevel = true,
                        supportsTemperature = true,
                        status = AiModelStatus.ACTIVE,
                        cooldownUntil = 0L,
                        lastCheckedAt = nowMs
                    )
                )
            }

            return parsed.sortedWith(compareBy<AiModelConfigEntity> { it.priority }.thenByDescending { it.modelId })
        }

        fun isEligibleGeminiTextModel(modelId: String): Boolean {
            val lower = modelId.lowercase(Locale.ROOT)
            if (!lower.startsWith("gemini-")) return false
            // 排除已退役的 1.0 / 1.5 / 2.0 / 2.5 舊世代
            if (lower.startsWith("gemini-1.") || lower.startsWith("gemini-2.") || lower.startsWith("gemini-pro")) {
                return false
            }
            if (EXCLUDED_KEYWORDS.any { lower.contains(it) }) return false
            return true
        }

        /**
         * 優先序評分（數值越小越優先）：
         * 1. 優先選擇最新世代（4.x / 3.8+）的快速型模型（flash / neon / lite）
         * 2. 穩定版優先於 exp / preview
         */
        fun computePriority(modelId: String): Int {
            val lower = modelId.lowercase(Locale.ROOT)
            val verMatch = Regex("gemini-(\\d+)(?:\\.(\\d+))?").find(lower)
            val major = verMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 3
            val minor = verMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0

            // 版本越新分數越低（例如 4.0 -> 600, 3.8 -> 620, 3.5 -> 650）
            var score = 1000 - (major * 100 + minor * 10)

            // 記帳追求極速與低成本，優先 flash / neon，其次 lite / carbon / pro
            score += when {
                lower.contains("flash") && !lower.contains("lite") -> 0
                lower.contains("neon") -> 5
                lower.contains("flash-lite") || lower.contains("lite") -> 12
                lower.contains("carbon") -> 18
                lower.contains("pro") -> 25
                else -> 35
            }

            if (lower.contains("preview") || lower.contains("exp")) {
                score += 15
            }

            return score.coerceAtLeast(1)
        }

        private fun formatDisplayName(modelId: String): String {
            return modelId.split("-")
                .joinToString(" ") { part ->
                    part.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                }
        }
    }

    fun observeModels(): Flow<List<AiModelConfigEntity>> = dao.observeAll()

    fun getManualModelId(): String {
        return prefs.getString(KEY_MANUAL_MODEL_ID, AUTO_MODEL_VALUE) ?: AUTO_MODEL_VALUE
    }

    fun setManualModelId(modelId: String) {
        val clean = modelId.trim().ifBlank { AUTO_MODEL_VALUE }
        prefs.edit().putString(KEY_MANUAL_MODEL_ID, clean).apply()
    }

    fun getExecutionMode(): AiExecutionMode {
        return AiExecutionMode.fromCode(prefs.getString(KEY_EXECUTION_MODE, AiExecutionMode.AUTO.code))
    }

    fun setExecutionMode(mode: AiExecutionMode) {
        prefs.edit().putString(KEY_EXECUTION_MODE, mode.code).apply()
    }

    fun getLastActiveModel(): String {
        return prefs.getString(KEY_LAST_ACTIVE_MODEL, DEFAULT_SEED_MODEL_IDS.first())
            ?: DEFAULT_SEED_MODEL_IDS.first()
    }

    fun recordLastActiveModel(modelId: String) {
        prefs.edit().putString(KEY_LAST_ACTIVE_MODEL, modelId).apply()
    }

    fun getLastSyncTimeMs(): Long = prefs.getLong(KEY_LAST_SYNC_MS, 0L)

    fun getLastSyncTimeFormatted(): String {
        val ts = getLastSyncTimeMs()
        if (ts <= 0L) return ""
        return SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(ts))
    }

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        if (dao.getCount() == 0) {
            dao.upsertAll(DEFAULT_SEED_MODELS)
        }
    }

    /**
     * 取得當前排序後的候選模型清單：
     * - 若使用者手動指定模型，將該模型置頂（仍保留其餘模型作為備援）
     * - 自動過濾 DEPRECATED
     * - 冷卻中的模型移至隊尾（避免卡頓，但仍保留最後兜底）
     */
    suspend fun getOrderedCandidateModels(nowMs: Long = System.currentTimeMillis()): List<AiModelConfigEntity> =
        withContext(Dispatchers.IO) {
            ensureSeeded()
            val all = dao.getAll().ifEmpty { DEFAULT_SEED_MODELS }
            val manualId = getManualModelId()

            val active = mutableListOf<AiModelConfigEntity>()
            val cooling = mutableListOf<AiModelConfigEntity>()

            for (m in all) {
                when (m.status) {
                    AiModelStatus.DEPRECATED -> continue
                    AiModelStatus.COOLDOWN -> {
                        if (m.cooldownUntil > nowMs) cooling.add(m) else active.add(m)
                    }
                    else -> active.add(m)
                }
            }

            val ordered = (active + cooling).ifEmpty { DEFAULT_SEED_MODELS }.toMutableList()
            if (manualId != AUTO_MODEL_VALUE) {
                val idx = ordered.indexOfFirst { it.modelId == manualId }
                if (idx > 0) {
                    val pinned = ordered.removeAt(idx)
                    ordered.add(0, pinned)
                } else if (idx == -1) {
                    ordered.add(
                        0,
                        AiModelConfigEntity(
                            modelId = manualId,
                            displayName = formatDisplayName(manualId),
                            priority = 1
                        )
                    )
                }
            }
            ordered
        }

    suspend fun markDeprecated(modelId: String, nowMs: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            dao.updateStatus(modelId, AiModelStatus.DEPRECATED, 0L, nowMs)
        }

    suspend fun markCooldown(
        modelId: String,
        durationMs: Long = DEFAULT_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        dao.updateStatus(modelId, AiModelStatus.COOLDOWN, nowMs + durationMs, nowMs)
    }

    suspend fun markParameterUnsupported(
        modelId: String,
        thinkingUnsupported: Boolean = false,
        temperatureUnsupported: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val existing = dao.getById(modelId) ?: return@withContext
        dao.updateCapabilities(
            modelId = modelId,
            supportsThinkingLevel = if (thinkingUnsupported) false else existing.supportsThinkingLevel,
            supportsTemperature = if (temperatureUnsupported) false else existing.supportsTemperature
        )
    }

    /**
     * 連網向 Gemini 官方 `/v1beta/models` 同步最新模型清單並儲存至本機 DB。
     */
    suspend fun syncModelsIfNeeded(
        apiKey: String,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): AiModelSyncResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            ensureSeeded()
            return@withContext AiModelSyncResult(
                success = false,
                syncedCount = 0,
                activeModelId = getLastActiveModel(),
                message = "未填入 Gemini API Key"
            )
        }

        val lastSync = getLastSyncTimeMs()
        if (!force && lastSync > 0L && (nowMs - lastSync) < SYNC_INTERVAL_MS) {
            ensureSeeded()
            return@withContext AiModelSyncResult(
                success = true,
                syncedCount = dao.getCount(),
                activeModelId = getLastActiveModel(),
                message = "使用本機快取模型清單"
            )
        }

        try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$cleanKey&pageSize=100"
            val request = Request.Builder().url(url).get().build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errMsg = when (response.code) {
                        400, 401, 403 -> "API Key 無效或無存取權限 (HTTP ${response.code})"
                        else -> "連線失敗 (HTTP ${response.code})"
                    }
                    return@withContext AiModelSyncResult(
                        success = false,
                        syncedCount = 0,
                        activeModelId = null,
                        message = errMsg
                    )
                }

                val fetched = parseModelsFromJson(body, nowMs)
                if (fetched.isEmpty()) {
                    ensureSeeded()
                    return@withContext AiModelSyncResult(
                        success = true,
                        syncedCount = dao.getCount(),
                        activeModelId = getLastActiveModel(),
                        message = "連線成功，維持本機預設模型清單"
                    )
                }

                // 保留先前已偵測到的參數相容旗標
                val existingMap = dao.getAll().associateBy { it.modelId }
                val merged = fetched.map { m ->
                    val prev = existingMap[m.modelId]
                    if (prev != null) {
                        m.copy(
                            supportsThinkingLevel = prev.supportsThinkingLevel,
                            supportsTemperature = prev.supportsTemperature
                        )
                    } else {
                        m
                    }
                }

                dao.upsertAll(merged)
                prefs.edit().putLong(KEY_LAST_SYNC_MS, nowMs).apply()
                val topModel = merged.first().modelId
                recordLastActiveModel(topModel)

                AiModelSyncResult(
                    success = true,
                    syncedCount = merged.size,
                    activeModelId = topModel,
                    message = "已同步 ${merged.size} 個最新 Gemini 模型（推薦：$topModel）"
                )
            }
        } catch (e: Exception) {
            ensureSeeded()
            AiModelSyncResult(
                success = false,
                syncedCount = 0,
                activeModelId = null,
                message = "同步失敗：${e.localizedMessage ?: e.javaClass.simpleName}"
            )
        }
    }
}
