package com.local.autoledger.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.local.autoledger.BuildConfig
import com.local.autoledger.R
import com.local.autoledger.capture.AccessWatchdog
import com.local.autoledger.capture.BillImporter
import com.local.autoledger.capture.CaptureLog
import com.local.autoledger.capture.NotifyLink
import com.local.autoledger.capture.PaymentAccessibilityService
import com.local.autoledger.data.Categories
import com.local.autoledger.data.Direction
import com.local.autoledger.data.LedgerBus
import com.local.autoledger.data.LedgerRepository
import com.local.autoledger.data.Prefs
import com.local.autoledger.data.TimeFmt
import com.local.autoledger.databinding.FragmentSettingsBinding
import com.local.autoledger.databinding.RowFoldBinding
import com.local.autoledger.service.KeepAliveService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

/**
 * 我的。
 *
 * 这个页面改过很多轮，每加一个能力就往里加一行，最后变成一屏 12 行长得一模一样的列表，
 * 高频的「记账开关」和不常碰的「隐私说明」混在一起。现在按使用频率重排成四段：
 *
 *   1. 记账方式 —— 自动记账的总开关 + 保活 / 无障碍 / 省电放行 / 重连，低频项收进折叠区；
 *   2. 常用工具 —— 分类、规则、导入、导出，四宫格平铺；
 *   3. 更多     —— 诊断与系统设置类低频项，默认收起；
 *   4. 清空数据 —— 唯一的破坏性操作，单独一张卡放最后。
 *
 * 顶部那块「自动记账运行中 / 已开启」的淡青状态面板已经拿掉了：
 * 开没开，看「读取支付通知」那个开关就知道，同一件事说两遍只会让第一屏更挤。
 * 链路健康度仍然照算，但只作为「运行与排查」里各行副标题的依据。
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private val refresh: () -> Unit = { if (_binding != null) render() }

    /** 通知链路当前健康度，render() 算一次，「运行与排查」的副标题据此生成 */
    private var linkState: NotifyLink.State = NotifyLink.State.OFF

    /**
     * 辅助记账（无障碍）的授权被系统摘掉了。
     *
     * 它和 [linkState] 是两条独立的线：通知那条可能还在跑，但少了读支付页补漏的那一路。
     * 不清后台的机型一般碰不到，小米这类「一键清理」走 force-stop 的 ROM 上很常见 ——
     * 用户看到的表象就是「清了后台以后有些付款就不记了」。
     */
    private var accessLost = false

    /** 程序化回写开关时用来挡掉回调，避免 render 和用户点击互相触发 */
    private var syncingRows = false

    /** 两个折叠分区，状态在横竖屏切换时由下面两个 KEY 兜住 */
    private lateinit var reliableFold: FoldSection
    private lateinit var moreFold: FoldSection

    private val pickFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) doImport(uri)
        }

    private val createFile =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            if (uri != null) doExport(uri)
        }

    /** 待执行的导出类型：CreateDocument 是异步的，回来时靠它决定写什么内容 */
    private var pendingExport: PendingExport? = null

    private sealed class PendingExport {
        class Month(val ym: YearMonth) : PendingExport()
        class Year(val year: Int) : PendingExport()
        object All : PendingExport()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        applyMaxContentWidth()

        reliableFold = FoldSection(
            binding.foldReliable, binding.bodyReliable,
            getString(R.string.fold_title_reliable), itemCount = 4
        )
        moreFold = FoldSection(
            binding.foldMore, binding.bodyMore,
            getString(R.string.fold_title_more), itemCount = 6
        )
        reliableFold.restore(savedInstanceState?.getBoolean(KEY_OPEN_RELIABLE))
        moreFold.restore(savedInstanceState?.getBoolean(KEY_OPEN_MORE))

        setupCaptureRows()
        setupToolTiles()
        setupReliableRows()
        setupMoreRows()
        setupFooter()

        render()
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
        // 只在巡检发现监听异常时请求重绑，避免打开设置页就打断正常连接。
        runCatching { NotifyLink.watchdog(requireContext()) }
        render()
        // 重绑是异步的，给系统一点时间，再刷新一次结论
        binding.root.postDelayed({ if (_binding != null) render() }, 1200L)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::reliableFold.isInitialized) outState.putBoolean(KEY_OPEN_RELIABLE, reliableFold.expanded)
        if (::moreFold.isInitialized) outState.putBoolean(KEY_OPEN_MORE, moreFold.expanded)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ------------------------------------------------------------------ 装配

    /**
     * 大屏适配：手机不限宽（content_max_width = 0dp），平板 / 折叠屏展开后
     * 正文收在一条固定宽度里居中，避免一行文字横跨十几英寸。
     */
    private fun applyMaxContentWidth() {
        val max = resources.getDimensionPixelSize(R.dimen.content_max_width)
        if (max <= 0) return
        val lp = binding.content.layoutParams
        lp.width = max
        binding.content.layoutParams = lp
    }

    private fun setupCaptureRows() {
        val ctx = requireContext()
        SettingsRows.switch(
            ctx, binding.rowCapture, R.drawable.ic_settings_notification,
            getString(R.string.row_capture_title), getString(R.string.row_capture_sub)
        )

        binding.rowCapture.switchView.setOnCheckedChangeListener { _, checked ->
            if (syncingRows) return@setOnCheckedChangeListener
            Prefs.captureEnabled = checked
            render()
            if (checked && !PermissionsUtil.hasNotificationAccess(requireContext())) {
                promptGrant()
            } else if (checked) {
                NotifyLink.watchdog(ctx)
            }
        }
        binding.rowCapture.root.setOnClickListener {
            if (Prefs.captureEnabled && !PermissionsUtil.hasNotificationAccess(ctx)) promptGrant()
            else binding.rowCapture.switchView.toggle()
        }
    }

    private fun setupToolTiles() {
        val ctx = requireContext()
        SettingsRows.tile(
            ctx, binding.tileCategories, R.drawable.ic_grid,
            getString(R.string.tile_categories), getString(R.string.tile_categories_sub, 0)
        )
        SettingsRows.tile(
            ctx, binding.tileRules, R.drawable.ic_settings_rules,
            getString(R.string.tile_rules), getString(R.string.tile_rules_sub, 0)
        )
        SettingsRows.tile(
            ctx, binding.tileImport, R.drawable.ic_settings_import,
            getString(R.string.tile_import), getString(R.string.tile_import_sub)
        )
        SettingsRows.tile(
            ctx, binding.tileExport, R.drawable.ic_settings_export,
            getString(R.string.tile_export), getString(R.string.tile_export_sub)
        )

        binding.tileCategories.root.setOnClickListener {
            startActivity(Intent(ctx, CategoryManageActivity::class.java))
        }
        binding.tileRules.root.setOnClickListener {
            startActivity(Intent(ctx, RulesActivity::class.java))
        }
        binding.tileImport.root.setOnClickListener { pickFile.launch(arrayOf("*/*")) }
        binding.tileExport.root.setOnClickListener { showExportMenu() }
    }

    /** 导出账单：按月 / 按年只出报表汇总，也可选原来的全部流水备份 */
    private fun showExportMenu() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.export_dialog_title)
            .setItems(
                arrayOf(
                    getString(R.string.export_option_month),
                    getString(R.string.export_option_year),
                    getString(R.string.export_option_all)
                )
            ) { _, which ->
                when (which) {
                    0 -> startExportPicker(startInYearMode = false)
                    1 -> startExportPicker(startInYearMode = true)
                    else -> {
                        pendingExport = PendingExport.All
                        createFile.launch("账本导出_${LocalDate.now()}.csv")
                    }
                }
            }
            .show()
    }

    /**
     * 打开周期选择面板选导出范围：选月份出「月度报表」，选年份出「年度报表」。
     * 面板内月 / 年两种口径都能切，选到哪个就按哪个导出。
     */
    private fun startExportPicker(startInYearMode: Boolean) {
        PeriodPickerSheet(
            activity = requireActivity(),
            ym = YearMonth.now(),
            onMonthPicked = { ym ->
                pendingExport = PendingExport.Month(ym)
                createFile.launch("月度报表_${ym.year}-${ym.monthValue}.csv")
            },
            onYearPicked = { year ->
                pendingExport = PendingExport.Year(year)
                createFile.launch("年度报表_$year.csv")
            },
            startInYearMode = startInYearMode
        ).show()
    }

    /** 折叠区里的四行：平时用不上，但一旦漏记就得靠它们排查 */
    private fun setupReliableRows() {
        val ctx = requireContext()
        SettingsRows.switch(
            ctx, binding.rowKeepAlive, R.drawable.ic_settings_stats,
            getString(R.string.keepalive_title), getString(R.string.keepalive_sub)
        )
        SettingsRows.switch(
            ctx, binding.rowAccess, R.drawable.ic_settings_access,
            getString(R.string.access_title), getString(R.string.access_sub)
        )
        SettingsRows.action(
            ctx, binding.rowBattery, R.drawable.ic_settings_battery,
            getString(R.string.battery_title), getString(R.string.battery_sub)
        )
        SettingsRows.action(
            ctx, binding.rowRelink, R.drawable.ic_settings_gear,
            getString(R.string.relink_title), ""
        )

        binding.rowKeepAlive.switchView.setOnCheckedChangeListener { _, checked ->
            if (syncingRows) return@setOnCheckedChangeListener
            Prefs.keepAlive = checked
            if (checked) KeepAliveService.start(ctx) else KeepAliveService.stop(ctx)
            render()
            toast(getString(if (checked) R.string.keepalive_on else R.string.keepalive_off))
        }
        binding.rowAccess.switchView.setOnCheckedChangeListener { _, checked ->
            if (syncingRows) return@setOnCheckedChangeListener
            if (checked && !PermissionsUtil.hasAccessibility(ctx)) {
                // 系统授权是用户亲手开的东西，这里只能把他送过去，不能替他开
                renderRowState()
                promptAccessibilityGrant()
                return@setOnCheckedChangeListener
            }
            Prefs.accessEnabled = checked
            render()
            toast(getString(if (checked) R.string.access_on else R.string.access_off))
        }
        binding.rowAccess.root.setOnClickListener {
            if (Prefs.accessEnabled && !PermissionsUtil.hasAccessibility(ctx)) promptAccessibilityGrant()
            else binding.rowAccess.switchView.toggle()
        }
        binding.rowBattery.root.setOnClickListener {
            PermissionsUtil.requestBatteryUnrestricted(ctx)
        }
        binding.rowRelink.root.setOnClickListener { relink() }
    }

    private fun setupMoreRows() {
        val ctx = requireContext()
        SettingsRows.action(
            ctx, binding.rowStats, R.drawable.ic_settings_stats,
            getString(R.string.row_stats_title), getString(R.string.row_stats_sub)
        )
        SettingsRows.action(
            ctx, binding.rowLog, R.drawable.ic_settings_log,
            getString(R.string.row_log_title), getString(R.string.row_log_sub)
        )
        SettingsRows.action(
            ctx, binding.rowNotifyAccess, R.drawable.ic_settings_gear,
            getString(R.string.row_notify_access_title), getString(R.string.row_notify_access_sub)
        )
        SettingsRows.action(
            ctx, binding.rowPrivacy, R.drawable.ic_settings_privacy,
            getString(R.string.settings_privacy), getString(R.string.row_privacy_sub)
        )
        SettingsRows.action(
            ctx, binding.rowDeepSeek, R.drawable.ic_assistant,
            getString(R.string.row_deepseek_title), getString(R.string.row_deepseek_sub)
        )

        binding.rowStats.root.setOnClickListener { showStats() }
        binding.rowLog.root.setOnClickListener {
            startActivity(Intent(ctx, LogActivity::class.java))
        }
        binding.rowNotifyAccess.root.setOnClickListener {
            PermissionsUtil.openNotificationAccessSettings(ctx)
        }
        binding.rowPrivacy.root.setOnClickListener { showPrivacy() }
        binding.rowDeepSeek.root.setOnClickListener {
            startActivity(Intent(ctx, FinancialAssistantActivity::class.java)
                .putExtra(FinancialAssistantActivity.EXTRA_OPEN_SETTINGS, true))
        }
        SettingsRows.action(ctx, binding.rowAppUpdate, R.drawable.ic_settings_gear,
            "检查更新", "自动检查正式版，支持备用下载通道")
        binding.rowAppUpdate.root.setOnClickListener { (requireActivity() as MainActivity).checkForUpdates() }
    }

    private fun setupFooter() {
        SettingsRows.action(
            requireContext(), binding.rowClear, R.drawable.ic_settings_delete,
            getString(R.string.row_clear_title), getString(R.string.row_clear_sub), danger = true
        )
        binding.rowClear.root.setOnClickListener { confirmClear() }
        binding.tvVersion.text = getString(R.string.mine_version, BuildConfig.VERSION_NAME)
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        if (_binding == null) return
        refreshCaptureState()
        renderRowState()
        loadData()
    }

    /**
     * 算出「通知链路活没活」和「无障碍授权是不是被系统摘了」。
     *
     * 页面上已经没有状态面板来展示这两个结论了，但下面「运行与排查」里
     * 「辅助记账」「重连通知监听」两行的副标题要靠它们：
     * 光看系统授权页都是「已开启」，而链接可能早就静默断了。
     */
    private fun refreshCaptureState() {
        val ctx = requireContext()
        val granted = PermissionsUtil.hasNotificationAccess(ctx)
        val capture = Prefs.captureEnabled
        // lastAccessAt > 0 说明它确实连上过，不属于「从没开过」。
        // 小米一类走 force-stop 的清理会把这个授权一起带走，而通知那条往往还在，
        // 只报「运行中」用户根本发现不了少记。
        accessLost = Prefs.accessEnabled && Prefs.lastAccessAt > 0L &&
            !PermissionsUtil.hasAccessibility(ctx)

        NotifyLink.seed()
        linkState = if (!granted || !capture) {
            NotifyLink.State.OFF
        } else {
            NotifyLink.health(
                now = System.currentTimeMillis(),
                connected = NotifyLink.connected,
                lastNotifyAt = NotifyLink.lastNotifyAt,
                captureEnabled = capture
            )
        }
    }

    private fun renderRowState() {
        val ctx = requireContext()
        syncingRows = true
        try {
            binding.rowCapture.switchView.isChecked = Prefs.captureEnabled
            binding.rowKeepAlive.switchView.isChecked = Prefs.keepAlive
            binding.rowAccess.switchView.isChecked = Prefs.accessEnabled
        } finally {
            syncingRows = false
        }

        binding.rowCapture.tvSub.text = when {
            !Prefs.captureEnabled -> getString(R.string.row_capture_sub)
            !PermissionsUtil.hasNotificationAccess(ctx) -> "系统通知使用权未开启，点击此行授权"
            linkState == NotifyLink.State.DEAD -> "通知监听未连接，正在等待恢复"
            else -> getString(R.string.row_capture_sub)
        }

        // 「系统里开着」和「服务此刻真在跑」必须分开说：
        // force-stop 会把无障碍授权摘掉，也可能只杀进程、授权还在，两种情况的处置完全不同。
        binding.rowAccess.tvSub.text = when {
            // 被系统清理带走授权：说清原因，别让用户以为自己操作错了
            accessLost -> "系统无障碍授权已关闭，点击此行恢复"
            Prefs.accessEnabled && !PermissionsUtil.hasAccessibility(ctx) -> "系统无障碍未授权，点击此行授权"
            else -> AccessWatchdog.describe(
                AccessWatchdog.health(
                    now = System.currentTimeMillis(),
                    granted = PermissionsUtil.hasAccessibility(ctx),
                    running = PaymentAccessibilityService.running,
                    lastConnectedAt = Prefs.lastAccessAt
                )
            ) ?: getString(R.string.access_sub)
        }

        binding.rowRelink.tvSub.text = when (linkState) {
            NotifyLink.State.RUNNING -> NotifyLink.describe(linkState) ?: "监听正常"
            NotifyLink.State.SILENT -> NotifyLink.describe(linkState) ?: "长时间没收到通知"
            NotifyLink.State.DEAD -> NotifyLink.describe(linkState) ?: "监听未连接"
            NotifyLink.State.OFF -> "记账开关或通知使用权未开启"
        }
        binding.rowBattery.tvValue.text = when {
            !PermissionsUtil.isBatteryUnrestricted(ctx) -> getString(R.string.battery_todo)
            // 电池优化放行了、但系统还压着后台活动：这正是「设成无限制还是失效」的典型状态
            PermissionsUtil.isBackgroundRestricted(ctx) -> getString(R.string.battery_bg_restricted)
            else -> getString(R.string.battery_ok)
        }

        // 折叠区的摘要让用户不展开也知道里面开了几个
        val on = listOf(Prefs.keepAlive, Prefs.accessEnabled).count { it }
        reliableFold.summary(
            if (on > 0) getString(R.string.fold_items_on, on)
            else getString(R.string.fold_collapsed, 4)
        )
        moreFold.summary("")
    }

    /** 所有要从库里数出来的数字一次算完，避免开一堆协程来回抖 */
    private fun loadData() {
        viewLifecycleOwner.lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                Snapshot(
                    rules = LedgerRepository.rules().size,
                    logs = CaptureLog.count(),
                    categories = Categories.of(Direction.EXPENSE).size +
                        Categories.of(Direction.INCOME).size
                )
            }
            if (_binding == null) return@launch
            binding.tileRules.tvSub.text = getString(R.string.tile_rules_sub, data.rules)
            binding.tileCategories.tvSub.text =
                getString(R.string.tile_categories_sub, data.categories)
            binding.rowLog.tvValue.text =
                if (data.logs > 0) getString(R.string.mine_count_records, data.logs) else ""
        }
    }

    /** 手动重新连接通知监听 */
    private fun relink() {
        if (!PermissionsUtil.hasNotificationAccess(requireContext())) {
            promptGrant()
            return
        }
        NotifyLink.reconnect(requireContext())
        toast(getString(R.string.relink_done))
        binding.root.postDelayed({ if (_binding != null) render() }, 1500L)
    }

    private fun promptGrant() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("授予通知使用权")
            .setMessage(
                "请在接下来的系统页面里找到「随手记」，打开它的开关。\n\n" +
                    "开启后，微信和支付宝的付款通知会被读取并自动记成一笔账。"
            )
            .setNegativeButton("稍后", null)
            .setPositiveButton("去开启") { _, _ ->
                PermissionsUtil.openNotificationAccessSettings(requireContext())
            }
            .show()
    }

    private fun promptAccessibilityGrant() {
        val ctx = requireContext()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("开启辅助记账")
            .setMessage(
                "需要在系统「无障碍」中打开「随手记 · 辅助记账」。\n\n" +
                    "它只在微信、支付宝的支付成功页读取金额，用于补上没有通知的那一笔；" +
                    "不读取聊天内容与密码输入框，也不联网。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("去开启") { _, _ ->
                Prefs.accessEnabled = true
                render()
                PermissionsUtil.openAccessibilitySettings(ctx)
            }
            .show()
    }

    // ------------------------------------------------------------------ 功能

    private fun doImport(uri: Uri) {
        val ctx = requireContext().applicationContext
        toast("正在解析账单…")
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { BillImporter.import(ctx, uri) }
            LedgerBus.notifyChanged()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(if (result.error == null) "导入完成" else "导入失败")
                .setMessage(
                    if (result.error != null) {
                        result.error
                    } else {
                        "来源：${result.source}\n新增 ${result.added} 笔，跳过重复 ${result.skipped} 笔（共识别 ${result.total} 条）"
                    }
                )
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private fun doExport(uri: Uri) {
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val content = when (val p = pendingExport) {
                        is PendingExport.Month -> LedgerRepository.exportMonthReportCsv(p.ym)
                        is PendingExport.Year -> LedgerRepository.exportYearReportCsv(p.year)
                        else -> LedgerRepository.exportCsv()
                    }
                    pendingExport = null
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } ?: return@runCatching false
                    true
                }.getOrDefault(false)
            }
            toast(if (ok) "导出成功" else "导出失败，请换个目录再试")
        }
    }

    private fun showStats() {
        viewLifecycleOwner.lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                val all = LedgerRepository.recent(1)
                val total = LedgerRepository.count()
                val pending = LedgerRepository.pendingCount()
                val size = requireContext().getDatabasePath("ledger.db")
                    .takeIf { it.exists() }?.length() ?: 0L
                val oldest = LedgerRepository.oldestOccurredAt()
                arrayOf(
                    total.toString(),
                    pending.toString(),
                    oldest?.let { TimeFmt.detail(it) } ?: "—",
                    all.firstOrNull()?.let { TimeFmt.detail(it.occurredAt) } ?: "—",
                    size.toString()
                )
            }
            if (_binding == null) return@launch
            val text = buildString {
                append("累计记录：").append(info[0]).append(" 笔\n")
                append("待分类：").append(info[1]).append(" 笔\n")
                append("最早记录：").append(info[2]).append("\n")
                append("最近记录：").append(info[3]).append("\n")
                append("占用空间：")
                    .append(String.format(java.util.Locale.US, "%.1f", info[4].toLong() / 1024.0))
                    .append(" KB")
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("账本统计")
                .setMessage(text)
                .setPositiveButton("好", null)
                .show()
        }
    }

    private fun showPrivacy() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("隐私说明")
            .setMessage(
                "自动记账、账户快照和周期结算在本机运行。\n\n" +
                    "· 支付通知只用来提取金额、商户和支付方式；\n" +
                    "· 辅助记账（无障碍）默认关闭，开启后也只读取微信 / 支付宝支付成功页上的金额，" +
                    "不读聊天内容、不读密码输入框；\n" +
                    "· AI 财务助手在你确认发送后，将预览中的问题和所选数据发送给 DeepSeek；\n" +
                    "· 检查更新会读取 GitHub 的版本信息；\n" +
                    "· 卸载应用，本机数据即被彻底删除。\n\n" +
                    "如果需要换机或备份，请用「导出账单」生成 CSV 文件自行保管。"
            )
            .setPositiveButton("明白了", null)
            .show()
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("清空全部数据？")
            .setMessage("本机的账目、资产账户、快照和结算记录都会被删除，此操作无法撤销。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认清空") { _, _ ->
                val app = requireContext().applicationContext
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        LedgerRepository.deleteAll()
                        com.local.autoledger.service.AssetSettlementJob.sync(app)
                    }
                    LedgerBus.notifyChanged()
                    render()
                    toast("已清空")
                }
            }
            .show()
    }

    private fun toast(msg: String) {
        if (_binding != null) Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    /** loadData 一次取回的所有数字 */
    private class Snapshot(
        val rules: Int,
        val logs: Int,
        val categories: Int
    )

    /**
     * 一个可折叠分区：表头一行 + 内容若干行。
     *
     * 展开态用箭头旋转表达（0° 朝下、180° 朝上），内容整体 VISIBLE / GONE。
     * 不换成 Dialog或二级页面，是因为这些项要能「一眼看到当前开着几个」，
     * 就地展开比跳转更省事。
     */
    private class FoldSection(
        private val header: RowFoldBinding,
        private val body: LinearLayout,
        label: String,
        private val itemCount: Int
    ) {
        var expanded: Boolean = false
            private set

        init {
            header.tvFoldTitle.text = label
            header.root.setOnClickListener { setExpanded(!expanded) }
            setExpanded(false, animate = false)
        }

        fun setExpanded(value: Boolean, animate: Boolean = true) {
            expanded = value
            val arrow = header.ivFoldArrow
            val angle = if (value) 180f else 0f
            if (animate) {
                arrow.animate().rotation(angle).setDuration(180L).start()
            } else {
                arrow.rotation = angle
            }
            body.isVisible = value
            header.root.contentDescription = if (value) {
                header.root.context.getString(R.string.cd_collapse_section, header.tvFoldTitle.text)
            } else {
                header.root.context.getString(
                    R.string.cd_expand_section, header.tvFoldTitle.text, itemCount
                )
            }
        }

        /** 右侧灰色摘要，不展开也能看出里面的状态 */
        fun summary(text: String) {
            header.tvFoldValue.text = text
        }

        fun restore(saved: Boolean?) = setExpanded(saved == true, animate = false)
    }

    private companion object {
        const val KEY_OPEN_RELIABLE = "fold_reliable_open"
        const val KEY_OPEN_MORE = "fold_more_open"
    }
}
