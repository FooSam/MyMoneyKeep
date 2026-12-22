package com.example.data.network

import com.example.data.model.AiModelConfigEntity
import com.example.data.model.CategoryType
import com.example.data.model.CustomCategory
import com.example.data.model.TransactionEntity
import com.example.ui.viewmodel.AppLanguage
import com.example.util.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.regex.Pattern

enum class ParserEngineType(val displayName: String, val badge: String) {
    CLOUD_GEMINI("雲端 Gemini 智能引擎 (動態自動更新)", "✨ 雲端 AI"),
    EDGE_NANO("Gemini Nano 地端神經網路", "🧠 地端 Nano"),
    LOCAL_NLP("本地高階語意引擎", "⚡ 離線智能")
}

data class ParsedTransaction(
    val date: String,
    val title: String,
    val category: String,
    val income: Double?,
    val expense: Double?,
    val aiResponse: String,
    val isValid: Boolean = true,
    val warningMessage: String? = null,
    val engineType: ParserEngineType = ParserEngineType.LOCAL_NLP,
    val isUpdate: Boolean = false
)

object ValidationStrings {
    fun getNoApiKeyWarning(lang: AppLanguage): String {
        return when (lang) {
            AppLanguage.TRADITIONAL_CHINESE ->
                "⚠️ 未設定 Gemini API Key 且輸入格式不符合規則！\n如需使用 AI 自然語言自動解析，請至『雲端與設定』填入 API Key。\n非 AI 模式請依格式輸入：『[日期] 項目 金額』(例如：12/5 早餐 80 或 晚餐 120元)。"
            AppLanguage.SIMPLIFIED_CHINESE ->
                "⚠️ 未设置 Gemini API Key 且输入格式不符合规则！\n如需使用 AI 自然语言自动解析，请至『云端与设置』填入 API Key。\n非 AI 模式请依格式输入：『[日期] 项目 金额』(例如：12/5 早餐 80 或 晚餐 120元)。"
            AppLanguage.ENGLISH ->
                "⚠️ Gemini API Key is not configured and the input format is invalid!\nTo use AI natural language recognition, please enter an API Key in 'Sync & Settings'.\nFor manual mode, please use format: '[Date] Item Amount' (e.g., 12/5 Breakfast 80 or Dinner 120)."
            AppLanguage.JAPANESE ->
                "⚠️ Gemini API Keyが未設定で、入力形式が正しくありません！\nAI自然言語認識を使用するには『設定』でAPI Keyを入力してください。\n通常モードの形式：『[日付] 項目 金額』（例：12/5 朝食 80）。"
            AppLanguage.KOREAN ->
                "⚠️ Gemini API Key가 설정되지 않았으며 입력 형식이 올바르지 않습니다!\nAI 자연어 인식을 사용하려면 '설정'에서 API Key를 입력하세요.\n수동 입력 형식: '[날짜] 항목 금액' (예: 12/5 점심 80)."
        }
    }

    fun getMissingAmountWarning(lang: AppLanguage): String {
        return when (lang) {
            AppLanguage.TRADITIONAL_CHINESE ->
                "⚠️ 輸入格式錯誤：未檢測到有效金額！\n請輸入包含數字金額的內容（例如：晚餐 120元 或 2026/8/5 加油 500）。"
            AppLanguage.SIMPLIFIED_CHINESE ->
                "⚠️ 输入格式错误：未检测到有效金额！\n请输入包含数字金额的内容（例如：晚餐 120元 或 2026/8/5 加油 500）。"
            AppLanguage.ENGLISH ->
                "⚠️ Invalid format: No valid numeric amount detected!\nPlease include an amount (e.g., Dinner 120 or 2026/8/5 Gas 500)."
            AppLanguage.JAPANESE ->
                "⚠️ 入力形式エラー：有効な金額が見つかりません！\n金額を含めて入力してください（例：夕食 120円）。"
            AppLanguage.KOREAN ->
                "⚠️ 입력 형식 오류: 유효한 금액이 감지되지 않았습니다!\n금액을 포함하여 입력해주세요 (예: 저녁 12000)."
        }
    }

    fun getMissingTitleWarning(lang: AppLanguage): String {
        return when (lang) {
            AppLanguage.TRADITIONAL_CHINESE ->
                "⚠️ 輸入格式錯誤：缺少項目名稱/標題！\n請填寫記帳項目名稱（例如：早餐 80 或 洗車 300）。"
            AppLanguage.SIMPLIFIED_CHINESE ->
                "⚠️ 输入格式错误：缺少项目名称/标题！\n请填写记账项目名称（例如：早餐 80 或 洗车 300）。"
            AppLanguage.ENGLISH ->
                "⚠️ Invalid format: Item name is missing!\nPlease provide an item name (e.g., Breakfast 80 or Carwash 300)."
            AppLanguage.JAPANESE ->
                "⚠️ 入力形式エラー：項目名が見つかりません！\n項目名を入力してください（例：朝食 80）。"
            AppLanguage.KOREAN ->
                "⚠️ 입력 형식 오류: 항목명이 누락되었습니다!\n항목명을 입력해주세요 (예: 아침 8000)."
        }
    }

