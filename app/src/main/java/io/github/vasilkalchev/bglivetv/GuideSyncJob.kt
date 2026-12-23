package io.github.vasilkalchev.bglivetv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Safety net for the guide: refreshes it twice a day even if neither the app nor the TV's channel
 * app is used, so the TV's guide is not stale when opened. Skips the download when the app or a
 * tune refreshed it recently.
 */
class GuideSyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            // The sync fails on devices without a TV database; the app's own guide still needs the data.
            runCatching { TvChannelSync.sync(applicationContext, updateChannels = false) }
            val ok = GuideStore.refresh(applicationContext)
            HomeRow.update(applicationContext)
            jobFinished(params, !ok)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val JOB_ID = 1001
        private const val PERIOD_MS = 12 * 60 * 60 * 1000L

        /** Schedules the job unless it already is, so the period isn't restarted on every app launch. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, GuideSyncJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true) // survives reboots
                    .build()
            )
        }
    }
}
