package io.github.rosgardius.qolissen.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class UpdateJobs
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
  ) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val service = ComponentName(context, UpdateJobService::class.java)

    // when the scheduled recheck fires (elapsed realtime), to skip rescheduling it for nothing
    private var recheckAt: Long? = null

    /** The hourly check; Android stretches it for an app that is rarely used. */
    fun schedulePeriodicCheck(enabled: Boolean) {
      if (!enabled) {
        scheduler.cancel(JOB_CHECK)
        return
      }
      // a job of another interval is replaced
      if (scheduler.getPendingJob(JOB_CHECK)?.intervalMillis == CHECK_INTERVAL_MS) return

      schedule(
        JobInfo
          .Builder(JOB_CHECK, service)
          .setPeriodic(CHECK_INTERVAL_MS)
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
          .setRequiresBatteryNotLow(true)
          .setPersisted(true)
          .build(),
      )
    }

    /** The phone charges and nobody uses it: a window for the automatic install. */
    fun scheduleInstallWindow() {
      if (scheduler.getPendingJob(JOB_INSTALL_WINDOW) != null) return

      schedule(
        JobInfo
          .Builder(JOB_INSTALL_WINDOW, service)
          .setRequiresCharging(true)
          .setRequiresDeviceIdle(true)
          .build(),
      )
    }

    /** Looks at the automatic install again in [delayMs], or never when null. */
    fun scheduleRecheck(
      delayMs: Long?,
      now: Long,
    ) {
      if (delayMs == null) {
        cancelRecheck()
        return
      }
      val at = now + delayMs
      if (recheckAt?.let { abs(it - at) < RECHECK_TOLERANCE_MS } == true && scheduler.getPendingJob(JOB_RECHECK) != null) return

      recheckAt = at
      schedule(
        JobInfo
          .Builder(JOB_RECHECK, service)
          .setMinimumLatency(delayMs)
          .setOverrideDeadline(delayMs + RECHECK_TOLERANCE_MS)
          .build(),
      )
    }

    fun cancelInstallJobs() {
      scheduler.cancel(JOB_INSTALL_WINDOW)
      cancelRecheck()
    }

    private fun cancelRecheck() {
      recheckAt = null
      scheduler.cancel(JOB_RECHECK)
    }

    internal fun forgetRecheck() {
      recheckAt = null
    }

    private fun schedule(job: JobInfo) {
      if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) Timber.w("Unable to schedule update job ${job.id}")
    }

    companion object {
      const val JOB_CHECK = 0x51_0101
      const val JOB_INSTALL_WINDOW = 0x51_0102
      const val JOB_RECHECK = 0x51_0103

      private const val CHECK_INTERVAL_MS = 60 * 60 * 1000L
      private const val RECHECK_TOLERANCE_MS = 60 * 1000L
    }
  }

@AndroidEntryPoint
class UpdateJobService : JobService() {
  @Inject
  lateinit var manager: UpdateManager

  @Inject
  lateinit var autoInstaller: AutoInstaller

  @Inject
  lateinit var jobs: UpdateJobs

  private val scope = MainScope()
  private val running = mutableMapOf<Int, Job>()

  override fun onStartJob(params: JobParameters): Boolean {
    Timber.d("Update job ${params.jobId} started")

    running[params.jobId] =
      scope.launch {
        when (params.jobId) {
          UpdateJobs.JOB_CHECK -> {
            manager.runScheduledCheck()
            finish(params, reschedule = false)
          }

          // still waiting: the same charging and idle window is wanted again
          UpdateJobs.JOB_INSTALL_WINDOW -> {
            val outcome = autoInstaller.reevaluate(chargingIdle = true)
            finish(params, reschedule = outcome.waiting)
          }

          // this job ends before the next one is scheduled under its id
          UpdateJobs.JOB_RECHECK -> {
            jobs.forgetRecheck()
            val outcome = autoInstaller.reevaluate(inRecheckJob = true)
            finish(params, reschedule = false)
            if (outcome.waiting) jobs.scheduleRecheck(outcome.recheckInMs, SystemClock.elapsedRealtime())
          }

          else -> {
            finish(params, reschedule = false)
          }
        }
      }
    return true
  }

  private fun finish(
    params: JobParameters,
    reschedule: Boolean,
  ) {
    running.remove(params.jobId)
    jobFinished(params, reschedule)
  }

  override fun onStopJob(params: JobParameters): Boolean {
    running.remove(params.jobId)?.cancel()
    return params.jobId == UpdateJobs.JOB_CHECK
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }
}
