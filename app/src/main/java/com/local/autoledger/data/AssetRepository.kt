package com.local.autoledger.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.time.Duration

object AssetRepository {
    private data class State(val baseline: Long, val baselineId: Long, val cutoff: Long, val net: Long, val days: Int) {
        val nextAt get() = days.takeIf { it > 0 }?.let { cutoff + Duration.ofDays(it.toLong()).toMillis() }
    }

    private data class Bill(val id: Long, val at: Long, val amount: Long)
    private data class Delta(val income: Long, val expense: Long) {
        val net get() = income - expense
        operator fun minus(other: Delta) = Delta(income - other.income, expense - other.expense)
    }

    internal fun createSchema(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE txn ADD COLUMN asset_flow TEXT NOT NULL DEFAULT 'AUTO'")
        db.execSQL("CREATE TABLE asset_account (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, kind TEXT NOT NULL, cents INTEGER NOT NULL, at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE asset_snapshot (id INTEGER PRIMARY KEY AUTOINCREMENT, account_id INTEGER NOT NULL, name TEXT NOT NULL, kind TEXT NOT NULL, cents INTEGER NOT NULL, at INTEGER NOT NULL, removed INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX asset_snapshot_account ON asset_snapshot(account_id, id DESC)")
        db.execSQL("CREATE TABLE asset_state (id INTEGER PRIMARY KEY CHECK(id=1), baseline INTEGER NOT NULL, baseline_id INTEGER NOT NULL, cutoff INTEGER NOT NULL, net INTEGER NOT NULL, days INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE asset_applied (txn_id INTEGER PRIMARY KEY, amount INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE asset_history (id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, net INTEGER NOT NULL, income INTEGER NOT NULL, expense INTEGER NOT NULL, adjustment INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE asset_adjustment (id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, cents INTEGER NOT NULL, reason TEXT NOT NULL, applied INTEGER NOT NULL DEFAULT 0)")
    }

    internal fun clear(db: SQLiteDatabase) {
        listOf("asset_account", "asset_snapshot", "asset_state", "asset_applied", "asset_history", "asset_adjustment")
            .forEach { db.delete(it, null, null) }
    }

    fun overview(now: Long = System.currentTimeMillis()): AssetOverview = transaction {
        overview(this, now)
    }

    fun nextAt(): Long? = LedgerRepository.database.state()?.nextAt
    fun isEnabled(): Boolean = LedgerRepository.database.state() != null

    fun saveAccount(account: AssetAccount, now: Long = System.currentTimeMillis()) = transaction {
        require(account.name.isNotBlank() && account.cents >= 0)
        val values = account.values(now)
        val id = if (account.id == 0L) insertOrThrow("asset_account", null, values) else {
            check(update("asset_account", values, "id=?", arrayOf(account.id.toString())) == 1)
            account.id
        }
        recordSnapshot(id, values, removed = false)
    }

    fun removeAccount(id: Long, now: Long = System.currentTimeMillis()) = transaction {
        val account = accounts().firstOrNull { it.id == id } ?: return@transaction
        delete("asset_account", "id=?", arrayOf(id.toString()))
        recordSnapshot(id, account.values(now), removed = true)
    }

    fun snapshots(id: Long): List<AssetAccount> = transaction {
        read("SELECT account_id, name, kind, cents, at FROM asset_snapshot WHERE account_id=? AND removed=0 ORDER BY id DESC", arrayOf(id.toString()), ::account)
    }

