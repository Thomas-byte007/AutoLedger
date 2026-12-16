package com.local.autoledger.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.util.Log
import com.local.autoledger.data.AssetRepository
import com.local.autoledger.data.LedgerBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AssetSettlementJob : JobService() {
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        running[params.jobId] = CoroutineScope(Dispatchers.Main).launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    AssetRepository.settle()
                    sync(this@AssetSettlementJob, finishingJobId = params.jobId)
                }
            }
            result.exceptionOrNull()?.let { Log.e(TAG, "Asset settlement failed", it) }
            running.remove(params.jobId)
            jobFinished(params, !result.getOrDefault(false))
            if (result.isSuccess) LedgerBus.notifyChanged()
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    companion object {
        private const val TAG = "AssetSettlementJob"
        private val JOB_IDS = listOf(46138, 46139)
        private const val DUE_AT = "due_at"

        @Synchronized
        fun sync(context: Context, finishingJobId: Int? = null): Boolean {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
            val next = AssetRepository.nextAt()
            val candidates = JOB_IDS.filter { it != finishingJobId }
            val pending = candidates.mapNotNull(scheduler::getPendingJob)
            if (next == null) {
                pending.forEach { scheduler.cancel(it.id) }
                return true
            }
            val matching = pending.firstOrNull { it.extras.getLong(DUE_AT) == next }
            if (matching != null) {
                pending.filter { it.id != matching.id }.forEach { scheduler.cancel(it.id) }
                return true
            }
            // Register the successor before finishing the current job, using a different ID.
            val id = pending.firstOrNull()?.id ?: candidates.first()
            val job = JobInfo.Builder(id, ComponentName(context, AssetSettlementJob::class.java))
                .setPersisted(true)
                .setMinimumLatency((next - System.currentTimeMillis()).coerceAtLeast(0))
                .setExtras(PersistableBundle().apply { putLong(DUE_AT, next) })
                .build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "Android did not schedule the next asset settlement")
                return false
            }
            pending.filter { it.id != id }.forEach { scheduler.cancel(it.id) }
            return true
        }
    }
}
