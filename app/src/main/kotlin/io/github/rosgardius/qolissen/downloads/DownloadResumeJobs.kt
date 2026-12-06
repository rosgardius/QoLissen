package io.github.rosgardius.qolissen.downloads

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.content.LissenMediaProvider
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * After the download service gave up waiting for the server, a job waits for a network, asks the server, and when
 * it answers tells the user that the download can go on: a job may not start the service itself.
 */
@Singleton
class DownloadResumeJobs
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val queue: DownloadQueue,
    private val mediaProvider: LissenMediaProvider,
    private val notices: DownloadNotices,
  ) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    /** [attempt] 0 asks as soon as there is a network; each next one waits longer. */
    fun schedule(attempt: Int) {
      val job =
        JobInfo
          .Builder(JOB_RESUME, ComponentName(context, DownloadResumeJobService::class.java))
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
          .setMinimumLatency(resumeDelayMs(attempt))
          .setPersisted(true)
          .setExtras(PersistableBundle().apply { putInt(EXTRA_ATTEMPT, attempt) })
          .build()

      if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) Timber.w("Unable to schedule the download resume job")
    }

    fun cancel() = scheduler.cancel(JOB_RESUME)

    /** True when the server did not answer: [schedule] the next attempt once the job has finished. */
    internal suspend fun runJob(attempt: Int): Boolean {
      if (queue.userEntries().isEmpty() || queue.paused.value) return false

      // any answer but a failure to reach the server will do: the app sorts out the rest
      val answered =
        mediaProvider.fetchConnectionInfo().fold(
          onSuccess = { true },
          onFailure = { it.code != OperationError.NetworkError && it.code != OperationError.InternalError },
        )

      Timber.d("Download resume job: server answered=$answered, attempt=$attempt")

      if (answered) notices.ready()
      return !answered
    }

    companion object {
      const val JOB_RESUME = 0x51_0301
      internal const val EXTRA_ATTEMPT = "attempt"

      private const val FIRST_DELAY_MS = 15 * 60 * 1000L
      private const val MAX_DELAY_MS = 60 * 60 * 1000L

      /** 0, then 15, 30, 60 min and 60 min on. */
      fun resumeDelayMs(attempt: Int): Long =
        when {
          attempt <= 0 -> 0L
          else -> (FIRST_DELAY_MS shl (attempt - 1).coerceAtMost(2)).coerceAtMost(MAX_DELAY_MS)
        }
    }
  }

@AndroidEntryPoint
class DownloadResumeJobService : JobService() {
  @Inject
  lateinit var jobs: DownloadResumeJobs

  private val scope = MainScope()
  private var running: Job? = null

  override fun onStartJob(params: JobParameters): Boolean {
    val attempt = params.extras.getInt(DownloadResumeJobs.EXTRA_ATTEMPT)

    running =
      scope.launch {
        val again =
          try {
            jobs.runJob(attempt)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            Timber.w(error, "Download resume job failed")
            true
          }
        running = null
        jobFinished(params, false)
        // scheduling under the id of a running job would stop it
        if (again) jobs.schedule(attempt + 1)
      }
    return true
  }

  // stopped by Android (the network went away): ask again when it allows
  override fun onStopJob(params: JobParameters): Boolean {
    running?.cancel()
    running = null
    return true
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }
}
