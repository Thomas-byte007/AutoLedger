package com.local.autoledger.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.local.autoledger.R
import com.local.autoledger.data.Direction
import com.local.autoledger.data.LedgerBus
import com.local.autoledger.data.LedgerRepository
import com.local.autoledger.data.Money
import com.local.autoledger.data.Prefs
import com.local.autoledger.data.TimeFmt
import com.local.autoledger.data.Txn
import com.local.autoledger.databinding.FragmentTransactionsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

/** 明细页：本月概览 + 按天分组的流水 */
class TransactionsFragment : Fragment() {

    private var _binding: FragmentTransactionsBinding? = null
    private val binding get() = _binding!!

    private var ym: YearMonth = YearMonth.now()
    private var filter: Filter = Filter.ALL

    /** 已经画出来的那组微图数据，用来避免每次 onResume 都重播动画 */
    private var sparkKey: String? = null

    /** 顶部微图的一份快照 */
    private data class Spark(
        val daily: List<Long>,
        val elapsed: Int,
        val avgCents: Long,
        val peakCents: Long
    )

    private val adapter = TxnAdapter { txn -> openEditor(txn.id) }
    private val refresh: () -> Unit = { load() }

    enum class Filter(val label: String) {
        ALL("全部"), EXPENSE("支出"), INCOME("收入"), PENDING("待分类")
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTransactionsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter
        binding.recycler.itemAnimator = null

        binding.btnPrevMonth.setOnClickListener {
            ym = ym.minusMonths(1)
            load()
        }
        binding.btnNextMonth.setOnClickListener {
            if (ym < YearMonth.now()) {
                ym = ym.plusMonths(1)
                load()
            }
        }
        binding.fab.setOnClickListener { openEditor(null) }

        val goGrant = View.OnClickListener {
            PermissionsUtil.openNotificationAccessSettings(requireContext())
        }
        binding.btnBannerAction.setOnClickListener(goGrant)
        binding.captureBanner.setOnClickListener(goGrant)

        buildChips()
        load()
    }

    override fun onStart() {
        super.onStart()
        LedgerBus.register(refresh)
    }

