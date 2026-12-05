package io.github.rosgardius.qolissen.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.grakovne.lissen.common.RunningComponent
import org.grakovne.lissen.content.cache.persistent.LocalCacheStorage
import org.grakovne.lissen.content.cache.persistent.api.OfflineSessionRepository
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import org.grakovne.lissen.persistence.preferences.SessionPreferences
import org.grakovne.lissen.playback.service.OfflineSessionSyncService
import org.grakovne.lissen.playback.service.SyncStateStore
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** What an upload pass of the job leaves to do. */
enum class UploadOutcome {
  /** Nothing to upload, or nothing a retry would fix: the next new session schedules the job again. */
  DONE,

  /** A transient failure: the job is retried with a backoff. */
  RETRY,

  /** Only the session still being written is left: look again later, it may be complete by then. */
  LATER,
}

fun uploadOutcome(
  retry: Boolean,
  remainingIds: List<String>,
  writtenId: String?,
): UploadOutcome =
  when {
    retry -> UploadOutcome.RETRY
    remainingIds.isEmpty() -> UploadOutcome.DONE
    writtenId != null && remainingIds.all { it == writtenId } -> UploadOutcome.LATER
    else -> UploadOutcome.DONE
  }

/**
 * Uploads offline listening sessions from a job that waits for the network, so a session recorded offline
 * reaches the server even when the app's process is gone by then: Android starts the app for the job.
 * The upstream uploader keeps working while the process lives; the two take turns.
 */
@Singleton
class SessionUploadJobs
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val database: LocalCacheStorage,
    private val sessions: OfflineSessionRepository,
    private val uploader: OfflineSessionSyncService,
    private val syncState: SyncStateStore,
    private val sessionPreferences: SessionPreferences,
    private val libraryPreferences: LibraryPreferences,
  ) : RunningComponent {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val service = ComponentName(context, SessionUploadJobService::class.java)

    // scheduling a job under the id of a running one would stop it
    @Volatile
    private var running = false

    /** Follows the sessions table from the start, and so at every start of the app. */
    override fun onCreate() {
      scope.launch {
        database.invalidationTracker
          .createFlow(TABLE)
          .conflate()
          .collect { runCatching { follow() }.onFailure { Timber.w(it, "Unable to schedule the session upload") } }
      }
    }

    private suspend fun follow() {
      if (running) return

      when (sessions.fetch().isEmpty()) {
        true -> scheduler.cancel(JOB_UPLOAD)
        false -> if (scheduler.getPendingJob(JOB_UPLOAD) == null) schedule(delayMs = 0)
      }
    }

    /** One pass of the job; [finish] must follow. */
    internal suspend fun runJob(): UploadOutcome {
      running = true
      return withContext(Dispatchers.IO) {
        val canUpload = sessionPreferences.authenticatedFlow.first() && !libraryPreferences.isForceCache()
        if (!canUpload) {
          Timber.d("Session upload job: logged out or offline mode, nothing to do")
          return@withContext UploadOutcome.DONE
        }

        val writtenId = syncState.value.localSession?.sessionId
        val retry = uploader.uploadOnceLocked(excluding = writtenId)
        uploadOutcome(retry, sessions.fetch().map { it.id }, writtenId)
          .also { Timber.d("Session upload job: $it") }
      }
    }

    /** After the job reported its end: a later look is scheduled, and the table is followed again. */
    internal fun finish(outcome: UploadOutcome?) {
      if (outcome == UploadOutcome.LATER) schedule(LATER_DELAY_MS)
      running = false
    }

    private fun schedule(delayMs: Long) {
      val job =
        JobInfo
          .Builder(JOB_UPLOAD, service)
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
          .setMinimumLatency(delayMs)
          .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
          .setPersisted(true)
          .build()
      if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) Timber.w("Unable to schedule the session upload job")
    }

    companion object {
      const val JOB_UPLOAD = 0x51_0201

      private const val TABLE = "offline_playback_session"
      private const val LATER_DELAY_MS = 15 * 60 * 1000L
      private const val BACKOFF_MS = 60 * 1000L
    }
  }

@AndroidEntryPoint
class SessionUploadJobService : JobService() {
  @Inject
  lateinit var jobs: SessionUploadJobs

  private val scope = MainScope()
  private var running: Job? = null

  override fun onStartJob(params: JobParameters): Boolean {
    running =
      scope.launch {
        val outcome =
          try {
            jobs.runJob()
          } catch (cancelled: CancellationException) {
            jobs.finish(null)
            throw cancelled
          } catch (error: Exception) {
            Timber.w(error, "Session upload job failed")
            UploadOutcome.RETRY
          }
        running = null
        jobFinished(params, outcome == UploadOutcome.RETRY)
        jobs.finish(outcome)
      }
    return true
  }

  // stopped by Android (the network went away): retry when it allows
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

@Module
@InstallIn(SingletonComponent::class)
interface SessionUploadModule {
  @Binds
  @IntoSet
  fun bindSessionUploadJobs(component: SessionUploadJobs): RunningComponent
}
