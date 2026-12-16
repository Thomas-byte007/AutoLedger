package com.local.autoledger.data

import java.time.YearMonth

/** Read-only context for financial analysis. Ledger statistics retain the report's original scope. */
object FinancialAssistantData {
    data class Context(
        val ledger: MonthSummary,
        val spendingTrend: List<MonthPoint>,
        val assets: AssetOverview
    )

    fun query(month: YearMonth = YearMonth.now()): Context = Context(
        LedgerRepository.monthSummary(month),
        LedgerRepository.trend(endMonth = month),
        AssetRepository.overview()
    )

    internal data class PeriodLedger(
        val incomeCents: Long,
        val expenseCents: Long,
        val count: Int,
        val activeDays: Int,
        val incomeGroups: List<GroupStat>,
        val expenseGroups: List<GroupStat>,
        val months: List<MonthPoint>,
        val monthlyExpenseGroups: Map<YearMonth, List<GroupStat>>
    )

    internal data class PeriodContext(
        val from: Long,
        val through: Long,
        val ledger: PeriodLedger,
        val assets: AssetOverview?
    )

    internal fun queryPeriod(
        start: YearMonth, end: YearMonth, includeAssets: Boolean, now: Long = System.currentTimeMillis()
    ): PeriodContext {
        val from = TimeFmt.monthRange(start).first
        val through = minOf(TimeFmt.monthRange(end).last, now)
        return PeriodContext(
            from, through,
            LedgerRepository.assistantPeriodSummary(start, end, from..through),
            if (includeAssets) AssetRepository.overview(now) else null
        )
    }
}
