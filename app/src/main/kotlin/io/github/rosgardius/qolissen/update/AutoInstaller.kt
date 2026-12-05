package io.github.rosgardius.qolissen.update

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.grakovne.lissen.common.RunningComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Installs a downloaded release on its own once [InstallGate] lets it, else waits: for a player
 * event, a charging and idle window, or the time a waiting rule matures. After a day of waiting
 * it reminds the user once.
 */
@Singleton
class AutoInstaller
  @Inject
  constructor(
    private val manager: UpdateManager,
    private val prefs: UpdatePreferences,
    private val tracker: ListeningTracker,
    private val jobs: UpdateJobs,
    private val notifications: UpdateNotifications,
  ) : RunningComponent {
    private val scope = MainScope()

    /** [recheckInMs]: when a waiting rule matures or the reminder is due. */
    data class Outcome(
      val waiting: Boolean,
      val recheckInMs: Long? = null,
    )

    @OptIn(FlowPreview::class)
    override fun onCreate() {
      scope.launch {
        val downloaded =
          manager.state
            .map { state -> (state.status as? UpdateStatus.Downloaded)?.release?.number to (state.autoCheck && state.autoInstall) }
            .distinctUntilChanged()
            .map { }
        merge(downloaded, tracker.changes)
          .debounce(EVENT_DEBOUNCE_MS)
          .collect { reevaluate() }
      }
    }

    /**
     * Installs now or schedules the next look. Inside the recheck job [inRecheckJob] leaves the
     * next recheck to the job: scheduling its own id would stop it.
     */
    suspend fun reevaluate(
      chargingIdle: Boolean = false,
      inRecheckJob: Boolean = false,
    ): Outcome {
      val downloaded = manager.state.value.status as? UpdateStatus.Downloaded
      if (downloaded == null || !manager.canInstallAutomatically(downloaded.release)) {
        if (manager.state.value.status !is UpdateStatus.Installing) jobs.cancelInstallJobs()
        manager.setDeferred(false)
        return Outcome(waiting = false)
      }

      val snapshot = tracker.snapshot(chargingIdle)
      return when (val decision = InstallGate.decide(snapshot)) {
        GateDecision.Install -> {
          // the install jobs stay: cancelling a running one could freeze the process mid-install
          manager.install(byUser = false)
          Outcome(waiting = false)
        }

        is GateDecision.Wait -> {
          manager.setDeferred(true)
          jobs.scheduleInstallWindow()
          val remindIn = remindWhenLong(downloaded.release)
          val recheckIn =
            listOfNotNull(decision.recheckAt?.minus(snapshot.now), remindIn)
              .minOrNull()
              ?.coerceAtLeast(MIN_RECHECK_MS)
          if (!inRecheckJob) jobs.scheduleRecheck(recheckIn, snapshot.now)
          Outcome(waiting = true, recheckInMs = recheckIn)
        }
      }
    }

    /** Shows "ready to install" after a day of waiting; returns the time left until then. */
    private fun remindWhenLong(release: UpdateRelease): Long? {
      if (prefs.readyNotifiedNumber == release.number) return null
      val readySince = prefs.readySince.takeIf { it > 0L } ?: return null
      val left = readySince + READY_REMINDER_MS - System.currentTimeMillis()
      if (left > 0) return left

      prefs.readyNotifiedNumber = release.number
      notifications.showReadyToInstall(release)
      return null
    }

    companion object {
      private const val EVENT_DEBOUNCE_MS = 1_000L
      private const val MIN_RECHECK_MS = 60_000L
      private const val READY_REMINDER_MS = 24 * 60 * 60 * 1000L
    }
  }
