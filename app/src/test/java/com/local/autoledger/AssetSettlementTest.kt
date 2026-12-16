package com.local.autoledger

import androidx.test.core.app.ApplicationProvider
import com.local.autoledger.data.AssetAccount
import com.local.autoledger.data.AssetFlow
import com.local.autoledger.data.AssetKind
import com.local.autoledger.data.AssetRepository
import com.local.autoledger.data.Direction
import com.local.autoledger.data.LedgerRepository
import com.local.autoledger.data.Settlement
import com.local.autoledger.data.Txn
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AssetSettlementTest {
    private val start = 1_700_000_000_000L
    private val week = Duration.ofDays(7).toMillis()

    @Before
    fun reset() {
        LedgerRepository.init(ApplicationProvider.getApplicationContext())
        LedgerRepository.deleteAll()
        LedgerRepository.save(bill(start - 1, 4_000))
        AssetRepository.saveAccount(AssetAccount(name = "储蓄卡", kind = AssetKind.BANK, cents = 20_000), start)
        AssetRepository.saveAccount(AssetAccount(name = "信用卡", kind = AssetKind.DEBT, cents = 2_000), start)
        AssetRepository.calibrate(start)
    }

    private fun bill(
        at: Long, cents: Long,
        direction: Direction = Direction.EXPENSE,
        flow: AssetFlow = AssetFlow.AUTO,
        raw: String = ""
    ) = Txn(amountCents = cents, direction = direction, categoryKey = "other", occurredAt = at,
        assetFlow = flow, rawText = raw)

    @Test
    fun autoSettlementUsesNetFlowsAndLeavesSnapshotsIntact() {
        AssetRepository.setCycle(7)
        LedgerRepository.save(bill(start + 1, 1_500))
        LedgerRepository.save(bill(start + 2, 500, Direction.INCOME))
        LedgerRepository.save(bill(start + 3, 10_000, raw = "零钱提现"))
        LedgerRepository.save(bill(start + 4, 10_000, Direction.INCOME, AssetFlow.INVESTMENT))
        AssetRepository.addAdjustment(-300, "基金净值回落", start + 5)
        val pending = AssetRepository.overview(start + 10)
        assertEquals(18_000L, pending.settledNet)
        assertEquals(16_700L, pending.estimatedNet)
        assertEquals(-1_300L, pending.difference)
        AssetRepository.settle(now = start + week - 1)
        assertEquals(1, AssetRepository.overview(start + week).history.size)
        AssetRepository.settle(now = start + week + 60)
        AssetRepository.settle(now = start + week + 60)
        val settled = AssetRepository.overview(start + week + 60)
        assertEquals(16_700L, settled.settledNet)
        assertEquals(0L, settled.pendingExpense)
        assertEquals(20_000L, settled.snapshotAssets)
        assertEquals(2_000L, settled.snapshotDebts)
        assertEquals(start + week * 2 + 60, settled.nextAt)
        assertEquals(listOf(Settlement.Kind.AUTO, Settlement.Kind.BASELINE), settled.history.map { it.kind })
    }

    @Test
    fun editsDeletesAndLateBillsAreReconciledOnceAndCalibrationAbsorbsPriorActivity() {
        val edited = LedgerRepository.save(bill(start + 10, 700))
        val deleted = LedgerRepository.save(bill(start + 11, 300))
        AssetRepository.settle(force = true, now = start + 20)
        LedgerRepository.save(checkNotNull(LedgerRepository.byId(edited)).copy(amountCents = 500))
        LedgerRepository.delete(deleted)
        LedgerRepository.save(bill(start + 12, 100))
        AssetRepository.settle(now = start + 30)
        AssetRepository.settle(now = start + 31)
        val corrected = AssetRepository.overview(start + 31)
        assertEquals(17_400L, corrected.settledNet)
        assertEquals(-400L, corrected.history.first().expense)
        assertEquals(1, corrected.history.count { it.kind == Settlement.Kind.CORRECTION })
        assertNull(corrected.nextAt)

        LedgerRepository.save(bill(start + 40, 600))
        AssetRepository.addAdjustment(300, "理财收益", start + 41)
        AssetRepository.saveAccount(corrected.accounts.first().copy(cents = 19_100), start + 49)
        AssetRepository.calibrate(start + 50)
        LedgerRepository.save(bill(start + 45, 400))
        LedgerRepository.save(bill(start + 60, 100))
        AssetRepository.settle(force = true, now = start + 70)
        val recalibrated = AssetRepository.overview(start + 70)
        assertEquals(17_000L, recalibrated.settledNet)
        assertEquals(0L, recalibrated.pendingAdjustment)
        assertEquals(listOf(19_100L, 20_000L), AssetRepository.snapshots(corrected.accounts.first().id).map { it.cents })
    }
}
