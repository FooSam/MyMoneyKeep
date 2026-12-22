package com.example.data.network

import android.os.Build
import android.util.Log
import com.example.data.model.CategoryType
import com.example.ui.viewmodel.AppLanguage
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

enum class NanoFeatureStatus {
    AVAILABLE,
    DOWNLOADABLE,
    DOWNLOADING,
    UNAVAILABLE
}

/**
 * Android AICore / ML Kit GenAI Prompt API 地端 Gemini Nano 適配器。
 * 具備 API 26+ 執行期版本防護與 Robolectric 測試環境隔離，確保低版本 Android 與測試環境絕不崩潰。
 */
class GeminiNanoProvider {

    companion object {
        private const val TAG = "GeminiNanoProvider"
    }

    private fun isSupportedRuntime(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (Build.FINGERPRINT.contains("robolectric", ignoreCase = true)) return false
        return true
    }

    suspend fun checkStatus(): NanoFeatureStatus = withContext(Dispatchers.IO) {
        if (!isSupportedRuntime()) return@withContext NanoFeatureStatus.UNAVAILABLE
        try {
            val client = Generation.getClient()
            when (client.checkStatus()) {
                FeatureStatus.AVAILABLE -> NanoFeatureStatus.AVAILABLE
                FeatureStatus.DOWNLOADABLE -> NanoFeatureStatus.DOWNLOADABLE
                FeatureStatus.DOWNLOADING -> NanoFeatureStatus.DOWNLOADING
                else -> NanoFeatureStatus.UNAVAILABLE
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Gemini Nano status check unavailable: ${t.message}")
            NanoFeatureStatus.UNAVAILABLE
        }
    }

    suspend fun downloadModel(onProgress: (String) -> Unit = {}): Boolean = withContext(Dispatchers.IO) {
        if (!isSupportedRuntime()) return@withContext false
        try {
            val client = Generation.getClient()
            var completed = false
            client.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadStarted -> onProgress("開始下載地端 Gemini Nano 模型...")
                    is DownloadStatus.DownloadProgress -> onProgress("下載中：已接收 ${status.totalBytesDownloaded / (1024 * 1024)} MB")
                    is DownloadStatus.DownloadCompleted -> {
                        onProgress("地端 Gemini Nano 模型下載完成")
                        completed = true
                    }
                    is DownloadStatus.DownloadFailed -> {
                        onProgress("下載失敗：${status.e.localizedMessage ?: "請稍後再試"}")
                    }
                }
            }
            completed
        } catch (t: Throwable) {
            Log.w(TAG, "Gemini Nano download failed: ${t.message}")
            onProgress("裝置不支援或下載中斷：${t.localizedMessage ?: t.javaClass.simpleName}")
            false
        }
    }

    suspend fun parseTransaction(inputText: String, language: AppLanguage): ParsedTransaction? =
        withContext(Dispatchers.IO) {
            if (!isSupportedRuntime()) return@withContext null
            try {
                val client = Generation.getClient()
                if (client.checkStatus() != FeatureStatus.AVAILABLE) return@withContext null

                val cal = Calendar.getInstance()
                val todayStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                val prompt = """
                    你是記帳解析器。今天是 $todayStr。
                    將以下記帳輸入轉為純 JSON（不要輸出其他文字），欄位：date (YYYY/M/D), title, category (A收入/B固定支出/C一般支出/D特別支出), income (數字或null), expense (數字或null), isUpdate (true/false)。
                    請完整保留具體品項名稱（例如「機車加油」不可簡化為「加油」）。
                    輸入：$inputText
                """.trimIndent()

                val request = generateContentRequest(TextPart(prompt)) {
                    temperature = 0.1f
                    maxOutputTokens = 256
                }
                val response = client.generateContent(request)
                val rawText = response.candidates.firstOrNull()?.text?.trim().orEmpty()
                if (rawText.isBlank()) return@withContext null

                val cleanJson = GeminiBookkeepingParser.stripJsonCodeFence(rawText)
                val parsed = JSONObject(cleanJson)
                val date = parsed.optString("date", todayStr).ifBlank { todayStr }
                val title = parsed.optString("title", "").trim()
                val income = if (parsed.has("income") && !parsed.isNull("income")) parsed.optDouble("income").takeIf { it > 0 } else null
                val expense = if (parsed.has("expense") && !parsed.isNull("expense")) parsed.optDouble("expense").takeIf { it > 0 } else null
                val isUpdate = parsed.optBoolean("isUpdate", false)
                val hasAmount = (income != null && income > 0) || (expense != null && expense > 0)

                if (!hasAmount || (title.isBlank() && !isUpdate)) return@withContext null

                val category = parsed.optString("category", "")
                    .uppercase(Locale.ROOT)
                    .ifBlank { CategoryType.inferCode(income != null, title.ifBlank { "一般支出" }) }

                val summary = if (isUpdate) {
                    "🧠 [地端 Nano] 已將【${title.ifBlank { "記帳" }}】金額修改為 ${(income ?: expense ?: 0.0).toInt()} 元。"
                } else {
                    ValidationStrings.getSuccessResponse(
                        lang = language,
                        dateStr = date,
                        title = title,
                        amount = income ?: expense ?: 0.0,
                        categoryCode = category,
                        isIncome = income != null,
                        isLocal = false
                    )
                }

                ParsedTransaction(
                    date = date,
                    title = title,
                    category = category,
                    income = income,
                    expense = expense,
                    aiResponse = summary,
                    isValid = true,
                    engineType = ParserEngineType.EDGE_NANO,
                    isUpdate = isUpdate
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Gemini Nano inference fallback: ${t.message}")
                null
            }
        }

    suspend fun askFinancialAdvisor(
        userQuestion: String,
        financialContext: String,
        language: AppLanguage
    ): String? = withContext(Dispatchers.IO) {
        if (!isSupportedRuntime()) return@withContext null
        try {
            val client = Generation.getClient()
            if (client.checkStatus() != FeatureStatus.AVAILABLE) return@withContext null

            val langInstruction = GeminiChatAgent.getResponseLanguageInstruction(language)
            val compactContext = financialContext.take(2800)
            val prompt = """
                你是 MyMoneyKeep 地端 AI 財務顧問，請一律使用 $langInstruction 簡潔回答使用者問題。
                請根據以下記帳摘要精準計算並回覆：
                $compactContext

                使用者問題：$userQuestion
            """.trimIndent()

            val request = generateContentRequest(TextPart(prompt)) {
                temperature = 0.2f
                maxOutputTokens = 512
            }
            val response = client.generateContent(request)
            response.candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            Log.w(TAG, "Gemini Nano chat fallback: ${t.message}")
            null
        }
    }
}