    fun getSuccessResponse(
        lang: AppLanguage,
        dateStr: String,
        title: String,
        amount: Double,
        categoryCode: String,
        isIncome: Boolean,
        isLocal: Boolean = true
    ): String {
        val typeLabel = if (isIncome) {
            when (lang) {
                AppLanguage.TRADITIONAL_CHINESE -> "收入"
                AppLanguage.SIMPLIFIED_CHINESE -> "收入"
                AppLanguage.ENGLISH -> "Income"
                AppLanguage.JAPANESE -> "収入"
                AppLanguage.KOREAN -> "수입"
            }
        } else {
            when (lang) {
                AppLanguage.TRADITIONAL_CHINESE -> "支出"
                AppLanguage.SIMPLIFIED_CHINESE -> "支出"
                AppLanguage.ENGLISH -> "Expense"
                AppLanguage.JAPANESE -> "支出"
                AppLanguage.KOREAN -> "지출"
            }
        }
        val amountInt = if (amount % 1.0 == 0.0) amount.toLong().toString() else amount.toString()
        val prefix = if (!isLocal) "" else if (lang == AppLanguage.TRADITIONAL_CHINESE || lang == AppLanguage.SIMPLIFIED_CHINESE) "⚡ [離線極速辨識] " else "⚡ [Offline] "

        return when (lang) {
            AppLanguage.TRADITIONAL_CHINESE -> "${prefix}已成功記錄：$dateStr $typeLabel 「$title」 $amountInt 元 (類別: $categoryCode)"
            AppLanguage.SIMPLIFIED_CHINESE -> "${prefix}已成功记录：$dateStr $typeLabel 『$title』 $amountInt 元 (类别: $categoryCode)"
            AppLanguage.ENGLISH -> "${prefix}Recorded successfully: $dateStr $typeLabel '$title' $$amountInt (Cat: $categoryCode)"
            AppLanguage.JAPANESE -> "${prefix}記録完了：$dateStr $typeLabel 「$title」 $amountInt 円 (分類: $categoryCode)"
            AppLanguage.KOREAN -> "${prefix}기록 완료: $dateStr $typeLabel '$title' $amountInt 원 (분류: $categoryCode)"
        }
    }
}

