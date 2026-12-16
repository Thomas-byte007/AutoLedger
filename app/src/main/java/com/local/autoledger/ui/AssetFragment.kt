package com.local.autoledger.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.local.autoledger.R
import com.local.autoledger.data.AssetAccount
import com.local.autoledger.data.AssetKind
import com.local.autoledger.data.AssetOverview
import com.local.autoledger.data.AssetRepository
import com.local.autoledger.data.FinancialAssistantData
import com.local.autoledger.data.LedgerBus
import com.local.autoledger.data.Money
import com.local.autoledger.data.Settlement
import com.local.autoledger.data.TimeFmt
import com.local.autoledger.service.AssetSettlementJob
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AssetFragment : Fragment() {
    private lateinit var content: LinearLayout
    private var hiddenAmounts = false
    private var refreshJob: Job? = null
    private val onLedgerChanged = { if (!isHidden) refresh() }
    private val privacy by lazy { requireContext().getSharedPreferences("asset_display", Context.MODE_PRIVATE) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        hiddenAmounts = privacy.getBoolean("hide_amounts", false)
        content = column(12).apply { setPadding(dp(16), dp(12), dp(16), dp(20)) }
        return ScrollView(requireContext()).apply {
            isFillViewport = true
            addView(content)
        }
    }

    override fun onStart() {
        super.onStart()
        LedgerBus.register(onLedgerChanged)
        if (!isHidden) refresh()
    }

    override fun onStop() {
        LedgerBus.unregister(onLedgerChanged)
        super.onStop()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && view != null) refresh()
    }

    private fun refresh() {
        val app = requireContext().applicationContext
        refreshJob?.cancel()
        refreshJob = task({
            AssetRepository.settle()
            AssetSettlementJob.sync(app)
            AssetRepository.overview()
        }, ::render)
    }

    private fun render(data: AssetOverview) {
        content.removeAllViews()
        val active = data.settledNet != null
        content.addView(LinearLayout(requireContext()).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label("资产", 26, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(button(if (hiddenAmounts) "显示金额" else "隐藏金额", icon = if (hiddenAmounts) R.drawable.ic_asset_eye_off else R.drawable.ic_asset_eye) {
                hiddenAmounts = !hiddenAmounts
                privacy.edit().putBoolean("hide_amounts", hiddenAmounts).apply()
                render(data)
            })
        })
        card().apply {
            addView(label("预计实时净资产", 14, secondary = true))
            addView(label(amount(data.estimatedNet), 34, bold = true).apply {
                setTextColor(color(R.color.brand_primary))
            })
            addView(label(if (active) "根据本地账单和资产调整估算" else "添加账户后建立初始净资产基准", secondary = true))
            if (active) {
                metric("已结算账面净资产", amount(data.settledNet))
                metric("待结算收入", amount(data.pendingIncome))
                metric("待结算支出", amount(data.pendingExpense))
                if (data.pendingAdjustment != 0L) metric("待结算净值调整", amount(data.pendingAdjustment))
            }
            metric("最近更新", data.updatedAt?.let(TimeFmt::detail) ?: "—")
        }
        content.addView(button("AI 财务助手", icon = R.drawable.ic_assistant) {
            startActivity(Intent(requireContext(), FinancialAssistantActivity::class.java))
        })
        if (active) {
            card().apply {
                addView(label("结算", 19, bold = true))
                metric("下次结算", data.nextAt?.let(TimeFmt::detail) ?: "仅手动")
                buttons(
                    button("立即结算", filled = true) { mutate { AssetRepository.settle(force = true) } },
                    button(if (data.days == 0) "结算周期" else "每 ${data.days} 天") { cycle(data.days) }
                )
            }
        }
        card().apply {
            addView(label("账户快照", 19, bold = true))
            metric("人工录入总资产", amount(data.snapshotAssets))
            metric("人工录入总负债", amount(data.snapshotDebts))
            if (active) {
                metric("预计总资产", amount(data.estimatedAssets))
                metric("待核对差额", amount(data.difference))
                addView(label("差额为预计总资产减去账户快照合计", secondary = true))
            }
            data.accounts.forEach { account ->
                addView(button("${account.name}   ${amount(account.cents)}\n${account.kind.label} · ${TimeFmt.detail(account.updatedAt)}") {
                    accountActions(account)
                }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL })
            }
            buttons(
                button("添加账户", filled = !active, icon = R.drawable.ic_asset_add) { editAccount(null) },
                button(if (active) "校准基准" else "启用结算", filled = active) {
                    confirmBaseline(active)
                }.apply { isEnabled = active || data.accounts.isNotEmpty() }
            )
        }
        if (active) card().apply {
            addView(label("净资产走势", 19, bold = true))
            if (!hiddenAmounts && data.history.size >= 2) {
                addView(AssetTrend(requireContext(), data.history.take(30).asReversed()), LinearLayout.LayoutParams(-1, dp(84)))
            }
            data.history.firstOrNull()?.let { metric(it.kind.label, amount(it.net)) }
            buttons(
                button("结算记录") {
                    message("结算记录", data.history.joinToString("\n\n", transform = ::settlementText))
                },
                button("净值调整") { adjustments(data) }
            )
        }
        content.addView(button("本地财务分析") { assistant(YearMonth.now()) })
    }

    private fun cycle(days: Int) {
        val choices = listOf(0, 7, 15, 30)
        dialog("自动结算周期")
            .setSingleChoiceItems(arrayOf("关闭，仅手动结算", "每 7 天", "每 15 天", "每 30 天"), choices.indexOf(days)) { d, index ->
                d.dismiss()
                mutate { AssetRepository.setCycle(choices[index]); AssetRepository.settle() }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun confirmBaseline(active: Boolean) {
        dialog(if (active) "校准净资产基准" else "建立初始基准")
            .setMessage("请确认所有账户已录入当前余额。确认后，以账户快照合计减去负债建立新基准，截至此刻的账单和净值调整视为已包含在余额中。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认余额") { _, _ -> mutate { AssetRepository.calibrate() } }.show()
    }

    private fun accountActions(account: AssetAccount) {
        dialog(account.name).setItems(arrayOf("更新余额或资料", "查看余额快照", "移除账户")) { _, index ->
            when (index) {
                0 -> editAccount(account)
                1 -> task({ AssetRepository.snapshots(account.id) }) { snapshots ->
                    message("余额快照", snapshots.joinToString("\n") { "${TimeFmt.detail(it.updatedAt)}   ${amount(it.cents)}" })
                }
                2 -> dialog("移除「${account.name}」")
                    .setMessage("移除后，账户将从快照合计中扣除。你可在核对全部余额后校准净资产基准。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("移除") { _, _ -> mutate { AssetRepository.removeAccount(account.id) } }.show()
            }
        }.show()
    }

    private fun editAccount(account: AssetAccount?, kind: AssetKind? = account?.kind) {
        if (kind == null) {
            dialog("账户类型").setItems(AssetKind.entries.map { it.label }.toTypedArray()) { _, i ->
                editAccount(account, AssetKind.entries[i])
            }.show()
            return
        }
        val form = column(10).apply { setPadding(dp(24), dp(4), dp(24), dp(4)) }
        val name = input("账户名称", InputType.TYPE_CLASS_TEXT).apply { setText(account?.name ?: kind.label) }
        val balance = input(if (kind == AssetKind.DEBT) "剩余负债（元）" else "当前余额（元）", decimal).apply {
            if (!hiddenAmounts) setText(account?.let { Money.plain(it.cents) }.orEmpty())
        }
        form.addView(name)
        form.addView(balance)
        val d = dialog(if (account == null) "添加${kind.label}" else "更新账户快照")
            .setView(form).setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val cents = parse(balance)
            if (name.text.isBlank()) { name.error = "请输入账户名称"; return@setOnClickListener }
            if (cents == null || cents < 0) { balance.error = "请输入有效金额，最多两位小数"; return@setOnClickListener }
            val updated = AssetAccount(account?.id ?: 0, name.text.toString().trim(), kind, cents)
            d.dismiss()
            mutate { AssetRepository.saveAccount(updated) }
        }
    }

    private fun adjustments(data: AssetOverview) {
        val history = data.adjustments.joinToString("\n\n") {
            val status = if (it.applied) "已计入" else "待结算"
            "${it.reason}\n${TimeFmt.detail(it.at)} · $status · ${amount(it.cents)}"
        }
        dialog("净值调整").setMessage(history.ifEmpty { "添加尚未通过账单或资产校准计入的投资损益等变化。" })
            .setNegativeButton("关闭", null)
            .setPositiveButton("添加调整") { _, _ -> editAdjustment() }.show()
    }

    private fun editAdjustment() {
        val form = column(10).apply { setPadding(dp(24), dp(4), dp(24), dp(4)) }
        val value = input("变动金额（亏损填负数）", decimal or InputType.TYPE_NUMBER_FLAG_SIGNED)
        val reason = input("调整原因", InputType.TYPE_CLASS_TEXT)
        form.addView(value)
        form.addView(reason)
        val d = dialog("添加净值调整").setView(form)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val cents = parse(value)
            if (cents == null || cents == 0L) { value.error = "请输入非零金额，最多两位小数"; return@setOnClickListener }
            if (reason.text.isBlank()) { reason.error = "请输入调整原因"; return@setOnClickListener }
            val description = reason.text.toString().trim()
            d.dismiss()
            mutate { AssetRepository.addAdjustment(cents, description) }
        }
    }

    private fun assistant(month: YearMonth) {
        task({ FinancialAssistantData.query(month) }) { data ->
            val ledger = data.ledger
            val assets = data.assets
            val analysis = buildString {
                appendLine("账本收支  ${TimeFmt.monthLabel(month)}")
                appendLine("收入 ${amount(ledger.incomeCents)} · 支出 ${amount(ledger.expenseCents)}")
                appendLine("共 ${ledger.count} 笔，记账 ${ledger.activeDays} 天")
                ledger.expenseGroups.take(5).forEach { appendLine("${it.group.label} · ${amount(it.amountCents)} · ${it.count} 笔") }
                appendLine("\n近 ${data.spendingTrend.size} 月账本收支")
                data.spendingTrend.forEach { point ->
                    appendLine("${point.yearMonth}  收 ${amount(point.incomeCents)}  支 ${amount(point.expenseCents)}")
                }
                appendLine("\n资产结算")
                appendLine("已结算账面净资产 ${amount(assets.settledNet)}")
                appendLine("待结算收入 ${amount(assets.pendingIncome)} · 支出 ${amount(assets.pendingExpense)}")
                appendLine("待结算净值调整 ${amount(assets.pendingAdjustment)}")
                appendLine("预计实时净资产 ${amount(assets.estimatedNet)}")
                appendLine("待核对差额 ${amount(assets.difference)}")
                appendLine("最近更新 ${assets.updatedAt?.let(TimeFmt::detail) ?: "—"}")
                if (assets.accounts.isNotEmpty()) appendLine("\n人工账户快照")
                assets.accounts.forEach { appendLine("${it.name} · ${amount(it.cents)} · ${TimeFmt.detail(it.updatedAt)}") }
                if (assets.history.isNotEmpty()) appendLine("\n近期净资产走势")
                assets.history.take(6).asReversed().forEach { appendLine("${TimeFmt.detail(it.at)} · ${amount(it.net)}") }
            }
            dialog("本地财务分析").setMessage(analysis.trimEnd()).setPositiveButton("关闭", null)
                .setNeutralButton("上一月") { _, _ -> assistant(month.minusMonths(1)) }
                .apply { if (month < YearMonth.now()) setNegativeButton("下一月") { _, _ -> assistant(month.plusMonths(1)) } }
                .show()
        }
    }

    private fun settlementText(entry: Settlement): String = buildString {
        append("${TimeFmt.detail(entry.at)} · ${entry.kind.label}\n净资产 ${amount(entry.net)}")
        if (entry.kind != Settlement.Kind.BASELINE) {
            append("\n收入 ${amount(entry.income)} · 支出 ${amount(entry.expense)}")
            if (entry.adjustment != 0L) append(" · 净值调整 ${amount(entry.adjustment)}")
        }
    }

    private fun <T> task(work: () -> T, done: (T) -> Unit): Job = viewLifecycleOwner.lifecycleScope.launch {
        try {
            done(withContext(Dispatchers.IO) { work() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("AssetFragment", "Asset operation failed", e)
            Toast.makeText(requireContext(), "资产数据操作失败，请重试", Toast.LENGTH_SHORT).show()
        }
    }

    private fun mutate(work: () -> Unit) {
        task(work) { refresh() }
    }

    private fun amount(cents: Long?) = when {
        cents == null -> "—"
        hiddenAmounts -> "••••"
        else -> Money.yuan(cents)
    }

    private fun dialog(title: String) = MaterialAlertDialogBuilder(requireContext()).setTitle(title)
    private fun message(title: String, text: String) = dialog(title).setMessage(text).setPositiveButton("关闭", null).show()
    private fun color(id: Int) = ContextCompat.getColor(requireContext(), id)
    private fun dp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()
    private val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    private fun parse(input: EditText) = runCatching {
        input.text.toString().replace(',', '.').toBigDecimal().movePointRight(2).longValueExact()
    }.getOrNull()

    private fun input(hint: String, type: Int) = EditText(requireContext()).apply {
        this.hint = hint
        inputType = type
        setSingleLine(true)
    }

    private fun label(text: String, size: Int = 14, bold: Boolean = false, secondary: Boolean = false) =
        TextView(requireContext()).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(color(if (secondary) R.color.text_secondary else R.color.text_primary))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(text: String, filled: Boolean = false, icon: Int? = null, action: () -> Unit) =
        MaterialButton(requireContext(), null, if (filled) com.google.android.material.R.attr.materialButtonStyle
            else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            minHeight = dp(48)
            if (icon != null) {
                setIconResource(icon)
                iconSize = dp(18)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconTint = ColorStateList.valueOf(currentTextColor)
            }
            cornerRadius = dp(14)
            setOnClickListener { action() }
        }

    private fun column(gap: Int) = object : LinearLayout(requireContext()) {
        init { orientation = VERTICAL }
        override fun addView(child: View, index: Int, params: ViewGroup.LayoutParams) {
            val row = LayoutParams(params)
            if (childCount > 0) row.topMargin = dp(gap)
            super.addView(child, index, row)
        }
    }

    private fun card(): LinearLayout {
        val body = column(8).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        content.addView(MaterialCardView(requireContext()).apply { addView(body) })
        return body
    }

    private fun LinearLayout.metric(title: String, value: String) {
        addView(LinearLayout(requireContext()).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, secondary = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(value, bold = true).apply { gravity = Gravity.END })
        })
    }

    private fun LinearLayout.buttons(first: MaterialButton, second: MaterialButton) {
        addView(LinearLayout(requireContext()).apply {
            addView(first, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(second, LinearLayout.LayoutParams(0, -2, 1f))
        })
    }
}

private class AssetTrend(context: Context, private val history: List<Settlement>) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.brand_primary)
        strokeWidth = 2f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val inset = 6f * resources.displayMetrics.density
        val start = history.minOf { it.at }
        val duration = (history.maxOf { it.at } - start).coerceAtLeast(1).toDouble()
        val minimum = history.minOf { it.net }.toDouble()
        val spread = (history.maxOf { it.net }.toDouble() - minimum).coerceAtLeast(1.0)
        fun x(entry: Settlement) = inset + ((entry.at - start) / duration * (width - 2 * inset)).toFloat()
        fun y(entry: Settlement) = height - inset - ((entry.net - minimum) / spread * (height - 2 * inset)).toFloat()
        history.zipWithNext().forEach { (a, b) -> canvas.drawLine(x(a), y(a), x(b), y(b), paint) }
        val last = history.last()
        canvas.drawCircle(x(last), y(last), 2 * paint.strokeWidth, paint)
    }
}
