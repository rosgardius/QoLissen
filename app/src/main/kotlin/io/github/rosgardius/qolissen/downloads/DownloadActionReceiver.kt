package io.github.rosgardius.qolissen.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Pause and Cancel of the download notification. Continue starts the service directly: see [DownloadNotices]. */
@AndroidEntryPoint
class DownloadActionReceiver : BroadcastReceiver() {
  @Inject
  lateinit var control: DownloadControl

  override fun onReceive(
    context: Context,
    intent: Intent,
  ) {
    when (intent.action) {
      ACTION_PAUSE -> {
        control.pause()
      }

      ACTION_CANCEL_ALL -> {
        val pending = goAsync()
        scope.launch {
          try {
            control.cancelAll()
          } finally {
            pending.finish()
          }
        }
      }
    }
  }

  companion object {
    const val ACTION_PAUSE = "io.github.rosgardius.qolissen.downloads.PAUSE"
    const val ACTION_CANCEL_ALL = "io.github.rosgardius.qolissen.downloads.CANCEL_ALL"

    // the registry is used on the main thread
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  }
}
