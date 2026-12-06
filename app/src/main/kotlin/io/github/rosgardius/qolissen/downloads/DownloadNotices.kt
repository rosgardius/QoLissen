package io.github.rosgardius.qolissen.downloads

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosgardius.qolissen.downloads.ui.DownloadsTab
import org.grakovne.lissen.R
import org.grakovne.lissen.common.NetworkService
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.ContentCachingNotificationService.Companion.NOTIFICATION_ID
import org.grakovne.lissen.content.cache.persistent.ContentCachingService
import javax.inject.Inject
import javax.inject.Singleton

/** The download notification: progress, the reason downloads wait, why they stopped, and that they can go on. */
@Singleton
class DownloadNotices
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val network: NetworkService,
    private val mediaProvider: LissenMediaProvider,
  ) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** What the downloads do, in the words of the notification; also shown by the downloads screen and the banner. */
    data class Summary(
      val title: String,
      val text: String?,
      /** Of the queue; null when unknown or only the automatic download runs. */
      val percent: Int?,
      /** The screen's first line: the book N of M with its title, or what the queue does. */
      val heading: String = title,
      /** The screen's line under the progress: bytes and speed, why it waits, how many books are queued. */
      val details: String? = text,
    )

    /**
     * [progress] of the tracker, null when the service does not run; [userPaused] and [queued] (books of the user in
     * the queue) tell the state of a queue nothing runs from.
     */
    fun summary(
      progress: DownloadProgress?,
      userPaused: Boolean = false,
      queued: Int = 0,
    ): Summary {
      val state = progress?.state
      val count = { context.resources.getQuantityString(R.plurals.qol_download_queued_books, queued, queued) }

      return when {
        userPaused -> {
          Summary(context.getString(R.string.qol_download_user_paused_title), count(), null)
        }

        state is DownloadProgress.State.Paused -> {
          val title = context.getString(R.string.qol_download_paused_title)
          Summary(title, context.getString(pausedText(state.reason)), progress.percent, heading = bookHeading(progress) ?: title)
        }

        state == DownloadProgress.State.Waiting -> {
          Summary(context.getString(R.string.qol_download_stopped_title), count(), null)
        }

        progress == null && queued > 0 -> {
          Summary(context.getString(R.string.qol_download_queued_title), count(), null)
        }

        progress == null || (progress.bookCount == 0 && progress.title == null) -> {
          Summary(context.getString(R.string.qol_download_starting), null, null)
        }

        // only the automatic download of the playing book: a service of the player, not a book of the queue
        progress.bookCount == 0 -> {
          Summary(context.getString(R.string.qol_download_chapters_title, progress.title), progress.bytesPerSecond?.let(::speed), null)
        }

        else -> {
          Summary(
            context.getString(R.string.qol_download_progress_title, progress.bookIndex, progress.bookCount),
            progressText(progress),
            progress.percent,
            heading =
              bookHeading(progress) ?: context.getString(R.string.qol_download_progress_title, progress.bookIndex, progress.bookCount),
            details = figures(progress).ifEmpty { null },
          )
        }
      }
    }

    /** The notification of a running or paused download; [progress] null before the tracker knows anything. */
    fun progress(progress: DownloadProgress?): Notification {
      val (title, text) = summary(progress)

      val percent = progress?.percent?.takeIf { progress.bookCount > 0 }
      // the automatic download alone is the player's: nothing of the queue to pause or cancel
      val queueRuns = progress == null || progress.bookCount > 0

      return builder()
        .setContentTitle(title)
        .apply { text?.let { setContentText(it).setStyle(Notification.BigTextStyle().bigText(it)) } }
        .setContentIntent(openQueue())
        .apply {
          if (queueRuns) {
            addAction(action(R.string.qol_download_action_pause, actionIntent(DownloadActionReceiver.ACTION_PAUSE)))
            addAction(action(R.string.qol_download_action_cancel, actionIntent(DownloadActionReceiver.ACTION_CANCEL_ALL)))
          }
        }.setOngoing(true)
        // one notification updated in place: it alerts, and a screen reader announces it, only when first posted
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setProgress(100, percent ?: 0, percent == null)
        .build()
        .also(::post)
    }

    /** [reason] is null when Android ended the service for its time limit. */
    fun stopped(reason: StopReason?) {
      val text =
        when {
          reason == null -> R.string.qol_download_stopped_time_limit
          reason == StopReason.UNAUTHORIZED -> R.string.qol_download_stopped_unauthorized
          reason == StopReason.NO_SPACE -> R.string.qol_download_stopped_no_space
          else -> R.string.qol_download_stopped_waited
        }

      val notice =
        finished(R.string.qol_download_stopped_title, text)
          .apply { if (reason != StopReason.UNAUTHORIZED) addContinue() }
          .build()

      post(notice)
    }

    /** The user paused the queue and nothing of it runs. */
    fun userPaused() {
      val notice =
        builder()
          .setContentTitle(context.getString(R.string.qol_download_user_paused_title))
          .setContentIntent(openQueue())
          .addContinue()
          .addAction(action(R.string.qol_download_action_cancel, actionIntent(DownloadActionReceiver.ACTION_CANCEL_ALL)))
          .build()

      post(notice)
    }

    fun cancel() = manager.cancel(NOTIFICATION_ID)

    fun ready() = post(finished(R.string.qol_download_ready_title, R.string.qol_download_ready_text).build())

    /** Some books of the run were not downloaded. */
    fun failed() =
      post(
        finished(R.string.notification_content_caching_error_title, R.string.notification_content_caching_error_description)
          .build(),
      )

    // "Title — 120 MB of 1.2 GB, 2.5 MB/s"
    // "Book 2 of 5: Title"
    private fun bookHeading(progress: DownloadProgress): String? =
      progress.title
        ?.takeIf { progress.bookCount > 0 }
        ?.let { context.getString(R.string.qol_downloads_summary_book, progress.bookIndex, progress.bookCount, it) }

    // "120 MB of 1.2 GB, 2.5 MB/s"
    private fun figures(progress: DownloadProgress): String {
      val bytes =
        when (val total = progress.totalBytes) {
          null -> progress.doneBytes.takeIf { it > 0 }?.let(::size)
          else -> context.getString(R.string.qol_download_progress_bytes, size(progress.doneBytes), size(total))
        }

      return listOfNotNull(bytes, progress.bytesPerSecond?.let(::speed)).joinToString(", ")
    }

    private fun progressText(progress: DownloadProgress): String? {
      val figures = figures(progress)

      return when {
        progress.title == null -> figures.ifEmpty { null }
        figures.isEmpty() -> progress.title
        else -> "${progress.title} — $figures"
      }
    }

    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)

    private fun speed(bytesPerSecond: Long) = context.getString(R.string.qol_download_speed, size(bytesPerSecond))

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
    ): Notification.Builder =
      builder()
        .setContentTitle(context.getString(title))
        .setContentText(context.getString(text))
        .setStyle(Notification.BigTextStyle().bigText(context.getString(text)))
        .setAutoCancel(true)
        .apply { openApp()?.let(::setContentIntent) }

    // a foreground service may start from a notification action
    private fun Notification.Builder.addContinue(): Notification.Builder {
      val intent =
        Intent(context, ContentCachingService::class.java).setAction(ContentCachingService.CONTINUE_QUEUE_ACTION)
      val pending =
        PendingIntent.getForegroundService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      return addAction(action(R.string.qol_download_action_continue, pending))
    }

    private fun action(
      title: Int,
      intent: PendingIntent,
    ) = Notification.Action.Builder(null, context.getString(title), intent).build()

    private fun actionIntent(action: String): PendingIntent =
      PendingIntent.getBroadcast(
        context,
        action.hashCode(),
        Intent(context, DownloadActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )

    private fun openQueue(): PendingIntent =
      PendingIntent.getActivity(
        context,
        OPEN_QUEUE_REQUEST,
        DownloadsTab.queueIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )

    private fun openApp(): PendingIntent? =
      context.packageManager
        .getLaunchIntentForPackage(context.packageName)
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }

    /**
     * A silent channel of default importance: Android hides notifications of a low one from the lock screen. It
     * replaces the upstream low one, whose importance an app cannot raise.
     */
    private val channel: String by lazy {
      val channel =
        NotificationChannel(CHANNEL_ID, context.getString(R.string.qol_download_channel), NotificationManager.IMPORTANCE_DEFAULT)
          .apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
          }
      manager.createNotificationChannel(channel)
      // Android refuses to delete a channel a foreground service is posting to; it stays then
      runCatching { manager.deleteNotificationChannel(UPSTREAM_CHANNEL_ID) }
      CHANNEL_ID
    }

    private fun builder(): Notification.Builder =
      Notification
        .Builder(context, channel)
        .setSmallIcon(R.drawable.ic_downloading)
        // a book title and the progress are not secrets worth unlocking the phone for
        .setVisibility(Notification.VISIBILITY_PUBLIC)

    // without the notification permission Android drops it quietly
    @SuppressLint("MissingPermission")
    private fun post(notification: Notification) = manager.notify(NOTIFICATION_ID, notification)

    private companion object {
      const val CHANNEL_ID = "qol_downloads"
      const val UPSTREAM_CHANNEL_ID = "caching_channel"
      const val OPEN_QUEUE_REQUEST = 0x510302
    }
  }