class GeminiBookkeepingParser(
    private val modelManager: AiModelManager? = null
) {

    companion object {
        val CANDIDATE_MODELS: List<String> = AiModelManager.DEFAULT_SEED_MODEL_IDS

        // 商店名稱、汽油辛烷值、套餐編號等非金額數字模式（避免干擾日期與金額提取）
        private val NOISE_NUMBER_PATTERNS = listOf(
            Regex("7[-\\s]?11", RegexOption.IGNORE_CASE),
            Regex("85[度°]?[cC]"),
            Regex("(92|95|98)(?:無鉛|汽油|加滿)"),
            Regex("\\d+號餐"),
            Regex("24小時"),
            Regex("3[cC]")
        )

        /**
         * 剝除模型回覆外層可能包覆的 Markdown code fence（例如 ```json ... ```）。
         */
        fun stripJsonCodeFence(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.startsWith("```")) {
                val firstNewline = trimmed.indexOf('\n')
                if (firstNewline != -1) {
                    trimmed = trimmed.substring(firstNewline + 1)
                }
                if (trimmed.endsWith("```")) {
                    trimmed = trimmed.removeSuffix("```")
                }
            }
            return trimmed.trim()
        }

        fun isApiKeyAuthError(httpCode: Int, responseBody: String?): Boolean {
            if (httpCode == 401 || httpCode == 403) return true
            if (httpCode == 400 && responseBody != null &&
                (responseBody.contains("API_KEY_INVALID", ignoreCase = true) ||
                    responseBody.contains("API key not valid", ignoreCase = true))
            ) {
                return true
            }
            return false
        }
    }

    private val okHttpClient = NetworkClient.withTimeouts(connectSec = 15, readSec = 15)

    // 支援可插拔的地端 Edge AI / Gemini Nano 非同步接口 (Android AICore)
    var onDeviceNanoProvider: (suspend (String, AppLanguage) -> ParsedTransaction?)? = null

    /**
     * 支援單句多筆拆解記帳（例如：「早餐60 午餐120 咖啡55」或「早餐60、晚餐150」）。
     * 若輸入為單筆（或修改意圖），回傳單一元素的 List。
     */
    suspend fun parseMultipleUserInputs(
        inputText: String,
        customApiKey: String? = null,
        language: AppLanguage = AppLanguage.TRADITIONAL_CHINESE,
        customCategories: List<CustomCategory> = emptyList(),
        historicalTransactions: List<TransactionEntity> = emptyList(),
        executionMode: AiExecutionMode = modelManager?.getExecutionMode() ?: AiExecutionMode.AUTO
    ): List<ParsedTransaction> {
        val segments = splitMultiTransactionSegments(inputText)
        if (segments.size <= 1) {
            return listOf(
                parseUserInput(
                    inputText = inputText,
                    customApiKey = customApiKey,
                    language = language,
                    customCategories = customCategories,
                    historicalTransactions = historicalTransactions,
                    executionMode = executionMode
                )
            )
        }

        val results = mutableListOf<ParsedTransaction>()
        for (seg in segments) {
            val parsed = parseUserInput(
                inputText = seg,
                customApiKey = customApiKey,
                language = language,
                customCategories = customCategories,
                historicalTransactions = historicalTransactions,
                executionMode = executionMode
            )
            if (parsed.isValid) {
                results.add(parsed)
            }
        }
        return if (results.isNotEmpty()) {
            results
        } else {
            listOf(
                parseUserInput(
                    inputText = inputText,
                    customApiKey = customApiKey,
                    language = language,
                    customCategories = customCategories,
                    historicalTransactions = historicalTransactions,
                    executionMode = executionMode
                )
            )
        }
    }

    /**
     * 智慧判斷是否包含多筆並列記帳項目（僅在每個片段都含有標題+金額且非修改句時才拆解）。
     */
    fun splitMultiTransactionSegments(input: String): List<String> {
        val trimmed = input.trim()
        if (trimmed.isBlank() || isModifyIntent(trimmed)) return listOf(trimmed)

        // 先試著用明確分隔符（頓號、逗號、分號、換行）拆解
        val explicitParts = trimmed.split(Regex("[、，,;；\\n]+")).map { it.trim() }.filter { it.isNotBlank() }
        if (explicitParts.size >= 2 && explicitParts.all { containsAmountToken(it) && containsNonNumericTitle(it) }) {
            return explicitParts
        }

        // 再檢查空白分隔的多筆模式（例如：「早餐60 午餐120 咖啡55」），避免誤拆「12/5 早餐 80」
        val spaceParts = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (spaceParts.size >= 2 && spaceParts.all { containsAmountToken(it) && containsNonNumericTitle(it) }) {
            return spaceParts
        }

        return listOf(trimmed)
    }

    private fun containsAmountToken(segment: String): Boolean {
        val converted = convertChineseNumbers(segment)
        val cleaned = maskNoiseNumbers(converted)
        return Regex("\\d+(\\.\\d+)?").containsMatchIn(cleaned)
    }

    private fun containsNonNumericTitle(segment: String): Boolean {
        val withoutDateAndNum = segment
            .replace(Regex("(\\d{4}[/\\-年])?\\d{1,2}[/\\-月]\\d{1,2}[日號]?"), "")
            .replace(Regex("\\d+(\\.\\d+)?"), "")
            .replace(Regex("[元塊錢${'$'}NT円]"), "")
            .trim()
        return withoutDateAndNum.isNotBlank()
    }

    suspend fun parseUserInput(
        inputText: String,
        customApiKey: String? = null,
        language: AppLanguage = AppLanguage.TRADITIONAL_CHINESE,
        customCategories: List<CustomCategory> = emptyList(),
        historicalTransactions: List<TransactionEntity> = emptyList(),
        executionMode: AiExecutionMode = modelManager?.getExecutionMode() ?: AiExecutionMode.AUTO
    ): ParsedTransaction = withContext(Dispatchers.IO) {
        val apiKey = customApiKey?.trim() ?: ""
        var apiErrorMessage: String? = null

        // 若選擇「優先地端 Nano」或「純離線模式」，先嘗試地端 Gemini Nano
        if (executionMode == AiExecutionMode.PREFER_NANO || executionMode == AiExecutionMode.OFFLINE_ONLY) {
            try {
                val nanoResult = onDeviceNanoProvider?.invoke(inputText, language)
                if (nanoResult != null && nanoResult.isValid) {
                    return@withContext nanoResult.copy(engineType = ParserEngineType.EDGE_NANO)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            if (executionMode == AiExecutionMode.OFFLINE_ONLY) {
                return@withContext parseLocalNlp(
                    input = inputText,
                    hasApiKey = false,
                    language = language,
                    apiErrorMessage = null,
                    customCategories = customCategories,
                    historicalTransactions = historicalTransactions
                )
            }
        }

        // 第一軌：雲端 Gemini 動態模型階梯備援（AUTO 模式優先，PREFER_NANO 模式於地端不可用時備援）
        if (apiKey.isNotBlank()) {
            // 24 小時自動背景同步最新模型清單（若尚未到期會立即跳過，零額外延遲）
            try {
                modelManager?.syncModelsIfNeeded(apiKey, force = false)
            } catch (_: Exception) {
            }

            val cal = Calendar.getInstance()
            val todayStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
            val year = cal.get(Calendar.YEAR)
            val month = cal.get(Calendar.MONTH) + 1
            val day = cal.get(Calendar.DAY_OF_MONTH)
            val dayOfWeek = when (cal.get(Calendar.DAY_OF_WEEK)) {
                Calendar.SUNDAY -> "星期日"
                Calendar.MONDAY -> "星期一"
                Calendar.TUESDAY -> "星期二"
                Calendar.WEDNESDAY -> "星期三"
                Calendar.THURSDAY -> "星期四"
                Calendar.FRIDAY -> "星期五"
                Calendar.SATURDAY -> "星期六"
                else -> ""
            }

            val customCategorySection = if (customCategories.isNotEmpty()) {
                val lines = customCategories.joinToString("\n") { c ->
                    val kind = if (c.isIncome) "收入" else "支出"
                    "   - ${c.code}: ${c.name} ($kind)"
                }
                "\n   【使用者自訂類別代碼清單（請優先從以下代碼中挑選最貼合者）】：\n$lines"
            } else {
                """
                   - A: 收入 (薪水, 獎金, 投資, 利息, 退費, 兼差)
                   - B: 固定支出 (電話費, 卡費, 水電費, 房租, 寬頻, 保險, 驗車費, 瓦斯, 學費, 貸款)
                   - C: 一般支出 (早餐, 午餐, 晚餐, 宵夜, 機車加油, 汽車加油, 加油, 咖啡, 飲料, 買菜, 日用品, 超商)
                   - D: 特別支出 (機車保養, 汽車保養, 維修, 換機油, 停車費, 罰單, 娛樂, 剪髮, 購物, 衣服, 旅行, 醫療, 看診, 禮金)
                """.trimIndent()
            }

            val systemPrompt = """
                你是一個極度精準的多語系智慧記帳 AI 助手。請分析使用者的自然語言記帳輸入，解析出日期、項目標題、記帳類別、金額，並輸出 JSON 格式。
                今天的基準時間為：${year}年${month}月${day}日 ($todayStr)，$dayOfWeek。

                【重要解析規則】：
                1. date (日期，格式必須為 YYYY/M/D，例如 2026/8/11)：
                   - 若使用者提及相對時間（如「今天」、「明天」、「昨天」、「前天」、「大前天」、「後天」、「大後天」、「上週五」、「這禮拜三」、「剛才」、「剛剛」、「8月15日」、「12/5」等），請務必以今天的基準日期 ($todayStr) 進行精確計算，輸出計算後的實際西元日期！
                   - 若未提及任何時間，預設為今天的日期：$todayStr。
                2. title (項目標題)：
                   - ⚠️【核心要求 - 嚴格保留具體品項與修飾詞】：必須完整保留使用者輸入之具體品項名稱與自訂修飾詞，絕對不可擅自簡化或削弱！
                     * 例如使用者輸入「機車加油」或「汽車加油」，標題必須完整保留為「機車加油」或「汽車加油」，【嚴禁】簡化成「加油」！
                     * 例如「中油加油」、「台塑加油」、「95加滿」必須保留原品項，【嚴禁】簡化為「加油」！
                     * 例如「冰拿鐵」不可簡化為「咖啡」或「拿鐵」；「麥當勞午餐」不可簡化為「午餐」；「換機油」不可簡化為「保養」。
                   - ⚠️【只去除贅詞】：只去除純相對時間詞（如「今天」、「明天」、「昨天」、「前天」、「後天」、「剛才」、「剛剛」）、純動作助詞（如「去吃」、「去買」、「去喝」、「吃了」、「喝了」、「買了」、「花了」、「付了」、「給了」、「去了」、「幫我記」、「記一下」、「記一筆」）與金額幣別（如「元」、「塊」、「NT$」、「$」）。
                3. category (類別代碼)：
$customCategorySection
                4. income: 收入金額 (純數值，若為支出則填 null)
                5. expense: 支出金額 (純數值，若為收入則填 null)
                6. summary: 簡短回覆語句 (${language.displayName})
                7. isUpdate (是否為修改金額/更新現有紀錄，布林值 true/false)：
                   - 若使用者表達「修改」、「改」、「更正」金額或內容（例如：「午餐改100」、「改100」、「今天午餐更正為100」、「剛剛的晚餐改成200」），請將 isUpdate 設為 true！
                   - 若提及品項名稱（如「午餐改100」），title 必須填入該純淨品項名稱（如「午餐」）。
                   - 若未提及品項名稱（如「改100」、「更正為100」），title 填空字串 ""。
                   - expense/income 填入修改後的新金額數值。
            """.trimIndent()

            val candidateModels: List<AiModelConfigEntity> = try {
                modelManager?.getOrderedCandidateModels() ?: AiModelManager.DEFAULT_SEED_MODELS
            } catch (_: Exception) {
                AiModelManager.DEFAULT_SEED_MODELS
            }

            var triggered404Sync = false
            for (modelCfg in candidateModels) {
                val model = modelCfg.modelId
                try {
                    val responsePair = executeGenerateContent(
                        model = model,
                        apiKey = apiKey,
                        inputText = inputText,
                        systemPrompt = systemPrompt,
                        includeThinkingLevel = modelCfg.supportsThinkingLevel,
                        includeTemperature = modelCfg.supportsTemperature
                    )

                    var httpCode = responsePair.first
                    var responseStr = responsePair.second

                    // 若因 thinkingLevel 或 temperature 參數不被該模型支援而 HTTP 400（且非 API Key 錯誤），精簡參數重試一次
                    if (httpCode == 400 && !isApiKeyAuthError(httpCode, responseStr) &&
                        (modelCfg.supportsThinkingLevel || modelCfg.supportsTemperature)
                    ) {
                        val retryPair = executeGenerateContent(
                            model = model,
                            apiKey = apiKey,
                            inputText = inputText,
                            systemPrompt = systemPrompt,
                            includeThinkingLevel = false,
                            includeTemperature = false
                        )
                        if (retryPair.first in 200..299) {
                            modelManager?.markParameterUnsupported(
                                modelId = model,
                                thinkingUnsupported = true,
                                temperatureUnsupported = true
                            )
                            httpCode = retryPair.first
                            responseStr = retryPair.second
                        }
                    }

                    if (httpCode in 200..299 && !responseStr.isNullOrBlank()) {
                        val parsedTx = parseCloudResponseJson(
                            responseStr = responseStr,
                            todayStr = todayStr,
                            originalInput = inputText,
                            language = language,
                            customCategories = customCategories,
                            historicalTransactions = historicalTransactions
                        )
                        if (parsedTx != null) {
                            modelManager?.recordLastActiveModel(model)
                            return@withContext parsedTx
                        }
                    } else {
                        apiErrorMessage = "[$model] HTTP $httpCode: ${responseStr ?: "Unknown Error"}"
                        if (isApiKeyAuthError(httpCode, responseStr)) {
                            break
                        }
                        if (httpCode == 404) {
                            modelManager?.markDeprecated(model)
                            if (!triggered404Sync) {
                                triggered404Sync = true
                                try {
                                    modelManager?.syncModelsIfNeeded(apiKey, force = true)
                                } catch (_: Exception) {
                                }
                            }
                        } else if (httpCode == 429 || httpCode == 503) {
                            modelManager?.markCooldown(model)
                        }
                        continue
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    apiErrorMessage = "[$model] ${e.localizedMessage ?: e.javaClass.simpleName}"
                }
            }
        }

        // 第二軌：地端 Edge AI / Gemini Nano (僅在 AUTO 模式尚未嘗試時執行)
        if (executionMode == AiExecutionMode.AUTO) {
            try {
                val nanoResult = onDeviceNanoProvider?.invoke(inputText, language)
                if (nanoResult != null && nanoResult.isValid) {
                    return@withContext nanoResult.copy(engineType = ParserEngineType.EDGE_NANO)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        // 第三軌：本地高階自然語言規則引擎 (Enhanced Local NLP Engine - 100% 離線可用)
        parseLocalNlp(
            input = inputText,
            hasApiKey = apiKey.isNotBlank(),
            language = language,
            apiErrorMessage = apiErrorMessage,
            customCategories = customCategories,
            historicalTransactions = historicalTransactions
        )
    }

    private fun executeGenerateContent(
        model: String,
        apiKey: String,
        inputText: String,
        systemPrompt: String,
        includeThinkingLevel: Boolean,
        includeTemperature: Boolean
    ): Pair<Int, String?> {
        val genConfig = JSONObject().apply {
            put("responseMimeType", "application/json")
            if (includeTemperature) {
                put("temperature", 0.1)
            }
            put("maxOutputTokens", 2048)
            if (includeThinkingLevel) {
                put("thinkingConfig", JSONObject().apply {
                    put("thinkingLevel", "minimal")
                })
            }
        }

        val jsonReq = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", inputText)))
            }))
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("generationConfig", genConfig)
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val requestBody = jsonReq.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(url)
            .post(requestBody)
            .build()

        return okHttpClient.newCall(request).execute().use { response ->
            Pair(response.code, response.body?.string())
        }
    }

    /**
     * 解析雲端 Gemini 回傳的完整 JSON（支援 Code Fence 剝除、thought 過濾、isUpdate 欄位）。
     */
    fun parseCloudResponseJson(
        responseStr: String,
        todayStr: String,
        originalInput: String,
        language: AppLanguage = AppLanguage.TRADITIONAL_CHINESE,
        customCategories: List<CustomCategory> = emptyList(),
        historicalTransactions: List<TransactionEntity> = emptyList()
    ): ParsedTransaction? {
        val root = JSONObject(responseStr)
        val candidates = root.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null

        val candidate = candidates.getJSONObject(0)
        val content = candidate.optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        if (parts.length() == 0) return null

        val textBuilder = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            if (!part.optBoolean("thought", false)) {
                textBuilder.append(part.optString("text", ""))
            }
        }
        val cleanText = stripJsonCodeFence(textBuilder.toString())
        if (cleanText.isBlank()) return null

        val parsedJson = JSONObject(cleanText)
        val isUpdate = parsedJson.optBoolean("isUpdate", false) || isModifyIntent(originalInput)
        val date = if (parsedJson.has("date") && !parsedJson.isNull("date")) {
            parsedJson.optString("date", todayStr).ifBlank { todayStr }
        } else {
            todayStr
        }
        val rawTitle = if (parsedJson.has("title") && !parsedJson.isNull("title")) {
            parsedJson.optString("title", "")
        } else {
            if (isUpdate) "" else originalInput
        }
        val title = if (rawTitle.isBlank()) "" else cleanTitleStopWords(rawTitle).ifBlank { rawTitle }
        val income = if (parsedJson.has("income") && !parsedJson.isNull("income")) parsedJson.optDouble("income").takeIf { it > 0 } else null
        val expense = if (parsedJson.has("expense") && !parsedJson.isNull("expense")) parsedJson.optDouble("expense").takeIf { it > 0 } else null
        val rawCategory = if (parsedJson.has("category") && !parsedJson.isNull("category")) parsedJson.optString("category", "").trim() else null

        val hasAmount = (income != null && income > 0) || (expense != null && expense > 0)
        if (!hasAmount || (title.isBlank() && !isUpdate)) return null

        val category = rawCategory?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
            ?: inferCategorySmartly(title.ifBlank { "一般支出" }, income != null, customCategories, historicalTransactions)

        val summary = if (parsedJson.has("summary") && !parsedJson.isNull("summary") && parsedJson.optString("summary").isNotBlank()) {
            parsedJson.optString("summary")
        } else if (isUpdate) {
            "已將【${title.ifBlank { "記帳" }}】金額修改為 ${(income ?: expense ?: 0.0).toInt()} 元。"
        } else {
            ValidationStrings.getSuccessResponse(language, date, title, income ?: expense ?: 0.0, category, income != null, isLocal = false)
        }

        return ParsedTransaction(
            date = date,
            title = title,
            category = category,
            income = income,
            expense = expense,
            aiResponse = summary,
            isValid = true,
            engineType = ParserEngineType.CLOUD_GEMINI,
            isUpdate = isUpdate
        )
    }

    fun isModifyIntent(text: String): Boolean {
        val t = text.trim()
        val modifyKeywords = listOf("改成", "修改為", "修改成", "更正為", "換成", "調成", "改為", "改成了", "改")
        return modifyKeywords.any { t.contains(it) }
    }

    private fun cleanTitleStopWords(input: String): String {
        var clean = input
            .replace("修改為", "")
            .replace("修改成", "")
            .replace("更正為", "")
            .replace("改成了", "")
            .replace("改成", "")
            .replace("換成", "")
            .replace("調成", "")
            .replace("改為", "")
            .replace("修改", "")
            .replace("更正", "")
            .replace("改", "")
            .replace("幫我記一下", "")
            .replace("幫我記個帳", "")
            .replace("幫我記", "")
            .replace("幫我算", "")
            .replace("記一筆", "")
            .replace("記個帳", "")
            .replace("記一下", "")
            .replace("大前天", "")
            .replace("前天", "")
            .replace("大後天", "")
            .replace("後天", "")
            .replace("今天", "")
            .replace("明天", "")
            .replace("昨天", "")
            .replace("今日", "")
            .replace("明日", "")
            .replace("昨日", "")
            .replace("剛才", "")
            .replace("剛剛", "")
            .replace("早上", "")
            .replace("中午", "")
            .replace("晚上", "")
            .replace("下午", "")
            .replace("上午", "")
            .replace("今早", "")
            .replace("今晚", "")
            .replace("昨晚", "")
            .replace("夜間", "")
            .replace("半夜", "")
            .replace("去吃", "")
            .replace("去買", "")
            .replace("去喝", "")
            .replace("去加油", "加油")
            .replace("吃了", "")
            .replace("喝了", "")
            .replace("買了", "")
            .replace("花了", "")
            .replace("付了", "")
            .replace("給了", "")
            .replace("去了", "")
            .replace("大概", "")
            .replace("大約", "")
            .replace("總共", "")
            .replace("一共", "")
            .replace("的", "")
            .replace("是", "")
            .trim()

        val leadingVerbs = listOf("去吃", "去買", "去喝", "去加油", "去", "吃", "喝", "買", "繳", "付", "發")
        for (v in leadingVerbs) {
            if (v == "去" && (clean.startsWith("去骨") || clean.startsWith("去漬") || clean.startsWith("去角質"))) {
                continue
            }
            if (clean.startsWith(v) && clean.length > v.length) {
                clean = clean.removePrefix(v).trim()
            }
        }
        return clean
    }

    fun fallbackLocalParse(input: String, hasApiKey: Boolean, language: AppLanguage): ParsedTransaction {
        return parseLocalNlp(input, hasApiKey, language, null)
    }

    /**
     * 高階本地 NLP 解析引擎：
     * 1. 通用中文數字轉換（支援任意百千萬口語組合、1.5萬、50k）
     * 2. 排除商店與規格數字干擾（7-11、85度C、95無鉛、3號餐）
     * 3. 支援相對日期與星期
     * 4. 結合歷史品項分類記憶學習與使用者自訂類別推斷
     */
    fun parseLocalNlp(
        input: String,
        hasApiKey: Boolean,
        language: AppLanguage,
        apiErrorMessage: String? = null,
        customCategories: List<CustomCategory> = emptyList(),
        historicalTransactions: List<TransactionEntity> = emptyList()
    ): ParsedTransaction {
        val cal = Calendar.getInstance()
        var dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)

        var workingText = convertChineseNumbers(input)

        // 移除常見語音與口語前綴
        workingText = workingText
            .replace("幫我記一下", "")
            .replace("幫我記個帳", "")
            .replace("幫我記", "")
            .replace("幫我算", "")
            .replace("記一筆", "")
            .replace("記個帳", "")
            .replace("記一下", "")

        // 1. 相對時間詞辨識
        when {
            workingText.contains("大前天") -> {
                cal.add(Calendar.DAY_OF_MONTH, -3)
                dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                workingText = workingText.replace("大前天", "")
            }
            workingText.contains("前天") -> {
                cal.add(Calendar.DAY_OF_MONTH, -2)
                dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                workingText = workingText.replace("前天", "")
            }
            workingText.contains("昨天") || workingText.contains("昨日") || workingText.contains("昨晚") -> {
                cal.add(Calendar.DAY_OF_MONTH, -1)
                dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                workingText = workingText.replace("昨天", "").replace("昨日", "").replace("昨晚", "")
            }
            workingText.contains("大後天") -> {
                cal.add(Calendar.DAY_OF_MONTH, 3)
                dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                workingText = workingText.replace("大後天", "")
            }
            workingText.contains("後天") -> {
                cal.add(Calendar.DAY_OF_MONTH, 2)
                dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                workingText = workingText.replace("後天", "")
            }
            workingText.contains("明天") || workingText.contains("明日") -> {
                cal.add(Calendar.DAY_OF_MONTH, 1)
                dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                workingText = workingText.replace("明天", "").replace("明日", "")
            }
            workingText.contains("今天") || workingText.contains("今日") || workingText.contains("剛才") ||
                workingText.contains("剛剛") || workingText.contains("今早") || workingText.contains("今晚") -> {
                workingText = workingText.replace("今天", "").replace("今日", "").replace("剛才", "")
                    .replace("剛剛", "").replace("今早", "").replace("今晚", "")
            }
            workingText.contains("上週") || workingText.contains("上星期") || workingText.contains("上禮拜") -> {
                val targetDay = extractDayOfWeek(workingText)
                if (targetDay != null) {
                    cal.add(Calendar.WEEK_OF_YEAR, -1)
                    cal.set(Calendar.DAY_OF_WEEK, targetDay)
                    dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                    workingText = workingText.replace(Regex("(上週|上星期|上禮拜)[一二三四五六日天]"), "")
                }
            }
            workingText.contains("這週") || workingText.contains("本週") || workingText.contains("這星期") || workingText.contains("這禮拜") -> {
                val targetDay = extractDayOfWeek(workingText)
                if (targetDay != null) {
                    cal.set(Calendar.DAY_OF_WEEK, targetDay)
                    dateStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)
                    workingText = workingText.replace(Regex("(這週|本週|這星期|這禮拜)[一二三四五六日天]"), "")
                }
            }
        }

        // 1.5 先保護非金額數字（7-11、95無鉛、85度C 等），避免被日期正則（如 7-11 誤當 7月11日）或金額提取誤傷
        val placeholders = mutableMapOf<String, String>()
        NOISE_NUMBER_PATTERNS.forEachIndexed { idx, regex ->
            workingText = regex.replace(workingText) { matchResult ->
                val token = "__KEEP_${idx}_${placeholders.size}__"
                placeholders[token] = matchResult.value
                token
            }
        }

        // 2. 絕對日期格式 (如 2026/8/10, 8/10, 8-10, 8月10日)
        val datePattern = Pattern.compile("(\\d{4}[/\\-年])?(\\d{1,2})[/\\-月](\\d{1,2})[日號]?")
        val dateMatcher = datePattern.matcher(workingText)
        if (dateMatcher.find()) {
            val rawYear = dateMatcher.group(1)?.replace("-", "")?.replace("/", "")?.replace("年", "")
            val year = if (!rawYear.isNullOrBlank()) rawYear else Calendar.getInstance().get(Calendar.YEAR).toString()
            val month = dateMatcher.group(2)
            val day = dateMatcher.group(3)
            dateStr = "$year/$month/$day"
            workingText = workingText.replace(datePattern.toRegex(), "")
        }

        // 3. 提取真實金額
        val maskedText = workingText

        val numPattern = Pattern.compile("(\\d+(\\.\\d+)?)")
        val numMatcher = numPattern.matcher(maskedText)
        val numbers = mutableListOf<Pair<Double, IntRange>>()
        while (numMatcher.find()) {
            val matched = numMatcher.group(1)
            if (matched != null) {
                matched.toDoubleOrNull()?.let {
                    if (it > 0) numbers.add(it to (numMatcher.start() until numMatcher.end()))
                }
            }
        }

        val lastMatch = numbers.lastOrNull()
        val amount = lastMatch?.first ?: 0.0

        // 4. 清理項目標題（僅移除提取到的金額，還原被保護的商店/品項名稱）
        var titleWork = if (lastMatch != null) {
            maskedText.removeRange(lastMatch.second)
        } else {
            maskedText
        }
        for ((token, originalVal) in placeholders) {
            titleWork = titleWork.replace(token, originalVal)
        }

        var title = titleWork
            .replace("收入", "")
            .replace("支出", "")
            .replace("元", "")
            .replace("塊錢", "")
            .replace("塊", "")
            .replace("NT$", "")
            .replace("$", "")
            .replace("yen", "", ignoreCase = true)
            .replace("円", "")
            .replace("台幣", "")

        title = cleanTitleStopWords(title)

        // 檢查 1: 金額是否存在
        if (amount <= 0) {
            val warning = if (!hasApiKey) {
                ValidationStrings.getNoApiKeyWarning(language)
            } else {
                ValidationStrings.getMissingAmountWarning(language) + (if (apiErrorMessage != null) "\n(API連線失敗: $apiErrorMessage)" else "")
            }
            return ParsedTransaction(
                date = dateStr,
                title = title,
                category = "C",
                income = null,
                expense = null,
                aiResponse = warning,
                isValid = false,
                warningMessage = warning,
                engineType = ParserEngineType.LOCAL_NLP
            )
        }

        val isUpdate = isModifyIntent(input)

        // 檢查 2: 標題是否存在 (若為修改意圖且標題為空，代表修改上一筆，仍屬有效)
        if (title.isBlank() && !isUpdate) {
            val warning = ValidationStrings.getMissingTitleWarning(language) + (if (apiErrorMessage != null) "\n(API連線失敗: $apiErrorMessage)" else "")
            return ParsedTransaction(
                date = dateStr,
                title = "",
                category = "C",
                income = null,
                expense = null,
                aiResponse = warning,
                isValid = false,
                warningMessage = warning,
                engineType = ParserEngineType.LOCAL_NLP,
                isUpdate = false
            )
        }

        // 5. 收入/支出與類別精準推斷（結合歷史記憶與自訂類別）
        val isIncome = input.contains("收入") || input.contains("發薪") || input.contains("退費") ||
            input.contains("退款") || input.contains("賺") || input.contains("獎金") ||
            input.contains("紅包") || input.contains("利息") || input.contains("股息") ||
            input.contains("薪水") || input.contains("薪資") ||
            input.contains("income", ignoreCase = true)

        val categoryCode = inferCategorySmartly(
            title = title.ifBlank { "一般支出" },
            isIncome = isIncome,
            customCategories = customCategories,
            historicalTransactions = historicalTransactions
        )
        val incomeVal = if (isIncome) amount else null
        val expenseVal = if (!isIncome) amount else null

        val responseMsg = if (isUpdate) {
            "已將【${title.ifBlank { "記帳" }}】金額修改為 ${amount.toInt()} 元。"
        } else {
            ValidationStrings.getSuccessResponse(
                lang = language,
                dateStr = dateStr,
                title = title,
                amount = amount,
                categoryCode = categoryCode,
                isIncome = isIncome
            ) + (if (apiErrorMessage != null) "\n(⚠️ 雲端API連線失敗，已自動降級離線模式: $apiErrorMessage)" else "")
        }

        return ParsedTransaction(
            date = dateStr,
            title = title,
            category = categoryCode,
            income = incomeVal,
            expense = expenseVal,
            aiResponse = responseMsg,
            isValid = true,
            engineType = ParserEngineType.LOCAL_NLP,
            isUpdate = isUpdate
        )
    }

    private fun maskNoiseNumbers(text: String): String {
        var result = text
        for (regex in NOISE_NUMBER_PATTERNS) {
            result = regex.replace(result, "")
        }
        return result
    }

    private fun extractDayOfWeek(text: String): Int? {
        return when {
            text.contains("日") || text.contains("天") -> Calendar.SUNDAY
            text.contains("一") -> Calendar.MONDAY
            text.contains("二") -> Calendar.TUESDAY
            text.contains("三") -> Calendar.WEDNESDAY
            text.contains("四") -> Calendar.THURSDAY
            text.contains("五") -> Calendar.FRIDAY
            text.contains("六") -> Calendar.SATURDAY
            else -> null
        }
    }

    /**
     * 智能推斷類別代碼：
     * 1. 優先比對歷史記帳紀錄（品項完全相符 > 品項包含相符），學習使用者個人分類習慣
     * 2. 其次比對使用者自訂類別名稱
     * 3. 最後套用內建 A/B/C/D 關鍵字規則
     */
    fun inferCategorySmartly(
        title: String,
        isIncome: Boolean,
        customCategories: List<CustomCategory> = emptyList(),
        historicalTransactions: List<TransactionEntity> = emptyList()
    ): String {
        val cleanTitle = title.trim()
        val lower = cleanTitle.lowercase(Locale.ROOT)

        // 1. 歷史品項分類記憶學習（僅在同收支方向時沿用）
        if (cleanTitle.isNotBlank() && historicalTransactions.isNotEmpty()) {
            val sameDirection = historicalTransactions.filter { tx ->
                val txIsIncome = (tx.income ?: 0.0) > 0.0
                txIsIncome == isIncome && tx.category.isNotBlank()
            }
            val exactMatches = sameDirection.filter { it.title.equals(cleanTitle, ignoreCase = true) }
            val topExact = exactMatches.groupingBy { it.category }.eachCount().maxByOrNull { it.value }?.key
            if (topExact != null) return topExact

            if (cleanTitle.length >= 2) {
                val partialMatches = sameDirection.filter {
                    it.title.length >= 2 &&
                        (it.title.contains(cleanTitle, ignoreCase = true) || cleanTitle.contains(it.title, ignoreCase = true))
                }
                val topPartial = partialMatches.groupingBy { it.category }.eachCount().maxByOrNull { it.value }?.key
                if (topPartial != null) return topPartial
            }
        }

        // 2. 比對使用者自訂類別名稱
        if (customCategories.isNotEmpty()) {
            val matchedCustom = customCategories.firstOrNull { cat ->
                cat.isIncome == isIncome &&
                    cat.name.isNotBlank() &&
                    lower.contains(cat.name.lowercase(Locale.ROOT))
            }
            if (matchedCustom != null) return matchedCustom.code
        }

        if (isIncome) return "A"

        // 3. 內建 B/D/C 關鍵字規則
        val bKeywords = listOf(
            "房租", "水費", "電費", "瓦斯", "電話費", "話費", "寬頻", "網路費", "卡費", "信用卡",
            "保險", "健保", "勞保", "貸款", "車貸", "房貸", "學費", "驗車", "管理費", "訂閱",
            "netflix", "spotify", "youtube", "icloud", "chatgpt"
        )
        if (bKeywords.any { lower.contains(it) }) return "B"

        val dKeywords = listOf(
            "衣服", "褲子", "鞋子", "包包", "購物", "網購", "蝦皮", "淘寶", "電影", "遊戲",
            "唱歌", "ktv", "旅行", "旅遊", "門票", "飯店", "住宿", "聚會", "喝酒", "玩具",
            "展覽", "健身", "演唱會", "看診", "醫藥", "醫療", "醫院", "診所", "掛號", "剪髮",
            "美髮", "禮金", "維修", "保養", "機油", "齒輪油", "換輪胎", "補胎", "洗車",
            "停車費", "停車", "過路費", "通行費", "etag", "罰單", "機票", "高鐵"
        )
        if (dKeywords.any { lower.contains(it) }) return "D"

        return "C"
    }

    /**
     * 通用中文自然語言數字轉換：
     * 支援 50k、1.5萬、一百八、八百五十、兩千三百五、一千零五十、四十五、十二等任意組合。
     */
    fun convertChineseNumbers(text: String): String {
        var result = text

        // 1. 支援 k/K 縮寫 (例如 50k -> 50000)
        val kPattern = Pattern.compile("(\\d+(\\.\\d+)?)[kK]")
        val kMatcher = kPattern.matcher(result)
        val kBuffer = StringBuffer()
        while (kMatcher.find()) {
            val num = kMatcher.group(1)?.toDoubleOrNull() ?: 0.0
            kMatcher.appendReplacement(kBuffer, (num * 1000).toLong().toString())
        }
        kMatcher.appendTail(kBuffer)
        result = kBuffer.toString()

        // 2. 支援 阿拉伯數字 + 萬 縮寫 (例如 1.5萬 -> 15000, 2萬 -> 20000)
        val wanPattern = Pattern.compile("(\\d+(\\.\\d+)?)萬")
        val wanMatcher = wanPattern.matcher(result)
        val wanBuffer = StringBuffer()
        while (wanMatcher.find()) {
            val num = wanMatcher.group(1)?.toDoubleOrNull() ?: 0.0
            wanMatcher.appendReplacement(wanBuffer, (num * 10000).toLong().toString())
        }
        wanMatcher.appendTail(wanBuffer)
        result = wanBuffer.toString()

        // 3. 通用中文數字解析（僅轉換包含量詞「十百千萬」或長度>=2的中文數字片語，避免誤傷「上週一」「星期五」「一碗」「三明治」）
        val cnNumRegex = Regex("[零〇一二兩三四五六七八九十百千萬]+")
        result = cnNumRegex.replace(result) { match ->
            val token = match.value
            val hasUnit = token.any { it in "十百千萬" }
            if (!hasUnit) {
                token
            } else {
                val parsed = parseChineseNumeralPhrase(token)
                if (parsed > 0) parsed.toString() else token
            }
        }

        return result
    }

    private fun parseChineseNumeralPhrase(phrase: String): Long {
        val digitMap = mapOf(
            '零' to 0L, '〇' to 0L,
            '一' to 1L, '二' to 2L, '兩' to 2L,
            '三' to 3L, '四' to 4L, '五' to 5L,
            '六' to 6L, '七' to 7L, '八' to 8L, '九' to 9L
        )
        val unitMap = mapOf(
            '十' to 10L,
            '百' to 100L,
            '千' to 1000L,
            '萬' to 10000L
        )

        var total = 0L
        var section = 0L
        var currentNum = 0L
        var lastUnit = 1L
        var hasZeroBeforeLast = false

        for (ch in phrase) {
            val d = digitMap[ch]
            if (d != null) {
                if (d == 0L) {
                    hasZeroBeforeLast = true
                } else {
                    currentNum = d
                }
                continue
            }
            val u = unitMap[ch] ?: continue
            if (u == 10000L) {
                section = (section + currentNum) * 10000L
                total += section
                section = 0L
                currentNum = 0L
                lastUnit = 10000L
                hasZeroBeforeLast = false
            } else {
                val factor = if (currentNum == 0L && u == 10L && section == 0L) 1L else currentNum
                section += factor * u
                currentNum = 0L
                lastUnit = u
                hasZeroBeforeLast = false
            }
        }

        // 口語省略尾單位：如「一百八」-> 180、「兩千五」-> 2500、「一萬五」-> 15000
        if (currentNum > 0L) {
            if (!hasZeroBeforeLast && lastUnit >= 100L) {
                section += currentNum * (lastUnit / 10L)
            } else {
                section += currentNum
            }
        }

        return total + section
    }
}
