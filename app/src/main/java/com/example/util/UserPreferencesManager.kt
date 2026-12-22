package com.example.util

import android.content.Context
import com.example.data.model.CustomCategory
import com.example.ui.viewmodel.AppCurrency
import com.example.ui.viewmodel.AppLanguage
import com.example.ui.viewmodel.AppStyleTheme
import com.example.ui.viewmodel.LoginMode
import org.json.JSONArray
import org.json.JSONObject

/**
 * 統一管理使用者偏好設定與自訂記帳類別的本機持久化。
 * 同時向下相容既有 `app_preferences` 與 `mymoneykeep_user_prefs`，確保舊版升級資料零遺失。
 */
class UserPreferencesManager(context: Context) {

    private val appPrefs = context.getSharedPreferences(APP_PREFS_NAME, Context.MODE_PRIVATE)
    private val legacyUserPrefs = context.getSharedPreferences(LEGACY_USER_PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        const val APP_PREFS_NAME = "app_preferences"
        const val LEGACY_USER_PREFS_NAME = "mymoneykeep_user_prefs"

        private const val KEY_LANGUAGE = "selected_language_code"
        private const val KEY_CURRENCY = "selected_currency_code"
        private const val KEY_STYLE_THEME = "selected_style_theme_code"
        private const val KEY_SHOW_HOME_BALANCE = "show_home_balance"
        private const val KEY_CUSTOM_CATEGORIES = "custom_categories_json"
        private const val KEY_LOGIN_MODE = "login_mode"
    }

    fun getLanguage(): AppLanguage {
        val code = appPrefs.getString(KEY_LANGUAGE, "zh-TW")
        return AppLanguage.fromCode(code)
    }

    fun setLanguage(language: AppLanguage) {
        appPrefs.edit().putString(KEY_LANGUAGE, language.code).apply()
    }

    fun getCurrency(): AppCurrency {
        val code = appPrefs.getString(KEY_CURRENCY, "TWD") ?: "TWD"
        return AppCurrency.entries.find { it.code.equals(code, ignoreCase = true) } ?: AppCurrency.TWD
    }

    fun setCurrency(currency: AppCurrency) {
        appPrefs.edit().putString(KEY_CURRENCY, currency.code).apply()
    }

    fun getStyleTheme(): AppStyleTheme {
        val code = appPrefs.getString(KEY_STYLE_THEME, AppStyleTheme.LIGHT.code)
        return AppStyleTheme.entries.find { it.code.equals(code, ignoreCase = true) } ?: AppStyleTheme.LIGHT
    }

    fun setStyleTheme(theme: AppStyleTheme) {
        appPrefs.edit().putString(KEY_STYLE_THEME, theme.code).apply()
    }

    fun getShowHomeBalance(): Boolean {
        return if (appPrefs.contains(KEY_SHOW_HOME_BALANCE)) {
            appPrefs.getBoolean(KEY_SHOW_HOME_BALANCE, true)
        } else {
            legacyUserPrefs.getBoolean(KEY_SHOW_HOME_BALANCE, true)
        }
    }

    fun setShowHomeBalance(show: Boolean) {
        appPrefs.edit().putBoolean(KEY_SHOW_HOME_BALANCE, show).apply()
        legacyUserPrefs.edit().putBoolean(KEY_SHOW_HOME_BALANCE, show).apply()
    }

    fun getLoginMode(isGoogleSignedIn: Boolean): LoginMode {
        if (isGoogleSignedIn) return LoginMode.GOOGLE_USER
        val saved = appPrefs.getString(KEY_LOGIN_MODE, null)
        return when (saved) {
            LoginMode.GUEST.name -> LoginMode.GUEST
            LoginMode.GOOGLE_USER.name -> LoginMode.GUEST
            else -> LoginMode.UNSET
        }
    }

    fun setLoginMode(mode: LoginMode) {
        appPrefs.edit().putString(KEY_LOGIN_MODE, mode.name).apply()
    }

    fun getCustomCategories(): List<CustomCategory> {
        val raw = appPrefs.getString(KEY_CUSTOM_CATEGORIES, null)
        if (raw.isNullOrBlank()) return CustomCategory.DEFAULT_CATEGORIES
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<CustomCategory>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val code = obj.optString("code", "").trim()
                val name = obj.optString("name", "").trim()
                if (code.isNotBlank() && name.isNotBlank()) {
                    result.add(
                        CustomCategory(
                            code = code,
                            name = name,
                            isIncome = obj.optBoolean("isIncome", false),
                            colorHex = obj.optString("colorHex", "#2196F3")
                        )
                    )
                }
            }
            if (result.isEmpty()) CustomCategory.DEFAULT_CATEGORIES else result
        } catch (_: Exception) {
            CustomCategory.DEFAULT_CATEGORIES
        }
    }

    fun setCustomCategories(categories: List<CustomCategory>) {
        val arr = JSONArray()
        categories.forEach { cat ->
            arr.put(
                JSONObject().apply {
                    put("code", cat.code)
                    put("name", cat.name)
                    put("isIncome", cat.isIncome)
                    put("colorHex", cat.colorHex)
                }
            )
        }
        appPrefs.edit().putString(KEY_CUSTOM_CATEGORIES, arr.toString()).apply()
    }
}
