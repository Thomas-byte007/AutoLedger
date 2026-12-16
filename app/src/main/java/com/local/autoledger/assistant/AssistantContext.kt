package com.local.autoledger.assistant

import com.local.autoledger.data.FinancialAssistantData
import com.local.autoledger.data.Money
import com.local.autoledger.data.TimeFmt
import java.time.YearMonth

internal enum class AssistantPeriod(val months: Int, val label: String) {
    QUARTER(3, "3 个月"),
    HALF_YEAR(6, "半年"),
    YEAR(12, "12 个月");

    fun start(end: YearMonth): YearMonth = end.minusMonths((months - 1).toLong())
}

internal enum class AssistantScope(val label: String) {
    QUESTION("仅发送问题"),
    LEDGER("附加账本汇总"),
    ASSETS("附加账本与资产汇总");

    fun message(question: String, end: YearMonth, period: AssistantPeriod = AssistantPeriod.QUARTER): String {
        if (this == QUESTION) return question
        val data = FinancialAssistantData.queryPeriod(period.start(end), end, includeAssets = this == ASSETS)
        val ledger = data.ledger
        return buildString {
            appendLine("问题：$question")
            appendLine()
            appendLine("期间账本汇总（${TimeFmt.toDate(data.from)} 至 ${TimeFmt.toDate(data.through)}）")
            appendLine("收入 ${Money.yuan(ledger.incomeCents)}，支出 ${Money.yuan(ledger.expenseCents)}，共 ${ledger.count} 笔")
            appendLine("结余 ${Money.yuan(ledger.incomeCents - ledger.expenseCents)}，记账天数 ${ledger.activeDays}")
            ledger.expenseGroups.forEach {
                appendLine("支出分类 ${it.group.label}：${Money.yuan(it.amountCents)}，${it.count} 笔")
            }
            ledger.incomeGroups.forEach {
                appendLine("收入分类 ${it.group.label}：${Money.yuan(it.amountCents)}，${it.count} 笔")
            }
            appendLine()
            appendLine("期间逐月收支")
            ledger.months.forEach {
                appendLine("${it.yearMonth}  收入 ${Money.yuan(it.incomeCents)}，支出 ${Money.yuan(it.expenseCents)}")
                val groups = ledger.monthlyExpenseGroups[it.yearMonth].orEmpty()
                if (groups.isNotEmpty()) {
                    appendLine("  分类支出 " + groups.joinToString("，") { group ->
                        "${group.group.label} ${Money.yuan(group.amountCents)}"
                    })
                }
            }
            data.assets?.let { overview ->
                appendLine()
                appendLine("当前资产汇总（人工快照与本地估算，独立于所选账本期间）")
                appendLine("人工录入总资产 ${Money.yuan(overview.snapshotAssets)}，总负债 ${Money.yuan(overview.snapshotDebts)}")
                appendLine("已结算净资产 ${overview.settledNet?.let(Money::yuan) ?: "未建立基准"}")
                if (overview.settledNet != null) {
                    appendLine("待结算收入 ${Money.yuan(overview.pendingIncome)}，支出 ${Money.yuan(overview.pendingExpense)}")
                    appendLine("待结算净值调整 ${Money.yuan(overview.pendingAdjustment)}")
                    appendLine("预计实时净资产 ${overview.estimatedNet?.let(Money::yuan)}")
                    appendLine("待核对差额 ${overview.difference?.let(Money::yuan)}")
                }
                appendLine("资产数据最近更新 ${overview.updatedAt?.let(TimeFmt::detail) ?: "暂无"}")
                overview.accounts.forEachIndexed { index, account ->
                    appendLine("账户快照 ${index + 1} · ${account.kind.label} · ${Money.yuan(account.cents)} · ${TimeFmt.detail(account.updatedAt)}")
                }
                val history = overview.history.filter { it.at in data.from..data.through }
                    .distinctBy { YearMonth.from(TimeFmt.toDate(it.at)) }.asReversed()
                val opening = overview.history.firstOrNull { it.at < data.from }
                opening?.let {
                    appendLine("起始日前最近净资产记录 · ${TimeFmt.detail(it.at)} · ${Money.yuan(it.net)}")
                }
                history.forEach {
                    appendLine("期间净资产 · ${TimeFmt.detail(it.at)} · ${it.kind.label} · ${Money.yuan(it.net)}")
                }
            }
        }.trimEnd()
    }
}
