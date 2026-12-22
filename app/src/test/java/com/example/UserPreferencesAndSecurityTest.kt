package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.db.AppDatabase
import com.example.data.model.CustomCategory
import com.example.data.repository.TransactionRepository
import com.example.data.sync.GoogleDriveSyncManager
import com.example.ui.viewmodel.AppCurrency
import com.example.ui.viewmodel.AppStyleTheme
import com.example.ui.viewmodel.LoginMode
import com.example.util.SecureKeyStoreHelper
import com.example.util.UserPreferencesManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UserPreferencesAndSecurityTest {

    @Test
    fun testThemeCategoriesAndGuestModePersistence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs1 = UserPreferencesManager(context)

        // 1. 主題持久化
        prefs1.setStyleTheme(AppStyleTheme.DARK)
        // 2. 訪客模式持久化
        prefs1.setLoginMode(LoginMode.GUEST)
        // 3. 自訂類別持久化
        val customList = CustomCategory.DEFAULT_CATEGORIES + CustomCategory(
            code = "CAT_99999",
            name = "寵物醫療",
            isIncome = false,
            colorHex = "#E91E63"
        )
        prefs1.setCustomCategories(customList)
        // 4. 主頁結餘開關持久化
        prefs1.setShowHomeBalance(false)

        // 模擬冷啟動重新建立管理器
        val prefs2 = UserPreferencesManager(context)
        assertEquals(AppStyleTheme.DARK, prefs2.getStyleTheme())
        assertEquals(LoginMode.GUEST, prefs2.getLoginMode(isGoogleSignedIn = false))
        assertEquals(LoginMode.GOOGLE_USER, prefs2.getLoginMode(isGoogleSignedIn = true))
        assertFalse(prefs2.getShowHomeBalance())

        val restoredCats = prefs2.getCustomCategories()
        assertEquals(customList.size, restoredCats.size)
        val petCat = restoredCats.find { it.code == "CAT_99999" }
        assertEquals("寵物醫療", petCat?.name)
        assertEquals("#E91E63", petCat?.colorHex)
    }

    @Test
    fun testSecureKeyStoreEncryptionAndLegacyMigration() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rawPrefs = context.getSharedPreferences("mymoneykeep_sync_prefs", Context.MODE_PRIVATE)

        // 測試加解密往返
        val encrypted = SecureKeyStoreHelper.encrypt("AIzaSySecretKey999")
        assertTrue(SecureKeyStoreHelper.isEncrypted(encrypted))
        assertNotEquals("AIzaSySecretKey999", encrypted)
        assertEquals("AIzaSySecretKey999", SecureKeyStoreHelper.decrypt(encrypted))

        // 模擬舊版明文儲存，啟動 GoogleDriveSyncManager 後自動無縫遷移為加密格式
        rawPrefs.edit().putString("gemini_api_key", "AIzaSyLegacyPlainKey").commit()
        val syncManager = GoogleDriveSyncManager(context)
        assertEquals("AIzaSyLegacyPlainKey", syncManager.accountState.value.geminiApiKey)

        val migratedStored = rawPrefs.getString("gemini_api_key", "") ?: ""
        assertTrue("應自動遷移為加密儲存格式", SecureKeyStoreHelper.isEncrypted(migratedStored))
        assertEquals("AIzaSyLegacyPlainKey", SecureKeyStoreHelper.decrypt(migratedStored))
    }

    @Test
    fun testBackdatedTransactionRecalculatesChronologicalSubtotals() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = TransactionRepository(db.transactionDao())

            // 先記 12/20 支出 500，再補記 12/05 發薪 50000，再補記 12/10 午餐 120
            repo.insertTransaction("2026/12/20", "聚餐", "C", null, 500.0)
            repo.insertTransaction("2026/12/5", "發薪日", "A", 50000.0, null)
            repo.insertTransaction("2026/12/10", "午餐", "C", null, 120.0)

            val all = repo.allTransactions.first()
            assertEquals(3, all.size)

            assertEquals("2026/12/5", all[0].date)
            assertEquals(1, all[0].itemNo)
            assertEquals(50000.0, all[0].subtotal, 0.001)

            assertEquals("2026/12/10", all[1].date)
            assertEquals(2, all[1].itemNo)
            assertEquals(49880.0, all[1].subtotal, 0.001)

            assertEquals("2026/12/20", all[2].date)
            assertEquals(3, all[2].itemNo)
            assertEquals(49380.0, all[2].subtotal, 0.001)
        } finally {
            db.close()
        }
    }

    @Test
    fun testCurrencyThousandsSeparatorFormatting() {
        assertEquals("NT$47,540", AppCurrency.TWD.format(47540.0))
        assertEquals("-NT$1,200", AppCurrency.TWD.format(-1200.0))
        assertEquals("$1,234.50", AppCurrency.USD.format(1234.5))
        assertEquals("¥12,345", AppCurrency.JPY.format(12345.0))
    }
}
