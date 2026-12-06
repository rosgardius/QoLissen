package io.github.rosgardius.qolissen.update

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosgardius.qolissen.update.ui.UpdatesActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.grakovne.lissen.R
import org.grakovne.lissen.common.RunningComponent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateNotifications
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
  ) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    @Volatile
    private var channelsReady = false

    fun ensureChannels() {
      if (channelsReady) return

      manager.createNotificationChannel(
        NotificationChannel(
          CHANNEL_AVAILABLE,
          context.getString(R.string.qol_updates_channel_available),
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = context.getString(R.string.qol_updates_channel_available_description) },
      )
      // default importance without sound: Android hides low importance notifications from the lock screen, and an app
      // cannot raise the importance of a channel it created, so the low one is replaced
      manager.createNotificationChannel(
        NotificationChannel(
          CHANNEL_PROGRESS,
          context.getString(R.string.qol_updates_channel_progress),
          NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
          description = context.getString(R.string.qol_updates_channel_progress_description)
          setSound(null, null)
          enableVibration(false)
          setShowBadge(false)
        },
      )
      // Android refuses to delete a channel a foreground service is posting to; it stays then
      runCatching { manager.deleteNotificationChannel(OLD_CHANNEL_PROGRESS) }
      channelsReady = true
    }

    fun showAvailable(release: UpdateRelease) =
      post(
        ID_MESSAGE,
        message(CHANNEL_AVAILABLE)
          .setContentTitle(context.getString(R.string.qol_updates_notification_available_title, release.version))
          .setContentText(context.getString(R.string.qol_updates_notification_available_text))
          .build(),
      )

    fun showReadyToInstall(release: UpdateRelease) =
      post(
        ID_MESSAGE,
        message(CHANNEL_AVAILABLE)
          .setContentTitle(context.getString(R.string.qol_updates_notification_confirm_title))
          .setContentText(context.getString(R.string.qol_updates_notification_confirm_text, release.version))
          .build(),
      )

    fun showInstalled(version: String) =
      post(
        ID_MESSAGE,
        message(CHANNEL_PROGRESS)
          .setContentTitle(context.getString(R.string.qol_updates_notification_installed_title))
          .setContentText(context.getString(R.string.qol_updates_notification_installed_text, version))
          .build(),
      )

    fun showFailed(
      stage: UpdateStage,
      error: UpdateError,
    ) = post(
      ID_FAILED,
      message(CHANNEL_PROGRESS)
        .setContentTitle(context.getString(R.string.qol_updates_notification_failed_title))
        .setContentText(failureText(context, stage, error))
        .build(),
    )

    /** The "new version" and "ready to install" messages go once the updates screen is open. */
    fun cancelMessages() {
      manager.cancel(ID_MESSAGE)
      manager.cancel(ID_FAILED)
    }

    fun cancelProgress() = manager.cancel(ID_PROGRESS)

    fun showProgress(status: UpdateStatus) {
      progress(status)?.let { post(ID_PROGRESS, it) } ?: cancelProgress()
    }

    /** The progress notification of a download or an install, null for other states. */
    fun progress(status: UpdateStatus): Notification? {
      val builder =
        NotificationCompat
          .Builder(context, CHANNEL_PROGRESS)
          .setSmallIcon(R.drawable.ic_downloading)
          .setContentIntent(openUpdates())
          .setOnlyAlertOnce(true)
          .setSilent(true)
          .setShowWhen(false)
          .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
          .setCategory(NotificationCompat.CATEGORY_PROGRESS)

      when (status) {
        is UpdateStatus.Downloading -> {
          val title =
            when (status.paused) {
              true -> R.string.qol_updates_notification_paused_title
              false -> R.string.qol_updates_notification_downloading_title
            }
          builder
            .setContentTitle(context.getString(title, status.release.version))
            .setContentText(context.getString(R.string.qol_updates_notification_progress_text, status.percent))
            .setProgress(100, status.percent, false)
            .setOngoing(!status.paused)

          when (status.paused) {
            true -> {
              builder.addAction(0, context.getString(R.string.qol_updates_notification_action_resume), resumeIntent())
            }

            false -> {
              builder.addAction(
                0,
                context.getString(R.string.qol_updates_notification_action_pause),
                actionIntent(UpdateActionReceiver.ACTION_PAUSE),
              )
            }
          }
          builder.addAction(
            0,
            context.getString(R.string.qol_updates_notification_action_cancel),
            actionIntent(UpdateActionReceiver.ACTION_CANCEL),
          )
        }

        is UpdateStatus.Installing -> {
          builder
            .setContentTitle(context.getString(R.string.qol_updates_notification_installing_title, status.release.version))
            .setProgress(0, 0, true)
            .setOngoing(true)
        }

        else -> {
          return null
        }
      }
      return builder.build()
    }

    private fun message(channel: String) =
      NotificationCompat
        .Builder(context, channel)
        .setSmallIcon(R.drawable.qolissen_ic_update)
        .setContentIntent(openUpdates())
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setAutoCancel(true)

    @SuppressLint("MissingPermission")
    private fun post(
      id: Int,
      notification: Notification,
    ) {
      ensureChannels()
      // without the notification permission Android drops it quietly
      manager.notify(id, notification)
    }

    private fun openUpdates(): PendingIntent =
      PendingIntent.getActivity(
        context,
        0,
        UpdatesActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )

    private fun actionIntent(action: String): PendingIntent =
      PendingIntent.getBroadcast(
        context,
        action.hashCode(),
        Intent(context, UpdateActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )

    // a foreground service may start from a notification action
    private fun resumeIntent(): PendingIntent =
      PendingIntent.getForegroundService(
        context,
        0,
        UpdateDownloadService.intent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )

    companion object {
      const val ID_PROGRESS = 0x51_0001
      private const val ID_MESSAGE = 0x51_0002
      private const val ID_FAILED = 0x51_0003

      private const val CHANNEL_AVAILABLE = "qolissen_updates_available"
      private const val CHANNEL_PROGRESS = "qolissen_updates_downloads"
      private const val OLD_CHANNEL_PROGRESS = "qolissen_updates_progress"
    }
  }

/** Mirrors downloads and installs in the progress notification. */
@Singleton
class ProgressNotifier
  @Inject
  constructor(
    private val manager: UpdateManager,
    private val notifications: UpdateNotifications,
  ) : RunningComponent {
    override fun onCreate() {
      MainScope().launch {
        manager.state.collect { notifications.showProgress(it.status) }
      }
    }
  }

fun failureText(
  context: Context,
  stage: UpdateStage,
  error: UpdateError,
): String {
  val reason =
    context.getString(
      when (error) {
        UpdateError.NO_NETWORK -> R.string.qol_updates_error_no_network
        UpdateError.GITHUB -> R.string.qol_updates_error_github
        UpdateError.RATE_LIMIT -> R.string.qol_updates_error_rate_limit
        UpdateError.STORAGE -> R.string.qol_updates_error_storage
        UpdateError.BAD_APK -> R.string.qol_updates_error_bad_apk
        UpdateError.SIGNATURE -> R.string.qol_updates_error_signature
        UpdateError.INSTALL_CANCELLED -> R.string.qol_updates_error_install_cancelled
        UpdateError.UNKNOWN -> R.string.qol_updates_error_unknown
      },
    )
  val text =
    when (stage) {
      UpdateStage.CHECK -> R.string.qol_updates_status_check_failed
      UpdateStage.DOWNLOAD -> R.string.qol_updates_status_download_failed
      UpdateStage.INSTALL -> R.string.qol_updates_status_install_failed
    }
  return context.getString(text, reason)
}
