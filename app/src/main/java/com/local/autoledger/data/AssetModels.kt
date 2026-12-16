package com.local.autoledger.data

enum class AssetFlow(val label: String) {
    AUTO("自动识别"),
    CASH_FLOW("计入收支"),
    TRANSFER("本人账户互转"),
    INVESTMENT("投资申购 / 赎回"),
    EXCLUDED("不计入结算");

    companion object {
        fun of(value: String?) = entries.firstOrNull { it.name == value } ?: AUTO

        private val ownTransfer = Regex("本人账户互转|本人账户转账|账户间转账|内部转账|零钱提现|余额提现|提现到银行卡|充值到零钱|零钱充值|余额充值|转入余额宝|转出余额宝|信用卡还款")
        private val investment = Regex("(基金|理财|投资).{0,8}(申购|赎回)|申购成功|赎回成功")
        private val investmentLabels = setOf("申购", "赎回", "基金申购", "基金赎回", "理财申购", "理财赎回")

        fun detect(text: String): AssetFlow = when {
            ownTransfer.containsMatchIn(text) -> TRANSFER
            text.trim() in investmentLabels || investment.containsMatchIn(text) -> INVESTMENT
            else -> AUTO
        }

        internal fun resolve(flow: AssetFlow, merchant: String, rawText: String): AssetFlow =
            flow.takeUnless { it == AUTO }
                ?: sequenceOf(merchant, rawText).map(::detect).firstOrNull { it != AUTO }
                ?: CASH_FLOW
    }
}

enum class AssetKind(val label: String) {
    BANK("银行卡存款"), WECHAT("微信零钱"), ALIPAY("支付宝余额"), CASH("现金"),
    FUND("基金"), INVESTMENT("其他理财"), OTHER("其他资产"), DEBT("负债")
}

data class AssetAccount(
    val id: Long = 0,
    val name: String,
    val kind: AssetKind,
    val cents: Long,
    val updatedAt: Long = 0
)

data class AssetAdjustment(val at: Long, val cents: Long, val reason: String, val applied: Boolean)


data class Settlement(
    val at: Long,
    val kind: Kind,
    val net: Long,
    val income: Long,
    val expense: Long,
    val adjustment: Long
) {
    enum class Kind(val label: String) {
        BASELINE("人工基准"), AUTO("自动结算"), MANUAL("手动结算"), CORRECTION("历史账单修正")
    }
}

data class AssetOverview(
    val accounts: List<AssetAccount>,
    val snapshotAssets: Long,
    val snapshotDebts: Long,
    val settledNet: Long?,
    val pendingIncome: Long,
    val pendingExpense: Long,
    val pendingAdjustment: Long,
    val days: Int,
    val nextAt: Long?,
    val updatedAt: Long?,
    val history: List<Settlement>,
    val adjustments: List<AssetAdjustment>
) {
    val estimatedNet get() = settledNet?.let { it + pendingIncome - pendingExpense + pendingAdjustment }
    val estimatedAssets get() = estimatedNet?.plus(snapshotDebts)
    val difference get() = estimatedAssets?.minus(snapshotAssets)
}
