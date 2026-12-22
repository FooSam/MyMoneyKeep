package com.example.data.network

import com.example.data.model.AiModelConfigEntity
import com.example.data.model.ChatSender
import com.example.data.model.CustomCategory
import com.example.data.model.FinancialChatMessage
import com.example.data.model.TransactionEntity
import com.example.ui.viewmodel.AppCurrency
import com.example.ui.viewmodel.AppLanguage
import com.example.util.DateUtils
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

class GeminiChatAgent(
    private val modelManager: AiModelManager? = null,
    var onDeviceNanoChatProvider: (suspend (userQuestion: String, financialContext: String, language: AppLanguage) -> String?)? = null
) {

    companion object {
        val CANDIDATE_MODELS: List<String> = AiModelManager.DEFAULT_SEED_MODEL_IDS

        fun getResponseLanguageInstruction(language: AppLanguage): String {
            return when (language) {
                AppLanguage.TRADITIONAL_CHINESE -> "繁體中文（台灣 zh-TW）"
                AppLanguage.SIMPLIFIED_CHINESE -> "简体中文（zh-CN）"
                AppLanguage.ENGLISH -> "English"
                AppLanguage.JAPANESE -> "日本語"
                AppLanguage.KOREAN -> "한국어"
            }
        }
    }

    private val okHttpClient = NetworkClient.withTimeouts(connectSec = 20, readSec = 25)

    suspend fun askFinancialAdvisor(
        userQuestion: String,
        customApiKey: String?,
        transactions: List<TransactionEntity>,
        currency: AppCurrency,
        language: AppLanguage,
        chatHistory: List<FinancialChatMessage>,
        customCategories: List<CustomCategory> = emptyList(),
        executionMode: AiExecutionMode = modelManager?.getExecutionMode() ?: AiExecutionMode.AUTO
    ): String = withContext(Dispatchers.IO) {
        val apiKey = customApiKey?.trim() ?: ""
        var apiErrorMessage: String? = null
        val financialContext = buildFinancialContext(transactions, currency, customCategories)

        // 純離線模式：優先嘗試地端 Nano（若已就緒），絕不發起任何雲端請求
        if (executionMode == AiExecutionMode.OFFLINE_ONLY) {
            try {
                val nanoReply = onDeviceNanoChatProvider?.invoke(userQuestion, financialContext, language)
                if (!nanoReply.isNullOrBlank()) {
                    modelManager?.recordLastActiveModel("gemini-nano-on-device")
                    return@withContext if (nanoReply.contains("🧠")) nanoReply else "🧠 [地端 Nano]\n$nanoReply"
                }
            } catch (_: Exception) {
            }
            return@withContext buildLocalOfflineAdvice(
                question = userQuestion,
                transactions = transactions,
                currency = currency,
                hasApiKey = false,
                apiErrorMessage = null,
                customCategories = customCategories
            )
        }

        // 優先地端 Nano 模式：先嘗試地端 Nano，失敗或不可用再退回雲端 Gemini
        if (executionMode == AiExecutionMode.PREFER_NANO) {
            try {
                val nanoReply = onDeviceNanoChatProvider?.invoke(userQuestion, financialContext, language)
                if (!nanoReply.isNullOrBlank()) {
                    modelManager?.recordLastActiveModel("gemini-nano-on-device")
                    return@withContext if (nanoReply.contains("🧠")) nanoReply else "🧠 [地端 Nano]\n$nanoReply"
                }
            } catch (_: Exception) {
            }
        }

        // 1. 若有 API Key，依序呼叫動態模型階梯備援
        if (apiKey.isNotBlank()) {
            try {
                modelManager?.syncModelsIfNeeded(apiKey, force = false)
            } catch (_: Exception) {
            }

            val langInstruction = getResponseLanguageInstruction(language)
            val systemPrompt = """
                你是一位專業、親切且具備敏銳財務洞察力的《MyMoneyKeep 雲端記帳》AI 財務顧問。
                你的任務是根據使用者的真實記帳數據，回答其財務收支問題、統計特定品項金額（如早餐、午餐、晚餐、飲食外食、交通購物等）、診斷消費習慣，並提供具體可執行的理財與省錢建議。
                
                【核心回答原則】：
                1. 必須一律使用 $langInstruction 親切回答。
                2. 若使用者詢問特定品項、日期或月份之花費（例如「8月的午餐總共多少」、「早午晚餐總共花了多少」）：
                   - 必須仔細比對下方真實記帳明細中所有相關項目，精準計算總金額。
                   - 清楚列出計算出的加總金額。
                   - ⚠️ 若列出詳細消費明細紀錄，【必須嚴格依據時間日期由舊到新（時間順向/由早至晚，例如 8/1 -> 8/2 -> 8/3...）依序排列】。
                3. 排版保持簡潔清晰，善用 Emoji、條列式與加粗重點（例如 **NT${'$'}1,234**）。
                4. 嚴禁輸出任何思考過程、草稿或中斷不完整的語句，請直接輸出完整的 $langInstruction 回覆。
                5. 若使用者詢問省錢或理財建議，請給予 3 點具體、可行且具建設性的步驟。
                
                【使用者真實記帳數據 Context】：
                $financialContext
            """.trimIndent()

            val contentsArray = JSONArray()
            val recentHistory = chatHistory.takeLast(8)
            for (msg in recentHistory) {
                val role = if (msg.sender == ChatSender.USER) "user" else "model"
                contentsArray.put(JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                })
            }
            contentsArray.put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userQuestion)))
            })

            val candidateModels: List<AiModelConfigEntity> = try {
                modelManager?.getOrderedCandidateModels() ?: AiModelManager.DEFAULT_SEED_MODELS
            } catch (_: Exception) {
                AiModelManager.DEFAULT_SEED_MODELS
            }

            var triggered404Sync = false
            for (modelCfg in candidateModels) {
                val model = modelCfg.modelId
                try {
                    var resultPair = executeChatCall(
                        model = model,
                        apiKey = apiKey,
                        contentsArray = contentsArray,
                        systemPrompt = systemPrompt,
                        includeThinkingLevel = modelCfg.supportsThinkingLevel,
                        includeTemperature = modelCfg.supportsTemperature
                    )

                    if (resultPair.first == 400 &&
                        !GeminiBookkeepingParser.isApiKeyAuthError(resultPair.first, resultPair.second) &&
                        (modelCfg.supportsThinkingLevel || modelCfg.supportsTemperature)
                    ) {
                        val retryPair = executeChatCall(
                            model = model,
                            apiKey = apiKey,
                            contentsArray = contentsArray,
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
                            resultPair = retryPair
                        }
                    }

                    val httpCode = resultPair.first
                    val responseStr = resultPair.second
                    if (httpCode in 200..299 && !responseStr.isNullOrBlank()) {
                        val root = JSONObject(responseStr)
                        val candidates = root.optJSONArray("candidates")
                        if (candidates != null && candidates.length() > 0) {
                            val candidate = candidates.getJSONObject(0)
                            val content = candidate.optJSONObject("content")
                            val parts = content?.optJSONArray("parts")
                            if (parts != null && parts.length() > 0) {
                                val textBuilder = StringBuilder()
                                for (i in 0 until parts.length()) {
                                    val part = parts.getJSONObject(i)
                                    if (!part.optBoolean("thought", false)) {
                                        textBuilder.append(part.optString("text", ""))
                                    }
                                }
                                val finalText = textBuilder.toString().trim()
                                if (finalText.isNotBlank()) {
                                    modelManager?.recordLastActiveModel(model)
                                    return@withContext finalText
                                }
                            }
                        }
                    } else {
                        apiErrorMessage = "[$model] HTTP $httpCode: ${responseStr ?: "Unknown Error"}"
                        if (GeminiBookkeepingParser.isApiKeyAuthError(httpCode, responseStr)) {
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

        // 2. AUTO 模式下雲端失敗或無 Key 時，先嘗試地端 Nano
        if (executionMode == AiExecutionMode.AUTO) {
            try {
                val nanoReply = onDeviceNanoChatProvider?.invoke(userQuestion, financialContext, language)
                if (!nanoReply.isNullOrBlank()) {
                    modelManager?.recordLastActiveModel("gemini-nano-on-device")
                    return@withContext if (nanoReply.contains("🧠")) nanoReply else "🧠 [地端 Nano]\n$nanoReply"
                }
            } catch (_: Exception) {
            }
        }

        // 3. 離線或無 Key 模式：升級版「本地意圖查帳引擎」
        buildLocalOfflineAdvice(
            question = userQuestion,
            transactions = transactions,
            currency = currency,
            hasApiKey = apiKey.isNotBlank(),
            apiErrorMessage = apiErrorMessage,
            customCategories = customCategories
        )
    }

    private fun executeChatCall(
        model: String,
        apiKey: String,
        contentsArray: JSONArray,
        systemPrompt: String,
        includeThinkingLevel: Boolean,
        includeTemperature: Boolean
    ): Pair<Int, String?> {
        val genConfig = JSONObject().apply {
            if (includeTemperature) {
                put("temperature", 0.3)
            }
            put("maxOutputTokens", 4096)
            if (includeThinkingLevel) {
                put("thinkingConfig", JSONObject().apply {
                    put("thinkingLevel", "minimal")
                })
            }
        }

        val jsonReq = JSONObject().apply {
            put("contents", contentsArray)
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

    private fun buildCategoryNameMap(customCategories: List<CustomCategory>): Map<String, String> {
        val base = mutableMapOf(
            "A" to "收入",
            "B" to "固定支出",
            "C" to "一般支出",
            "D" to "特別支出"
        )
        for (c in customCategories) {
            if (c.code.isNotBlank() && c.name.isNotBlank()) {
                base[c.code] = c.name
            }
        }
        return base
    }

    /**
     * 結構化提取使用者的財務上下文摘要 (Context RAG)
     */
    fun buildFinancialContext(
        transactions: List<TransactionEntity>,
        currency: AppCurrency,
        customCategories: List<CustomCategory> = emptyList()
    ): String {
        val cal = Calendar.getInstance()
        val currentYear = cal.get(Calendar.YEAR)
        val currentMonth = cal.get(Calendar.MONTH) + 1
        val currentYearMonth = String.format(Locale.US, "%04d.%02d", currentYear, currentMonth)
        val todayStr = SimpleDateFormat("yyyy/M/d", Locale.TAIWAN).format(cal.time)

        var allIncome = 0.0
        var allExpense = 0.0

        var monthIncome = 0.0
        var monthExpense = 0.0
        val monthCategoryExpense = mutableMapOf<String, Double>()

        val sevenDaysAgoCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -7) }
        val sevenDaysAgoComparable = calendarToComparable(sevenDaysAgoCal)
        var last7DaysExpense = 0.0

        val monthTransactions = mutableListOf<TransactionEntity>()

        for (tx in transactions) {
            val inc = tx.income ?: 0.0
            val exp = tx.expense ?: 0.0
            allIncome += inc
            allExpense += exp

            if (DateUtils.parseYearMonth(tx.date) == currentYearMonth) {
                monthTransactions.add(tx)
                monthIncome += inc
                monthExpense += exp
                if (exp > 0) {
                    val cat = tx.category
                    monthCategoryExpense[cat] = (monthCategoryExpense[cat] ?: 0.0) + exp
                }
            }

            if (DateUtils.parseDateToComparable(tx.date) >= sevenDaysAgoComparable) {
                last7DaysExpense += exp
            }
        }

        monthTransactions.sortWith(compareBy({ DateUtils.parseDateToComparable(it.date) }, { it.id }))
        val sortedAllTxs = transactions.sortedWith(compareBy({ DateUtils.parseDateToComparable(it.date) }, { it.id }))

        val monthBalance = monthIncome - monthExpense
        val totalBalance = allIncome - allExpense
        val categoryNames = buildCategoryNameMap(customCategories)

        val catBreakdown = monthCategoryExpense.entries
            .sortedByDescending { it.value }
            .joinToString("\n") { (cat, amount) ->
                val name = categoryNames[cat] ?: cat
                val pct = if (monthExpense > 0) (amount / monthExpense * 100).toInt() else 0
                "- $name ($cat): ${currency.format(amount)} ($pct%)"
            }.ifBlank { "- 本月尚無分類支出" }

        var breakfastSum = 0.0
        var lunchSum = 0.0
        var dinnerSum = 0.0
        for (tx in monthTransactions) {
            val exp = tx.expense ?: 0.0
            if (exp > 0) {
                val t = tx.title
                if (t.contains("早餐") || t.contains("早點") || t.contains("早午餐")) breakfastSum += exp
                if (t.contains("午餐") || t.contains("中午") || t.contains("便當") || t.contains("麵") || t.contains("飯")) lunchSum += exp
                if (t.contains("晚餐") || t.contains("宵夜") || t.contains("晚飯")) dinnerSum += exp
            }
        }

        val mealBreakdown = """
            - 本月早餐相關加總：${currency.format(breakfastSum)}
            - 本月午餐/便當相關加總：${currency.format(lunchSum)}
            - 本月晚餐/宵夜相關加總：${currency.format(dinnerSum)}
            - 本月早午晚餐合計：${currency.format(breakfastSum + lunchSum + dinnerSum)}
        """.trimIndent()

        val monthTxsList = monthTransactions.takeLast(100).joinToString("\n") { tx ->
            val typeStr = if ((tx.income ?: 0.0) > 0) "收入 ${currency.format(tx.income ?: 0.0)}" else "支出 ${currency.format(tx.expense ?: 0.0)}"
            val catName = categoryNames[tx.category] ?: tx.category
            "- ${tx.date} | $catName | ${tx.title} | $typeStr"
        }.ifBlank { "- 本月尚無記帳明細" }

        val recentTxs = sortedAllTxs.takeLast(30).joinToString("\n") { tx ->
            val typeStr = if ((tx.income ?: 0.0) > 0) "收入 ${currency.format(tx.income ?: 0.0)}" else "支出 ${currency.format(tx.expense ?: 0.0)}"
            val catName = categoryNames[tx.category] ?: tx.category
            "- ${tx.date} | $catName | ${tx.title} | $typeStr"
        }.ifBlank { "- 尚無近期記帳明細" }

        return """
            【當前基準時間】：$todayStr
            【記帳總筆數】：${transactions.size} 筆
            【歷史累計收支】：總收入 ${currency.format(allIncome)} | 總支出 ${currency.format(allExpense)} | 累計結餘 ${currency.format(totalBalance)}
            【本月 ($currentYear/$currentMonth) 收支總計】：
            - 本月總收入：${currency.format(monthIncome)}
            - 本月總支出：${currency.format(monthExpense)}
            - 本月淨結餘：${currency.format(monthBalance)}
            - 最近 7 天支出總計：${currency.format(last7DaysExpense)}
            【本月各類別支出佔比】：
            $catBreakdown
            【本月主要飲食生活品項速查】：
            $mealBreakdown
            【本月完整記帳明細 (${monthTransactions.size} 筆)】：
            $monthTxsList
            【全期最近 30 筆明細】：
            $recentTxs
        """.trimIndent()
    }

    private fun calendarToComparable(cal: Calendar): Long {
        val y = cal.get(Calendar.YEAR).toLong()
        val m = (cal.get(Calendar.MONTH) + 1).toLong()
        val d = cal.get(Calendar.DAY_OF_MONTH).toLong()
        return y * 10000L + m * 100L + d
    }

    private data class TimeWindow(
        val label: String,
        val startComparable: Long,
        val endComparable: Long
    )

    private fun resolveTimeWindow(question: String): TimeWindow {
        val now = Calendar.getInstance()
        val curYear = now.get(Calendar.YEAR)
        val curMonth = now.get(Calendar.MONTH) + 1

        // 1. 指定月份（如「8月」、「11月」、「2026年10月」）
        val monthMatch = Regex("(?:(\\d{4})年)?(\\d{1,2})月").find(question)
        if (monthMatch != null) {
            val y = monthMatch.groupValues[1].toIntOrNull() ?: curYear
            val m = monthMatch.groupValues[2].toIntOrNull()?.coerceIn(1, 12) ?: curMonth
            return TimeWindow(
                label = "${y}年${m}月",
                startComparable = y * 10000L + m * 100L + 1L,
                endComparable = y * 10000L + m * 100L + 31L
            )
        }

        return when {
            question.contains("今天") || question.contains("今日") -> {
                val c = calendarToComparable(now)
                TimeWindow("今日", c, c)
            }
            question.contains("昨天") || question.contains("昨日") -> {
                val yCal = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -1) }
                val c = calendarToComparable(yCal)
                TimeWindow("昨日", c, c)
            }
            question.contains("上週") || question.contains("上星期") || question.contains("上禮拜") -> {
                val endCal = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -7) }
                val startCal = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -13) }
                TimeWindow("上週 (前 7 天)", calendarToComparable(startCal), calendarToComparable(endCal))
            }
            question.contains("本週") || question.contains("這週") || question.contains("這星期") || question.contains("最近7天") || question.contains("近7天") -> {
                val startCal = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -6) }
                TimeWindow("近 7 天", calendarToComparable(startCal), calendarToComparable(now))
            }
            question.contains("上個月") || question.contains("上月") -> {
                val prev = (now.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
                val y = prev.get(Calendar.YEAR)
                val m = prev.get(Calendar.MONTH) + 1
                TimeWindow("上個月 ($y/$m)", y * 10000L + m * 100L + 1L, y * 10000L + m * 100L + 31L)
            }
            question.contains("今年") -> {
                TimeWindow("${curYear}年", curYear * 10000L + 101L, curYear * 10000L + 1231L)
            }
            question.contains("全部") || question.contains("歷史") || question.contains("總共至今") -> {
                TimeWindow("全部歷史", 0L, 99991231L)
            }
            else -> {
                TimeWindow("本月 ($curYear/$curMonth)", curYear * 10000L + curMonth * 100L + 1L, curYear * 10000L + curMonth * 100L + 31L)
            }
        }
    }

    /**
     * 離線本地意圖查帳引擎：
     * 支援時間範圍、品項關鍵字統計、Top 3 最大筆支出、平均消費、與上個月比較，未命中特定條件時回傳本月財務速覽。
     */
    fun buildLocalOfflineAdvice(
        question: String,
        transactions: List<TransactionEntity>,
        currency: AppCurrency,
        hasApiKey: Boolean,
        apiErrorMessage: String? = null,
        customCategories: List<CustomCategory> = emptyList()
    ): String {
        val window = resolveTimeWindow(question)
        val filtered = transactions.filter { tx ->
            val cmp = DateUtils.parseDateToComparable(tx.date)
            cmp in window.startComparable..window.endComparable
        }.sortedWith(compareBy({ DateUtils.parseDateToComparable(it.date) }, { it.id }))

        val categoryNames = buildCategoryNameMap(customCategories)
        val apiKeyNotice = if (!hasApiKey) {
            "\n\n💡 *提示：目前處於離線規則模式。若至「帳號設定」填入 Gemini API Key，即可啟用完整的自然語言深度財務問答與客製化省錢建議！*"
        } else {
            val errorDetail = if (apiErrorMessage != null) " (錯誤詳情: $apiErrorMessage)" else ""
            "\n\n⚠️ *注意：雲端 Gemini 連線失敗或逾時，目前為您降級顯示「離線統計模式」。請檢查網路連線或 API Key 是否有效。$errorDetail*"
        }

        // 1. 偵測是否詢問特定品項（先查常見品項群組，再動態比對歷史 title）
        val itemAliases = linkedMapOf(
            "早餐" to listOf("早餐", "早點", "早午餐"),
            "午餐" to listOf("午餐", "中餐", "便當"),
            "晚餐" to listOf("晚餐", "晚飯", "宵夜"),
            "咖啡" to listOf("咖啡", "拿鐵", "美式"),
            "飲料" to listOf("飲料", "手搖", "奶茶", "紅茶", "綠茶"),
            "加油" to listOf("加油", "汽油", "中油", "台塑"),
            "交通" to listOf("捷運", "公車", "計程車", "uber", "高鐵", "火車", "停車", "加油"),
            "房租" to listOf("房租", "租金")
        )
        val matchedAlias = itemAliases.entries.firstOrNull { (key, _) -> question.contains(key) }
        val dynamicMatchedTitle = if (matchedAlias == null) {
            transactions.map { it.title.trim() }
                .filter { it.length >= 2 }
                .distinct()
                .sortedByDescending { it.length }
                .firstOrNull { question.contains(it, ignoreCase = true) }
        } else null

        if (matchedAlias != null || dynamicMatchedTitle != null) {
            val label = matchedAlias?.key ?: dynamicMatchedTitle!!
            val keywords = matchedAlias?.value ?: listOf(dynamicMatchedTitle!!)
            val matchedTxs = filtered.filter { tx ->
                keywords.any { kw -> tx.title.contains(kw, ignoreCase = true) }
            }
            val totalExp = matchedTxs.sumOf { it.expense ?: 0.0 }
            val totalInc = matchedTxs.sumOf { it.income ?: 0.0 }
            val avgExp = if (matchedTxs.isNotEmpty() && totalExp > 0) totalExp / matchedTxs.size else 0.0

            val details = matchedTxs.takeLast(15).joinToString("\n") { tx ->
                val amt = if ((tx.income ?: 0.0) > 0) "+${currency.format(tx.income ?: 0.0)}" else "-${currency.format(tx.expense ?: 0.0)}"
                "• ${tx.date}｜${tx.title}：$amt"
            }.ifBlank { "• 此期間無符合「$label」的紀錄" }

            return buildString {
                append("⚡ **離線精準查帳｜${window.label}「$label」統計**\n\n")
                append("• **符合筆數**：${matchedTxs.size} 筆\n")
                if (totalExp > 0 || totalInc == 0.0) {
                    append("• **累計支出**：**${currency.format(totalExp)}**\n")
                    if (matchedTxs.isNotEmpty()) {
                        append("• **單筆平均**：${currency.format(avgExp)}\n")
                    }
                }
                if (totalInc > 0) {
                    append("• **累計收入**：**${currency.format(totalInc)}**\n")
                }
                append("\n📋 **明細（依時間順向）**：\n$details")
                append(apiKeyNotice)
            }.trimIndent()
        }

        // 2. 偵測 Top 3 / 最大筆支出查詢
        if (question.contains("最大") || question.contains("最高") || question.contains("最貴") ||
            question.contains("排行") || question.contains("前3") || question.contains("前三") || question.contains("top", ignoreCase = true)
        ) {
            val topExpenses = filtered.filter { (it.expense ?: 0.0) > 0.0 }
                .sortedByDescending { it.expense ?: 0.0 }
                .take(5)
            val lines = topExpenses.mapIndexed { idx, tx ->
                val catName = categoryNames[tx.category] ?: tx.category
                "${idx + 1}. ${tx.date}｜**${tx.title}**（$catName）：**${currency.format(tx.expense ?: 0.0)}**"
            }.joinToString("\n").ifBlank { "此期間尚無支出紀錄。" }

            return "🏆 **離線排行｜${window.label} 最高支出 Top ${topExpenses.size}**\n\n$lines$apiKeyNotice"
        }

        // 3. 偵測與上個月比較
        if (question.contains("比較") || question.contains("對比") || question.contains("上個月") && question.contains("差")) {
            val now = Calendar.getInstance()
            val curYm = String.format(Locale.US, "%04d.%02d", now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1)
            val prevCal = (now.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
            val prevYm = String.format(Locale.US, "%04d.%02d", prevCal.get(Calendar.YEAR), prevCal.get(Calendar.MONTH) + 1)

            val curExp = transactions.filter { DateUtils.parseYearMonth(it.date) == curYm }.sumOf { it.expense ?: 0.0 }
            val prevExp = transactions.filter { DateUtils.parseYearMonth(it.date) == prevYm }.sumOf { it.expense ?: 0.0 }
            val diff = curExp - prevExp
            val diffLabel = when {
                diff > 0 -> "增加 ${currency.format(diff)}"
                diff < 0 -> "節省 ${currency.format(-diff)}"
                else -> "持平"
            }

            return """
                📈 **離線趨勢比較｜本月 vs 上個月**
                
                • **本月 ($curYm) 支出**：**${currency.format(curExp)}**
                • **上月 ($prevYm) 支出**：**${currency.format(prevExp)}**
                • **支出變化**：$diffLabel$apiKeyNotice
            """.trimIndent()
        }

        // 4. 預設：期間財務速覽
        var periodIncome = 0.0
        var periodExpense = 0.0
        val categoryExpense = mutableMapOf<String, Double>()
        for (tx in filtered) {
            val inc = tx.income ?: 0.0
            val exp = tx.expense ?: 0.0
            periodIncome += inc
            periodExpense += exp
            if (exp > 0) {
                categoryExpense[tx.category] = (categoryExpense[tx.category] ?: 0.0) + exp
            }
        }

        val topCategoryEntry = categoryExpense.maxByOrNull { it.value }
        val topCategoryName = topCategoryEntry?.key?.let { categoryNames[it] ?: it } ?: "一般支出"
        val topCategoryAmount = topCategoryEntry?.value ?: 0.0
        val avgPerTx = if (filtered.isNotEmpty() && periodExpense > 0) periodExpense / filtered.count { (it.expense ?: 0.0) > 0 }.coerceAtLeast(1) else 0.0

        return """
            📊 **${window.label} 財務速覽**
            
            • **總支出**：${currency.format(periodExpense)}
            • **總收入**：${currency.format(periodIncome)}
            • **淨結餘**：${currency.format(periodIncome - periodExpense)}
            • **最大支出類別**：$topCategoryName (${currency.format(topCategoryAmount)})
            • **期間筆數 / 平均單筆支出**：${filtered.size} 筆 / ${currency.format(avgPerTx)}
            
            🎯 **理財小叮嚀**：
            1. 建議將固定支出與非必要娛樂支出控制在收入的 50% 以內。
            2. 目前已記錄 ${transactions.size} 筆收支，持續維持記帳是累積財富的最佳起點！
            3. 離線模式也可直接問：「本月早餐多少？」、「最大支出排行」、「比較上個月支出」。$apiKeyNotice
        """.trimIndent()
    }
}
