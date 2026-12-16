package com.local.autoledger

import androidx.test.core.app.ApplicationProvider
import com.local.autoledger.data.Channel
import com.local.autoledger.data.Direction
import com.local.autoledger.data.LedgerRepository
import com.local.autoledger.data.TimeFmt
import com.local.autoledger.data.Txn
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.YearMonth

/**
 * 报表导出（按月 / 按年）：只出报表页的汇总口径，不落逐笔流水。
 *
 * 判据：金额、占比、分类名都在；而逐笔明细才有的「交易对方」列头、
 * 备注字段一律不出现在报表里（花钱最多的对象是报表页自带区块，允许出现商户名）。
 */
@RunWith(RobolectricTestRunner::class)
class ExportReportTest {

    @Before
    fun setUp() {
        LedgerRepository.init(ApplicationProvider.getApplicationContext())
        LedgerRepository.deleteAll()
    }

    private fun save(
        cents: Long,
        categoryKey: String,
        direction: Direction = Direction.EXPENSE
    ) {
        LedgerRepository.save(
            Txn(
                amountCents = cents,
                direction = direction,
                categoryKey = categoryKey,
                merchant = "测试商户",
                note = "备注内容",
                channel = Channel.MANUAL,
                occurredAt = System.currentTimeMillis()
            )
        )
    }

    @Test
    fun `月度报表只含汇总不含逐笔流水`() {
        val now = YearMonth.now()
        save(3000, "dining")
        save(1000, "transport")
        save(5000, "salary", Direction.INCOME)

        val csv = LedgerRepository.exportMonthReportCsv(now)

        // 表头与标题
        assertTrue(csv.contains("月度报表,${TimeFmt.monthLabel(now)}"))
        assertTrue(csv.contains("支出,收入,结余,笔数,待分类,记账天数,日均支出"))
        // 汇总数字（元）：支出 40.00（4000 分），收入 50.00，结余 +10.00
        assertTrue(csv.contains("40.00"))
        assertTrue(csv.contains("50.00"))
        assertTrue(csv.contains("10.00"))
        // 一级类分布：饮食 / 出行都在，餐饮占支出 75.00%
        assertTrue(csv.contains("支出分布"))
        assertTrue(csv.contains("收入来源"))
        assertTrue(csv.contains("饮食"))
        assertTrue(csv.contains("出行"))
        assertTrue(csv.contains("75.00%"))
        // 报表页的「花钱最多的对象」区块也在（含商户名）
        assertTrue(csv.contains("花钱最多的对象"))
        assertTrue(csv.contains("测试商户"))
        // 逐笔明细才有的东西不能出现：明细表头列「交易对方」、备注
        assertFalse(csv.contains("交易对方"))
        assertFalse(csv.contains("备注内容"))
        assertFalse(csv.contains("时间,收支"))
    }

    @Test
    fun `年度报表含全年概况与12个月收支`() {
        val y = YearMonth.now().year
        save(3000, "dining")
        save(1000, "transport")

        val csv = LedgerRepository.exportYearReportCsv(y)

        assertTrue(csv.contains("年度报表,${y}年"))
        assertTrue(csv.contains("支出,收入,结余,笔数,记账天数,月均支出,有账目月份"))
        assertTrue(csv.contains("每月收支"))
        assertTrue(csv.contains("1月,"))
        assertTrue(csv.contains("12月,"))
        assertTrue(csv.contains("40.00"))
        assertTrue(csv.contains("支出分布"))
        assertTrue(csv.contains("年度亮点"))
        assertTrue(csv.contains("花得最多的月份"))
        assertFalse(csv.contains("交易对方"))
        assertFalse(csv.contains("备注内容"))
    }

    @Test
    fun `没有账目的月份导出不崩溃且保留表头`() {
        val csv = LedgerRepository.exportMonthReportCsv(YearMonth.of(2010, 5))
        assertTrue(csv.contains("月度报表,2010年5月"))
        assertTrue(csv.contains("概况"))
        assertTrue(csv.contains("支出分布"))
        assertTrue(csv.contains("0.00"))

        val yearCsv = LedgerRepository.exportYearReportCsv(2010)
        assertTrue(yearCsv.contains("年度报表,2010年"))
        assertTrue(yearCsv.contains("每月收支"))
        assertTrue(yearCsv.contains("年度亮点"))
    }
}
