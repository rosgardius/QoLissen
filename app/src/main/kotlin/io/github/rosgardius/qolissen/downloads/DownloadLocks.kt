package io.github.rosgardius.qolissen.downloads

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Keeps the CPU and Wi-Fi awake while a book is being fetched; a download waiting for the network holds nothing. */
@Singleton
class DownloadLocks
  @Inject
  constructor(
    @param:ApplicationContext context: Context,
  ) {
    private val wakeLock =
      context
        .getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QoLissen:download")
        .apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION") // still the mode that keeps Wi-Fi from sleeping for a background transfer
    private val wifiLock =
      context.applicationContext
        .getSystemService(WifiManager::class.java)
        ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "QoLissen:download")
        ?.apply { setReferenceCounted(false) }

    private var holders = 0

    suspend fun <T> holding(block: suspend () -> T): T {
      acquire()
      try {
        return block()
      } finally {
        release()
      }
    }

    @Synchronized
    private fun acquire() {
      if (holders++ > 0) return
      wakeLock.acquire(MAX_HOLD_MS)
      wifiLock?.acquire()
    }

    @Synchronized
    private fun release() {
      if (--holders > 0) return
      if (wakeLock.isHeld) wakeLock.release()
      if (wifiLock?.isHeld == true) wifiLock.release()
    }

    private companion object {
      // a bound in case a release is missed; a book that takes longer keeps running without the lock
      const val MAX_HOLD_MS = 6 * 60 * 60 * 1000L
    }
  }
