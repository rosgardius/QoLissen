package io.github.rosgardius.qolissen.update

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.widget.Toast
import androidx.core.app.ServiceCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.rosgardius.qolissen.update.ui.UpdatesActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.grakovne.lissen.BuildConfig
import org.grakovne.lissen.R
import org.grakovne.lissen.common.RunningComponent
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Runs a download the user started, in the foreground, and installs it right after. */
@AndroidEntryPoint
class UpdateDownloadService : Service() {
  @Inject
  lateinit var manager: UpdateManager

  @Inject
  lateinit var notifications: UpdateNotifications

  @Inject
  lateinit var tracker: ListeningTracker

  private val scope = MainScope()
  private var job: Job? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int,
  ): Int {
    val release = manager.state.value.latest
    val foreground = release?.let { notifications.progress(UpdateStatus.Downloading(it, 0, paused = false)) }
    if (foreground == null) {
      stopSelf()
      return START_NOT_STICKY
    }

    notifications.ensureChannels()
    try {
      ServiceCompat.startForeground(this, UpdateNotifications.ID_PROGRESS, foreground, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } catch (e: Exception) {
      Timber.w(e, "Unable to start the update download in the foreground")
      stopSelf()
      return START_NOT_STICKY
    }

    if (job?.isActive != true) {
      job =
        scope.launch {
          val ready = manager.download()
          when {
            // the user asked to install; a book playing behind the app is not paused for it
            ready && (ListeningTracker.isAppVisible() || !tracker.playing.value) -> {
              manager.install(byUser = true)
            }

            !ready && !ListeningTracker.isAppVisible() -> {
              (manager.state.value.status as? UpdateStatus.Failed)?.let { notifications.showFailed(it.stage, it.error) }
            }
          }
          ServiceCompat.stopForeground(this@UpdateDownloadService, ServiceCompat.STOP_FOREGROUND_DETACH)
          // the notification left behind follows the state again
          notifications.showProgress(manager.state.value.status)
          stopSelf()
        }
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  companion object {
    fun intent(context: Context) = Intent(context, UpdateDownloadService::class.java)

    fun start(context: Context) {
      context.startForegroundService(intent(context))
    }
  }
}

/** Pause and Cancel of the progress notification. */
@AndroidEntryPoint
class UpdateActionReceiver : BroadcastReceiver() {
  @Inject
  lateinit var manager: UpdateManager

  override fun onReceive(
    context: Context,
    intent: Intent,
  ) {
    when (intent.action) {
      ACTION_PAUSE -> manager.pause()
      ACTION_CANCEL -> manager.cancel()
    }
  }

  companion object {
    const val ACTION_PAUSE = "io.github.rosgardius.qolissen.update.PAUSE"
    const val ACTION_CANCEL = "io.github.rosgardius.qolissen.update.CANCEL"
  }
}

/** The replaced app tells the user it was updated, if the updater installed it. */
@AndroidEntryPoint
class PackageReplacedReceiver : BroadcastReceiver() {
  @Inject
  lateinit var prefs: UpdatePreferences

  @Inject
  lateinit var notifications: UpdateNotifications

  @Inject
  lateinit var jobs: UpdateJobs

  override fun onReceive(
    context: Context,
    intent: Intent,
  ) {
    if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return

    if (prefs.installingNumber == BuildConfig.VERSION_CODE) {
      notifications.showInstalled(BuildConfig.VERSION_NAME)
    }
    prefs.installingNumber = 0
    prefs.readySince = 0L
    jobs.schedulePeriodicCheck(prefs.autoCheck)
  }
}

/** Notification channels and the hourly check, at every start. */
@Singleton
class UpdateStartup
  @Inject
  constructor(
    private val prefs: UpdatePreferences,
    private val notifications: UpdateNotifications,
    private val jobs: UpdateJobs,
  ) : RunningComponent {
    override fun onCreate() {
      notifications.ensureChannels()
      jobs.schedulePeriodicCheck(prefs.autoCheck)
    }
  }

/**
 * A toast a few seconds after the app comes to the screen, while an update waits: TalkBack reads
 * it and it goes away on its own. At most once in [INTERVAL_MS].
 */
@Singleton
class UpdateReminder
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val manager: UpdateManager,
    private val prefs: UpdatePreferences,
  ) : RunningComponent {
    private val scope = MainScope()
    private var pending: Job? = null

    override fun onCreate() {
      ProcessLifecycleOwner.get().lifecycle.addObserver(
        object : DefaultLifecycleObserver {
          override fun onStart(owner: LifecycleOwner) {
            pending?.cancel()
            pending =
              scope.launch {
                delay(DELAY_MS)
                remind()
              }
          }

          override fun onStop(owner: LifecycleOwner) {
            pending?.cancel()
          }
        },
      )
    }

    private fun remind() {
      val state = manager.state.value
      val release = state.latest ?: return
      if (state.status is UpdateStatus.Downloading || state.status is UpdateStatus.Installing) return
      // the updates screen already says it
      if (UpdatesActivity.visible) return

      val now = System.currentTimeMillis()
      if (now - prefs.lastReminderAt < INTERVAL_MS) return
      prefs.lastReminderAt = now

      Toast.makeText(context, context.getString(R.string.qol_updates_toast_available, release.version), Toast.LENGTH_LONG).show()
    }

    companion object {
      private const val DELAY_MS = 3_000L
      private const val INTERVAL_MS = 2 * 60 * 60 * 1000L
    }
  }

@Module
@InstallIn(SingletonComponent::class)
interface UpdateModule {
  @Binds
  @IntoSet
  fun bindListeningTracker(component: ListeningTracker): RunningComponent

  @Binds
  @IntoSet
  fun bindAutoInstaller(component: AutoInstaller): RunningComponent

  @Binds
  @IntoSet
  fun bindProgressNotifier(component: ProgressNotifier): RunningComponent

  @Binds
  @IntoSet
  fun bindUpdateReminder(component: UpdateReminder): RunningComponent

  @Binds
  @IntoSet
  fun bindUpdateStartup(component: UpdateStartup): RunningComponent
}
