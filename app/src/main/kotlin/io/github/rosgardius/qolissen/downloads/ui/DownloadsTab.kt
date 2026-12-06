package io.github.rosgardius.qolissen.downloads.ui

import android.content.Context
import android.content.Intent
import org.grakovne.lissen.ui.activity.AppActivity
import org.grakovne.lissen.ui.navigation.SHOW_DOWNLOADS

/** The tab the downloads screen opens on; the screen is the upstream route of the cached items. */
enum class DownloadsTab {
  QUEUE,
  DOWNLOADED,
  ;

  companion object {
    private const val EXTRA = "qol_downloads_tab"

    @Volatile
    private var requested: DownloadsTab? = null

    /** Called before navigating to the screen. */
    fun request(tab: DownloadsTab) {
      requested = tab
    }

    private var handled: Intent? = null

    /**
     * Called for every intent of the app's activity, maybe more than once: one without the extra asks for the
     * default tab.
     */
    fun request(intent: Intent?) {
      if (intent === handled) return
      handled = intent
      requested = intent?.getStringExtra(EXTRA)?.let { name -> entries.find { it.name == name } }
    }

    fun take(): DownloadsTab = (requested ?: DOWNLOADED).also { requested = null }

    fun queueIntent(context: Context): Intent =
      Intent(context, AppActivity::class.java)
        .setAction(SHOW_DOWNLOADS)
        .putExtra(EXTRA, QUEUE.name)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
  }
}