    /** The confirmed portfolio absorbs all activity through the calibration time. */
    fun calibrate(now: Long = System.currentTimeMillis()) = transaction {
        val accounts = accounts()
        val old = state()
        require(old != null || accounts.isNotEmpty())
        val net = accounts.sumOf { if (it.kind == AssetKind.DEBT) -it.cents else it.cents }
        val lastId = read("SELECT COALESCE(MAX(id), 0) FROM txn", null) { it.getLong(0) }.single()
        delete("asset_applied", null, null)
        execSQL("UPDATE asset_adjustment SET applied=1 WHERE applied=0 AND at<=?", arrayOf(now))
        insertWithOnConflict("asset_state", null, ContentValues().apply {
            put("id", 1)
            put("baseline", now)
            put("baseline_id", lastId)
            put("cutoff", now)
            put("net", net)
            put("days", old?.days ?: 0)
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        record(now, Settlement.Kind.BASELINE, net)
    }

    fun setCycle(days: Int) = transaction {
        require(days in listOf(0, 7, 15, 30))
        execSQL("UPDATE asset_state SET days=? WHERE id=1", arrayOf(days))
    }

    fun addAdjustment(cents: Long, reason: String, now: Long = System.currentTimeMillis()) = transaction {
        check(state() != null)
        require(cents != 0L && reason.isNotBlank())
        insertOrThrow("asset_adjustment", null, ContentValues().apply {
            put("at", now)
            put("cents", cents)
            put("reason", reason)
        })
    }

    fun settle(force: Boolean = false, now: Long = System.currentTimeMillis()) = transaction {
        reconcile(now, force)
    }

    private fun SQLiteDatabase.reconcile(now: Long, force: Boolean) {
        val state = state() ?: return
        if (now < state.cutoff) return
        val bills = bills(state, now)
        val applied = applied()
        val historical = bills.filter { state.cutoff > state.baseline && it.at <= state.cutoff }
        val historyAmounts = historical.associate { it.id to it.amount }
        val correction = totals(historyAmounts.values) - totals(applied.values)
        val corrected = state.net + correction.net
        if (historyAmounts != applied) {
            updateApplied(applied, historyAmounts)
            execSQL("UPDATE asset_state SET net=? WHERE id=1", arrayOf(corrected))
            if (correction != Delta(0, 0)) record(now, Settlement.Kind.CORRECTION, corrected, correction)
        }
        val due = state.nextAt?.let { now >= it } == true
        if ((!force && !due) || now == state.baseline) return
        val pending = bills.filterNot { it.id in historyAmounts }
        val delta = totals(pending.map { it.amount })
        val (adjustment, count) = pendingAdjustments(now)
        if (!due && pending.isEmpty() && count == 0) return
        val net = corrected + delta.net + adjustment
        updateApplied(emptyMap(), pending.associate { it.id to it.amount })
        execSQL("UPDATE asset_adjustment SET applied=1 WHERE applied=0 AND at<=?", arrayOf(now))
        execSQL("UPDATE asset_state SET cutoff=?, net=? WHERE id=1", arrayOf(now, net))
        record(now, if (force) Settlement.Kind.MANUAL else Settlement.Kind.AUTO, net, delta, adjustment)
    }

    private fun overview(db: SQLiteDatabase, now: Long): AssetOverview = with(db) {
        val accounts = accounts()
        val state = state()
        val bills = state?.let { bills(it, now.coerceAtLeast(it.cutoff)) }.orEmpty()
        val applied = if (state == null) emptyMap() else applied()
        val historical = bills.filter { state != null && state.cutoff > state.baseline && it.at <= state.cutoff }
        val correction = totals(historical.map { it.amount }) - totals(applied.values)
        val pending = totals(bills.filter { state != null && (state.cutoff == state.baseline || it.at > state.cutoff) }.map { it.amount })
        val history = read("SELECT at, kind, net, income, expense, adjustment FROM asset_history ORDER BY id DESC", null) {
            Settlement(it.getLong(0), Settlement.Kind.valueOf(it.getString(1)), it.getLong(2), it.getLong(3), it.getLong(4), it.getLong(5))
        }
        val adjustments = read("SELECT at, cents, reason, applied FROM asset_adjustment ORDER BY id DESC", null) {
            AssetAdjustment(it.getLong(0), it.getLong(1), it.getString(2), it.getInt(3) != 0)
        }
        val lastSnapshot = read("SELECT at FROM asset_snapshot ORDER BY id DESC LIMIT 1", null) { it.getLong(0) }.firstOrNull()
        AssetOverview(
            accounts, accounts.filter { it.kind != AssetKind.DEBT }.sumOf { it.cents },
            accounts.filter { it.kind == AssetKind.DEBT }.sumOf { it.cents },
            state?.let { it.net + correction.net }, pending.income, pending.expense,
            if (state == null) 0 else pendingAdjustments(now).first, state?.days ?: 0, state?.nextAt,
            listOfNotNull(lastSnapshot, history.firstOrNull()?.at, adjustments.firstOrNull()?.at).maxOrNull(), history, adjustments
        )
    }

    private fun SQLiteDatabase.state() = read("SELECT baseline, baseline_id, cutoff, net, days FROM asset_state", null) {
        State(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getInt(4))
    }.firstOrNull()

    private fun SQLiteDatabase.accounts() =
        read("SELECT id, name, kind, cents, at FROM asset_account ORDER BY id", null, ::account)

    private fun account(c: Cursor) =
        AssetAccount(c.getLong(0), c.getString(1), AssetKind.valueOf(c.getString(2)), c.getLong(3), c.getLong(4))

    private fun AssetAccount.values(now: Long) = ContentValues().apply {
        put("name", name)
        put("kind", kind.name)
        put("cents", cents)
        put("at", now)
    }

    private fun SQLiteDatabase.recordSnapshot(id: Long, values: ContentValues, removed: Boolean) {
        insertOrThrow("asset_snapshot", null, ContentValues(values).apply {
            put("account_id", id)
            put("removed", if (removed) 1 else 0)
        })
    }

    private fun SQLiteDatabase.bills(state: State, now: Long): List<Bill> =
        read(
            """SELECT id, occurred_at, amount_cents, direction, asset_flow, merchant, raw_text
               FROM txn WHERE amount_cents>0 AND occurred_at BETWEEN ? AND ?
               AND (occurred_at>? OR id>?)""",
            arrayOf(state.baseline, now, state.baseline, state.baselineId).map(Long::toString).toTypedArray()
        ) { c ->
            val flow = AssetFlow.resolve(AssetFlow.of(c.getString(4)), c.getString(5), c.getString(6))
            Bill(c.getLong(0), c.getLong(1), when (flow) {
                AssetFlow.AUTO, AssetFlow.CASH_FLOW -> if (c.getInt(3) == Direction.INCOME.code) c.getLong(2) else -c.getLong(2)
                else -> 0
            })
        }.filter { it.amount != 0L }

    private fun SQLiteDatabase.applied() =
        read("SELECT txn_id, amount FROM asset_applied", null) { it.getLong(0) to it.getLong(1) }.toMap()

    private fun SQLiteDatabase.updateApplied(old: Map<Long, Long>, current: Map<Long, Long>) {
        (old.keys - current.keys).forEach { delete("asset_applied", "txn_id=?", arrayOf(it.toString())) }
        current.forEach { (id, amount) ->
            if (old[id] != amount) execSQL("INSERT OR REPLACE INTO asset_applied(txn_id, amount) VALUES(?, ?)", arrayOf(id, amount))
        }
    }

    private fun totals(amounts: Collection<Long>): Delta =
        Delta(amounts.sumOf { it.coerceAtLeast(0) }, -amounts.sumOf { it.coerceAtMost(0) })

    private fun SQLiteDatabase.pendingAdjustments(now: Long) =
        read("SELECT COALESCE(SUM(cents), 0), COUNT(*) FROM asset_adjustment WHERE applied=0 AND at<=?", arrayOf(now.toString())) {
            it.getLong(0) to it.getInt(1)
        }.single()

    private fun SQLiteDatabase.record(at: Long, kind: Settlement.Kind, net: Long, delta: Delta = Delta(0, 0), adjustment: Long = 0) {
        execSQL("INSERT INTO asset_history(at, kind, net, income, expense, adjustment) VALUES(?, ?, ?, ?, ?, ?)",
            arrayOf(at, kind.name, net, delta.income, delta.expense, adjustment))
    }

    private fun <T> SQLiteDatabase.read(sql: String, args: Array<String>?, row: (Cursor) -> T): List<T> =
        rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(row(cursor)) } }

    private fun <T> transaction(action: SQLiteDatabase.() -> T): T = LedgerRepository.database.run {
        beginTransaction()
        try {
            action().also { setTransactionSuccessful() }
        } finally {
            endTransaction()
        }
    }
}
