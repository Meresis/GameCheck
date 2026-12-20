package com.gamecheck.app.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.gamecheck.app.network.GoogleSheetSyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Service Android natif (JobScheduler) exécutant la synchronisation automatique toutes les 24 heures
 * entre la base de données SQLite interne du téléphone et le Google Sheet partagé.
 */
class PeriodicSyncJobService : JobService() {

  private var syncJob: Job? = null

  override fun onStartJob(params: JobParameters?): Boolean {
    if (!GoogleSheetSyncService.isAutoSync24hEnabled(applicationContext)) {
      jobFinished(params, false)
      return false
    }
    val savedUrl = GoogleSheetSyncService.getSavedUrl(applicationContext)
    if (savedUrl.isBlank()) {
      jobFinished(params, false)
      return false
    }

    syncJob = CoroutineScope(Dispatchers.IO).launch {
      try {
        GoogleSheetSyncService.performSync(applicationContext, savedUrl, mode = "SYNC")
      } finally {
        jobFinished(params, false)
      }
    }
    return true
  }

  override fun onStopJob(params: JobParameters?): Boolean {
    syncJob?.cancel()
    return true
  }

  companion object {
    private const val SYNC_JOB_ID = 24001

    fun scheduleOrCancel24hSync(context: Context, enabled: Boolean) {
      val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
      if (!enabled) {
        scheduler.cancel(SYNC_JOB_ID)
        return
      }

      // Vérifier si le Job est déjà planifié
      val alreadyScheduled = scheduler.allPendingJobs.any { it.id == SYNC_JOB_ID }
      if (alreadyScheduled) return

      val component = ComponentName(context, PeriodicSyncJobService::class.java)
      val jobInfo = JobInfo.Builder(SYNC_JOB_ID, component)
        .setPeriodic(GoogleSheetSyncService.INTERVAL_24H_MS)
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        .setPersisted(true)
        .build()

      scheduler.schedule(jobInfo)
    }
  }
}