    override fun onStop() {
        LedgerBus.unregister(refresh)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置返回时刷新授权提示
        load()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ------------------------------------------------------------------ 逻辑

    private fun buildChips() {
        val ctx = requireContext()
        val bg = AppCompatResources.getColorStateList(ctx, R.color.selector_chip_bg)
        val fg = AppCompatResources.getColorStateList(ctx, R.color.selector_chip_text)
        Filter.entries.forEach { f ->
            val chip = Chip(ctx).apply {
                id = CHIP_ID_BASE + f.ordinal
                text = f.label
                isCheckable = true
                isChecked = f == filter
                // 胶囊化：34dp 高 + 全圆角 + 13sp，比 Material 默认的 32dp 方角 chip 精致一档
                chipMinHeight = 34f * resources.displayMetrics.density
                chipCornerRadius = 17f * resources.displayMetrics.density
                chipStartPadding = 14f * resources.displayMetrics.density
                chipEndPadding = 14f * resources.displayMetrics.density
                chipStrokeWidth = 0f
                isCheckedIconVisible = false
                chipBackgroundColor = bg
                setTextColor(fg)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                setOnClickListener {
                    if (filter != f) {
                        filter = f
                        load()
                    }
                }
            }
            binding.chipGroup.addView(chip)
        }
    }

    private fun load() {
        val month = ym
        val f = filter
        val host = viewLifecycleOwner
        host.lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                val all = LedgerRepository.monthTxns(month)
                val summary = LedgerRepository.monthSummary(month)
                val list = when (f) {
                    Filter.ALL -> all
                    Filter.EXPENSE -> all.filter { it.direction == Direction.EXPENSE }
                    Filter.INCOME -> all.filter { it.direction == Direction.INCOME }
                    Filter.PENDING -> all.filter { it.isPending }
                }
                val spark = sparkOf(month, all, summary.expenseCents)
                Triple(summary, list, spark)
            }
            if (_binding == null) return@launch
            render(data.first, data.second, data.third)
        }
    }

    /** 把当月流水压成「每天支出多少」，给顶部的趋势微图用 */
    private fun sparkOf(month: YearMonth, all: List<Txn>, expenseCents: Long): Spark {
        val days = month.lengthOfMonth()
        val daily = LongArray(days)
        all.forEach { t ->
            if (t.direction != Direction.EXPENSE) return@forEach
            val day = TimeFmt.toDate(t.occurredAt).dayOfMonth
            if (day in 1..days) daily[day - 1] += t.amountCents
        }
        // 往月是整月都过去了；本月只画到今天，剩下的日子留白，让「月还没过完」这件事看得见
        val elapsed =
            if (month == YearMonth.now()) minOf(LocalDate.now().dayOfMonth, days) else days
        return Spark(
            daily = daily.toList(),
            elapsed = elapsed,
            avgCents = if (elapsed > 0) expenseCents / elapsed else 0L,
            peakCents = daily.maxOrNull() ?: 0L
        )
    }

    private fun render(
        summary: com.local.autoledger.data.MonthSummary,
        list: List<Txn>,
        spark: Spark
    ) {
        val ctx = requireContext()
        binding.tvMonth.text = TimeFmt.monthLabel(ym)

        binding.tvExpense.text = ThemeUtil.heroAmount(ctx, Money.yuan(summary.expenseCents))
        binding.tvIncome.text = Money.yuan(summary.incomeCents)
        binding.tvBalance.text = Money.yuan(summary.balanceCents)
        binding.tvBalance.setTextColor(
            ThemeUtil.color(ctx, if (summary.balanceCents < 0) R.color.expense_red else R.color.text_primary)
        )

        // 微图：这个月一分钱没花就整块收起来，别留一个空白的坐标区
        val hasSpend = summary.expenseCents > 0
        binding.sparkline.isVisible = hasSpend
        binding.sparkMeta.isVisible = hasSpend
        if (hasSpend) {
            // 只有金额或月份变了才重新长一次；单纯从编辑页返回不该让柱子重播动画
            val key = "${ym}:${summary.expenseCents}"
            binding.sparkline.setData(spark.daily, spark.elapsed, animate = key != sparkKey)
            sparkKey = key
            binding.tvSparkAvg.text = "日均 ${Money.yuan(spark.avgCents)}"
            binding.tvSparkPeak.text = "单日最高 ${Money.yuan(spark.peakCents)}"
            binding.sparkline.contentDescription =
                "${TimeFmt.monthLabel(ym)}每日支出，最高一天${Money.yuan(spark.peakCents)}"
        }

        binding.btnNextMonth.alpha = if (ym < YearMonth.now()) 1f else 0.4f

        adapter.submit(list)

        val empty = list.isEmpty()
        binding.emptyView.isVisible = empty
        binding.recycler.isVisible = !empty
        if (empty) {
            when (filter) {
                Filter.ALL -> {
                    binding.tvEmptyTitle.text = getString(R.string.empty_title)
                    binding.tvEmptyDesc.text = getString(R.string.empty_desc)
                }
                Filter.PENDING -> {
                    binding.tvEmptyTitle.text = "没有待分类的记录"
                    binding.tvEmptyDesc.text = "所有账目都已经归类完成"
                }
                else -> {
                    binding.tvEmptyTitle.text = "这个月没有${filter.label}记录"
                    binding.tvEmptyDesc.text = "换个筛选条件看看，或者手动记一笔。"
                }
            }
        }

        // 未授权时的引导条
        val needGrant = !PermissionsUtil.hasNotificationAccess(ctx) && !Prefs.dismissOnboard
        binding.captureBanner.isVisible = needGrant
        if (needGrant) {
            binding.tvBanner.text = "开启「读取支付通知」后，微信和支付宝的付款会自动记进来"
        }
    }

    private fun openEditor(id: Long?) {
        val intent = Intent(requireContext(), EditTransactionActivity::class.java)
        if (id != null) intent.putExtra(EditTransactionActivity.EXTRA_ID, id)
        startActivity(intent)
    }

    private companion object {
        const val CHIP_ID_BASE = 1000
    }
}
