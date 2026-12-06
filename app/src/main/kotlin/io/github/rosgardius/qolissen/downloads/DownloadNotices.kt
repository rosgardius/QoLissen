package io.github.rosgardius.qolissen.downloads

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import org.grakovne.lissen.R
import org.grakovne.lissen.common.NetworkService
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.ContentCachingNotificationService.Companion.NOTIFICATION_ID
import javax.inject.Inject
import javax.inject.Singleton

/** The download notification while downloads wait, after they stopped, and when they can go on. */
@Singleton
class DownloadNotices
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val network: NetworkService,
    private val mediaProvider: LissenMediaProvider,
  ) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun paused(reason: StopReason): Notification =
      builder()
        .setContentTitle(context.getString(R.string.qol_download_paused_title))
        .setContentText(context.getString(pausedText(reason)))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()
        .also(::post)

    /** [reason] is null when Android ended the service for its time limit. */
    fun stopped(reason: StopReason?) {
      val text =
        when {
          reason == null -> R.string.qol_download_stopped_time_limit
          reason == StopReason.UNAUTHORIZED -> R.string.qol_download_stopped_unauthorized
          reason == StopReason.NO_SPACE -> R.string.qol_download_stopped_no_space
          else -> R.string.qol_download_stopped_waited
        }

      post(finished(R.string.qol_download_stopped_title, text))
    }

    fun ready() = post(finished(R.string.qol_download_ready_title, R.string.qol_download_ready_text))

    private fun pausedText(reason: StopReason): Int =
      when {
        reason == StopReason.NO_NETWORK -> R.string.qol_download_paused_no_network
        serverOutOfReach() -> R.string.qol_download_paused_local_server
        else -> R.string.qol_download_paused_server
      }

    private fun serverOutOfReach(): Boolean {
      val host = mediaProvider.fetchConnectionHost().fold(onSuccess = { it.url }, onFailure = { null }) ?: return false
      return isLocalServer(host) && !network.reachesPrivateAddresses()
    }

    // a tap opens the app, which continues the queue: no service may start from the background
    private fun finished(
      title: Int,
      text: Int,
    ): Notification =
      builder()
        .setContentTitle(context.getString(title))
        .setContentText(context.getString(text))
        .setStyle(Notification.BigTextStyle().bigText(context.getString(text)))
        .setAutoCancel(true)
        .apply { openApp()?.let(::setContentIntent) }
        .build()

    private fun openApp(): PendingIntent? =
      context.packageManager
        .getLaunchIntentForPackage(context.packageName)
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }

    private fun builder(): Notification.Builder {
      // the channel of the upstream download notification, created the same way
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          context.getString(R.string.notification_content_caching_channel),
          NotificationManager.IMPORTANCE_LOW,
        )
      manager.createNotificationChannel(channel)

      return Notification
        .Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_downloading)
    }

    // without the notification permission Android drops it quietly
    @SuppressLint("MissingPermission")
    private fun post(notification: Notification) = manager.notify(NOTIFICATION_ID, notification)

    private companion object {
      const val CHANNEL_ID = "caching_channel"
    }
  }
