package com.local.autoledger.ui

import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.local.autoledger.R
import com.local.autoledger.assistant.AssistantPeriod
import com.local.autoledger.assistant.AssistantScope
import com.local.autoledger.assistant.DeepSeekClient
import com.local.autoledger.assistant.DeepSeekKeyStore
import com.local.autoledger.data.TimeFmt
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FinancialAssistantActivity : AppCompatActivity() {
    private val keys by lazy { DeepSeekKeyStore(this) }
    private lateinit var question: TextInputEditText
    private lateinit var status: TextView
    private lateinit var answer: TextView
    private lateinit var responseCard: MaterialCardView
    private lateinit var submit: MaterialButton
    private lateinit var keyButton: MaterialButton
    private lateinit var endMonthButton: MaterialButton
    private lateinit var periodButton: MaterialButton
    private lateinit var periodControls: LinearLayout
    private lateinit var periodDates: TextView
    private lateinit var scopeButton: MaterialButton
    private var scope = AssistantScope.LEDGER
    private var endMonth = YearMonth.now()
    private var period = AssistantPeriod.QUARTER

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = column(16)
        val scroll = ScrollView(this).apply {
            fitsSystemWindows = true
            isFillViewport = true
            addView(page)
        }
        setContentView(scroll)
        page.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(button("返回") { finish() })
            addView(label("AI 财务助手", 23), LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(12)
            })
        })
        val form = column(12)
        page.addView(MaterialCardView(this).apply { addView(form) })
        keyButton = button(if (keys.isConfigured()) "DeepSeek 设置" else "配置 DeepSeek Key", ::configureKey)
        form.addView(keyButton)
        question = TextInputEditText(this).apply {
            hint = "这段时间哪些支出增长最多？"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = Gravity.TOP
            filters = arrayOf(InputFilter.LengthFilter(2_000))
            isSaveEnabled = false
            setBackgroundResource(R.drawable.bg_field)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        form.addView(question)
        scopeButton = button(scope.label, ::selectScope)
        form.addView(scopeButton)
        endMonthButton = button("", ::selectEndMonth)
        periodButton = button("", ::selectPeriod)
        periodControls = LinearLayout(this).apply {
            addView(periodButton, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            addView(endMonthButton, LinearLayout.LayoutParams(0, -2, 1f))
        }
        form.addView(periodControls)
        periodDates = label("", 14)
        form.addView(periodDates)
        updatePeriodControls()
        submit = MaterialButton(this).apply {
            text = "预览并提问"
            setOnClickListener { preview() }
        }
        form.addView(submit)
        status = label("确认预览后，将向 DeepSeek 发送问题和所选数据。", 14)
        form.addView(status)

        val result = column(12)
        answer = label("", 16).apply {
            setTextIsSelectable(true)
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        result.addView(label("DeepSeek 回复", 19))
        result.addView(answer)
        responseCard = MaterialCardView(this).apply {
            visibility = View.GONE
            addView(result)
        }
        page.addView(responseCard)
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) && savedInstanceState == null) configureKey()
    }

    private fun selectScope() {
        dialog("随问题发送的数据")
            .setSingleChoiceItems(AssistantScope.entries.map { it.label }.toTypedArray(), scope.ordinal) { d, index ->
                scope = AssistantScope.entries[index]
                scopeButton.text = scope.label
                updatePeriodControls()
                d.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun selectPeriod() {
        dialog("分析时段").setSingleChoiceItems(
            AssistantPeriod.entries.map { it.label }.toTypedArray(), period.ordinal
        ) { d, index ->
            period = AssistantPeriod.entries[index]
            updatePeriodControls()
            d.dismiss()
        }.setNegativeButton("取消", null).show()
    }

    private fun selectEndMonth() {
        val months = List(24) { YearMonth.now().minusMonths(it.toLong()) }
        dialog("选择截止月份").setSingleChoiceItems(months.map(TimeFmt::monthLabel).toTypedArray(), months.indexOf(endMonth)) { d, index ->
            endMonth = months[index]
            updatePeriodControls()
            d.dismiss()
        }.setNegativeButton("取消", null).show()
    }

    private fun updatePeriodControls() {
        val visibility = if (scope == AssistantScope.QUESTION) View.GONE else View.VISIBLE
        periodControls.visibility = visibility
        periodDates.visibility = visibility
        periodButton.text = "分析 ${period.label}"
        endMonthButton.text = "截至 ${TimeFmt.monthLabel(endMonth)}"
        val lastDay = minOf(endMonth.atEndOfMonth(), java.time.LocalDate.now())
        periodDates.text = "${period.start(endMonth).atDay(1)} 至 $lastDay"
    }

    private fun preview() {
        val asked = question.text?.toString()?.trim().orEmpty()
        if (asked.isEmpty()) {
            question.error = "请输入问题"
            return
        }
        if (!keys.isConfigured()) {
            configureKey()
            return
        }
        val selectedScope = scope
        val selectedMonth = endMonth
        val selectedPeriod = period
        runTask("正在准备预览…", { selectedScope.message(asked, selectedMonth, selectedPeriod) }) { message ->
            status.text = "确认预览后，将向 DeepSeek 发送问题和所选数据。"
            dialog("确认发送给 DeepSeek")
                .setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton("确认发送") { _, _ -> send(message) }
                .show()
        }
    }

    private fun send(message: String) {
        responseCard.visibility = View.GONE
        answer.text = ""
        runTask("正在等待 DeepSeek 回复…", { DeepSeekClient.answer(readKey(), message) }) {
            answer.text = it
            responseCard.visibility = View.VISIBLE
            status.text = "已收到回复"
        }
    }

    private fun configureKey() {
        val input = TextInputEditText(this).apply {
            hint = if (keys.isConfigured()) "输入新 Key，留空可测试已保存的 Key" else "输入 DeepSeek API Key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            filters = arrayOf(InputFilter.LengthFilter(512))
            setSingleLine()
        }
        val connectionStatus = label("", 14).apply { visibility = View.GONE }
        val form = column(16).apply {
            addView(input)
            addView(connectionStatus)
        }
        val configured = keys.isConfigured()
        val builder = dialog("DeepSeek 设置")
            .setView(form)
            .setCancelable(true)
            .setPositiveButton("保存", null)
            .setNeutralButton("测试连接", null)
            .setNegativeButton(if (configured) "清除密钥" else "取消", null)
        val d = builder.show()
        d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val entered = input.text?.toString()?.trim().orEmpty()
            if (!validateKey(entered, input)) return@setOnClickListener
            input.text?.clear()
            d.dismiss()
            runTask("正在保存密钥…", { keys.save(entered) }) { status.text = "密钥已加密保存在本机" }
        }
        val testButton = d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)
        testButton.setOnClickListener {
            val entered = input.text?.toString()?.trim().orEmpty()
            if ((entered.isNotEmpty() || !configured) && !validateKey(entered, input)) return@setOnClickListener
            fun setTesting(testing: Boolean) {
                input.isEnabled = !testing
                testButton.isEnabled = !testing
                d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = !testing
                d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).isEnabled = !testing
            }
            fun complete(message: String) {
                connectionStatus.text = message
                setTesting(false)
            }
            connectionStatus.visibility = View.VISIBLE
            connectionStatus.text = "正在测试连接…"
            setTesting(true)
            runTask("正在测试连接…", { DeepSeekClient.test(entered.ifEmpty(::readKey)) }, onError = ::complete) {
                val message = "DeepSeek 连接成功"
                status.text = message
                complete(message)
            }
        }
        if (configured) d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            d.dismiss()
            dialog("清除本机密钥？").setNegativeButton("取消", null)
                .setPositiveButton("清除") { _, _ ->
                    runTask("正在清除密钥…", { keys.clear() }) { status.text = "本机密钥已清除" }
                }.show()
        }
    }

    private fun validateKey(value: String, input: TextInputEditText): Boolean {
        if (value.isNotEmpty() && value.all { it in '!'..'~' }) return true
        input.error = "请输入有效的 API Key"
        return false
    }

    private fun readKey(): String = try {
        keys.read() ?: throw KeyUnavailable()
    } catch (_: Exception) {
        throw KeyUnavailable()
    }

    private fun <T> runTask(progress: String, work: () -> T, onError: ((String) -> Unit)? = null, onSuccess: (T) -> Unit) {
        val actions = listOf(keyButton, scopeButton, periodButton, endMonthButton, submit)
        actions.forEach { it.isEnabled = false }
        status.text = progress
        lifecycleScope.launch {
            try {
                onSuccess(withContext(Dispatchers.IO) { work() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is KeyUnavailable -> "无法读取密钥，请重新配置 DeepSeek Key。"
                    is SocketTimeoutException -> "连接超时，请稍后重试。"
                    is IOException -> "无法连接 DeepSeek，请检查网络。"
                    is DeepSeekClient.ApiError -> when (e.status) {
                        401, 403 -> "DeepSeek 拒绝了密钥，请检查配置。"
                        402 -> "DeepSeek 账号余额不足。"
                        429 -> "请求过于频繁，请稍后重试。"
                        else -> "DeepSeek 请求失败（HTTP ${e.status}）。"
                    }
                    else -> "操作未完成，请检查配置后重试。"
                }
                status.text = message
                onError?.invoke(message)
            } finally {
                keyButton.text = if (keys.isConfigured()) "DeepSeek 设置" else "配置 DeepSeek Key"
                actions.forEach { it.isEnabled = true }
            }
        }
    }

    private fun dialog(title: String) = MaterialAlertDialogBuilder(this).setTitle(title)
    private fun dp(value: Int) = (resources.displayMetrics.density * value + .5f).toInt()
    private fun column(padding: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val px = dp(padding)
        setPadding(px, px, px, px)
    }
    private fun label(value: String, size: Int) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
    }
    private fun button(value: String, action: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = value
            minHeight = dp(48)
            setOnClickListener { action() }
        }
    private class KeyUnavailable : Exception()

    companion object {
        const val EXTRA_OPEN_SETTINGS = "open_deepseek_settings"
    }
}
