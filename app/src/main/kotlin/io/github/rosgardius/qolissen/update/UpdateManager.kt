package io.github.rosgardius.qolissen.update

import android.content.Context
import android.content.Intent
import androidx.media3.exoplayer.ExoPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.grakovne.lissen.BuildConfig
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** The update state machine: check, download (pause, resume, cancel), install. Main thread. */
@Singleton
class UpdateManager
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val prefs: UpdatePreferences,
    private val source: GitHubReleaseSource,
    private val store: ApkStore,
    private val downloader: ApkDownloader,
    private val verifier: ApkVerifier,
    private val installer: ApkInstaller,
    private val notifications: UpdateNotifications,
    private val jobs: UpdateJobs,
    private val player: ExoPlayer,
  ) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val checkLock = Mutex()
    private var downloadJob: Job? = null

    private val installed = BuildConfig.VERSION_CODE

    private val _state = MutableStateFlow(restore())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val status get() = _state.value.status

    private fun restore(): UpdateState {
      val releases = prefs.releases.sortedByDescending { it.number }
      val latest = releases.firstOrNull { it.number > installed }
      store.clean(keep = latest)
      return UpdateState(
        status = statusOf(latest),
        all = releases,
        installed = installed,
        lastCheckAt = prefs.lastCheckAt,
        autoCheck = prefs.autoCheck,
        autoInstall = prefs.autoInstall,
      )
    }

    /** What the files on disk say about [latest]. */
    private fun statusOf(latest: UpdateRelease?): UpdateStatus =
      when {
        latest == null -> UpdateStatus.Idle

        store.isComplete(latest) -> UpdateStatus.Downloaded(latest)

        store.partBytes(
          latest,
        ) > 0 -> UpdateStatus.Downloading(latest, steppedPercent(store.partBytes(latest), latest.apkSize), paused = true)

        else -> UpdateStatus.Available(latest)
      }

    private fun setStatus(status: UpdateStatus) = _state.update { it.copy(status = status) }

    private val busy: Boolean
      get() = status.let { (it is UpdateStatus.Downloading && !it.paused) || it is UpdateStatus.Installing || it is UpdateStatus.Checking }

    /** A check the user asked for; it runs on even if the screen goes away. */
    fun checkFromUi(): Job = scope.launch { check(byUser = true) }

    /**
     * Asks GitHub for releases. Returns the newest release above the installed one, null when there
     * is none or the check failed. A check younger than [CHECK_CACHE_MS] answers from what it saw:
     * GitHub allows 60 requests an hour from one address without an account, and pressing the
     * button again and again must not use them up.
     */
    suspend fun check(byUser: Boolean): UpdateRelease? =
      checkLock.withLock {
        if (busy) return@withLock _state.value.latest

        val since = prefs.lastCheckAt?.let { System.currentTimeMillis() - it }
        if (since != null && since in 0 until CHECK_CACHE_MS) {
          Timber.d("Update check answered from the check ${since / 1000} s ago")
          val latest = _state.value.latest
          // a failure shown before turns back into what the last check found
          setStatus(statusOf(latest))
          return@withLock latest
        }

        val before = status
        Timber.d("Update check asks GitHub (byUser=$byUser)")
        setStatus(UpdateStatus.Checking)

        try {
          val releases = source.fetch()
          val now = System.currentTimeMillis()
          prefs.releases = releases
          prefs.lastCheckAt = now

          val latest = releases.firstOrNull { it.number > installed }
          withContext(Dispatchers.IO) { store.clean(keep = latest) }
          _state.update { it.copy(status = statusOf(latest), all = releases, lastCheckAt = now) }
          latest
        } catch (e: UpdateException) {
          Timber.w(e, "Update check failed")
          setStatus(if (byUser) UpdateStatus.Failed(UpdateStage.CHECK, e.error, null) else before)
          null
        }
      }

    /** The download the user asked for runs in [UpdateDownloadService] and installs right after. */
    fun startDownload() {
      UpdateDownloadService.start(context)
    }

    /** Downloads and verifies the newest release; true when it is ready to install. */
    suspend fun download(): Boolean {
      val release = _state.value.latest ?: return false
      val running = downloadJob?.takeIf { it.isActive }
      val job = running ?: scope.launch { runDownload(release) }.also { downloadJob = it }
      job.join()
      return (status as? UpdateStatus.Downloaded)?.release == release
    }

    private suspend fun runDownload(release: UpdateRelease) {
      var percent = steppedPercent(store.partBytes(release), release.apkSize)
      setStatus(UpdateStatus.Downloading(release, percent, paused = false))

      try {
        val apk =
          downloader.download(release) { bytes ->
            val stepped = steppedPercent(bytes, release.apkSize)
            if (stepped == percent) return@download
            percent = stepped
            _state.update { state ->
              val current = state.status
              if (current is UpdateStatus.Downloading && current.release == release && !current.paused) {
                state.copy(status = current.copy(percent = stepped))
              } else {
                state
              }
            }
          }

        withContext(Dispatchers.IO) {
          try {
            verifier.verify(apk, release)
          } catch (e: UpdateException) {
            apk.delete()
            throw e
          }
        }

        prefs.readySince = System.currentTimeMillis()
        setStatus(UpdateStatus.Downloaded(release))
      } catch (e: UpdateException) {
        Timber.w(e, "Update download failed")
        setStatus(UpdateStatus.Failed(UpdateStage.DOWNLOAD, e.error, release))
      }
    }

    fun pause() {
      val current = status as? UpdateStatus.Downloading ?: return
      if (current.paused) return
      downloadJob?.cancel()
      setStatus(current.copy(paused = true))
    }

    fun cancel() {
      scope.launch {
        downloadJob?.cancelAndJoin()
        val latest = _state.value.latest
        withContext(Dispatchers.IO) { latest?.let { store.part(it).delete() } }
        setStatus(statusOf(latest))
      }
    }

    fun installFromUi() {
      scope.launch { install(byUser = true) }
    }

    /** Installs the downloaded release. [byUser]: a playing book is paused first and its position synced. */
    suspend fun install(byUser: Boolean) {
      if (status is UpdateStatus.Installing) return
      val release = _state.value.latest ?: return
      if (!store.isComplete(release)) {
        setStatus(statusOf(release))
        return
      }

      if (byUser && player.playWhenReady) {
        player.pause()
        // the pause sends the position to the server
        delay(SYNC_GRACE_MS)
      }

      Timber.d("Installing QoLissen ${release.number} (byUser=$byUser)")
      setStatus(UpdateStatus.Installing(release))
      prefs.installingNumber = release.number
      try {
        installer.install(store.apk(release), release)
      } catch (e: Exception) {
        Timber.e(e, "Unable to start the update install")
        onInstallFailed(release.number, UpdateError.UNKNOWN)
      }
    }

    /** Android wants the user to confirm the install: on screen now, else from a notification. */
    fun onUserActionRequired(
      number: Int,
      confirm: Intent?,
    ) {
      val release = _state.value.latest?.takeIf { it.number == number } ?: return
      if (confirm != null && ListeningTracker.isAppVisible()) {
        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return
      }

      prefs.installingNumber = 0
      prefs.confirmRequiredNumber = number
      setStatus(UpdateStatus.Downloaded(release))
      notifications.showReadyToInstall(release)
      prefs.readyNotifiedNumber = number
    }

    fun onInstalled(number: Int) {
      Timber.d("QoLissen $number is installed")
    }

    fun onInstallFailed(
      number: Int,
      error: UpdateError,
    ) {
      prefs.installingNumber = 0
      val release = _state.value.latest?.takeIf { it.number == number } ?: return
      if (error == UpdateError.SIGNATURE || error == UpdateError.BAD_APK) store.clean()
      setStatus(UpdateStatus.Failed(UpdateStage.INSTALL, error, release))
      if (!ListeningTracker.isAppVisible()) notifications.showFailed(UpdateStage.INSTALL, error)
    }

    /** The automatic install marks the downloaded release as waiting, or not. */
    fun setDeferred(deferred: Boolean) {
      _state.update { state ->
        val current = state.status
        if (current is UpdateStatus.Downloaded &&
          current.deferred != deferred
        ) {
          state.copy(status = current.copy(deferred = deferred))
        } else {
          state
        }
      }
    }

    fun setAutoCheck(enabled: Boolean) {
      prefs.autoCheck = enabled
      _state.update { it.copy(autoCheck = enabled) }
      jobs.schedulePeriodicCheck(enabled)
    }

    fun setAutoInstall(enabled: Boolean) {
      prefs.autoInstall = enabled
      _state.update { it.copy(autoInstall = enabled) }
    }

    /** The automatic install is on and Android lets it go through without the user. */
    fun canInstallAutomatically(release: UpdateRelease): Boolean =
      prefs.autoCheck && prefs.autoInstall && installer.canInstallSilently() && prefs.confirmRequiredNumber != release.number

    /** The hourly background check: download when the install can go on its own, else tell the user once. */
    suspend fun runScheduledCheck() {
      val latest = check(byUser = false) ?: return

      if (!canInstallAutomatically(latest)) {
        notifyAvailableOnce(latest)
        return
      }

      when (val current = status) {
        is UpdateStatus.Downloaded -> return

        // the user paused it: theirs to resume
        is UpdateStatus.Downloading -> if (current.paused) return

        else -> Unit
      }

      // a failed background download is not an error to show: the update is still there;
      // a pause or a cancel is the user's, not a failure
      if (!download() && status is UpdateStatus.Failed) {
        setStatus(statusOf(latest))
        notifyAvailableOnce(latest)
      }
    }

    private fun notifyAvailableOnce(release: UpdateRelease) {
      if (prefs.notifiedNumber == release.number) return
      prefs.notifiedNumber = release.number
      notifications.showAvailable(release)
    }

    companion object {
      private const val SYNC_GRACE_MS = 3_000L
      private const val CHECK_CACHE_MS = 60_000L
    }
  }
