package com.local.autoledger

import androidx.test.core.app.ApplicationProvider
import com.local.autoledger.assistant.AssistantPeriod
import com.local.autoledger.assistant.AssistantScope
import com.local.autoledger.data.AssetAccount
import com.local.autoledger.data.AssetKind
import com.local.autoledger.data.AssetRepository
import com.local.autoledger.data.Direction
import com.local.autoledger.data.LedgerRepository
import com.local.autoledger.data.TimeFmt
import com.local.autoledger.data.Txn
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AssistantContextTest {
    @Test
    fun eachPeriodUsesTheSameMonthsForTotalsCategoriesAndTrend() {
        LedgerRepository.init(ApplicationProvider.getApplicationContext())
        LedgerRepository.deleteAll()
        val end = YearMonth.of(2025, 2)
        for (offset in listOf(0L, 2L, 5L, 11L, 12L)) {
            LedgerRepository.save(Txn(amountCents = 1000, direction = Direction.EXPENSE,
                categoryKey = "dining", occurredAt = TimeFmt.monthRange(end.minusMonths(offset)).first))
        }

        for ((period, total) in listOf(
            AssistantPeriod.QUARTER to 20,
            AssistantPeriod.HALF_YEAR to 30,
            AssistantPeriod.YEAR to 40
        )) {
            val message = AssistantScope.LEDGER.message("分析期间支出", end, period)
            val start = period.start(end)
            assertTrue(message.contains("${start.atDay(1)} 至 ${end.atEndOfMonth()}"))
            assertTrue(message.contains("支出 ¥$total.00"))
            assertTrue(message.contains("支出分类 饮食：¥$total.00"))
            assertEquals(period.months, message.lineSequence().count { it.matches(Regex("\\d{4}-\\d{2}  收入 .*")) })
            assertEquals(total / 10, message.lineSequence().count { it == "  分类支出 饮食 ¥10.00" })
            assertFalse(message.contains("${start.minusMonths(1)}  收入"))
        }
    }

    @Test
    fun previewContainsOnlyTheSelectedFinancialScope() {
        LedgerRepository.init(ApplicationProvider.getApplicationContext())
        LedgerRepository.deleteAll()
        val question = "分析本月支出"
        val month = YearMonth.now()
        LedgerRepository.save(Txn(amountCents = 1234, direction = Direction.EXPENSE, categoryKey = "dining", merchant = "隐私商户",
            note = "隐私备注", rawText = "原始支付通知"))
        AssetRepository.saveAccount(AssetAccount(name = "隐私账户名", kind = AssetKind.BANK, cents = 987654))
        AssetRepository.calibrate()

        assertEquals(question, AssistantScope.QUESTION.message(question, month))
        val ledger = AssistantScope.LEDGER.message(question, month)
        assertTrue(ledger.contains("¥12.34"))
        assertFalse(ledger.contains("¥9,876.54"))
        assertFalse(ledger.contains("已结算净资产"))
        val assets = AssistantScope.ASSETS.message(question, month)
        assertTrue(assets.contains("已结算净资产 ¥9,876.54"))
        assertTrue(assets.contains("账户快照 1 · 银行卡存款"))
        for (message in listOf(ledger, assets)) {
            for (privateField in listOf("隐私商户", "隐私备注", "原始支付通知", "隐私账户名")) {
                assertFalse(message.contains(privateField))
            }
        }
    }
}
