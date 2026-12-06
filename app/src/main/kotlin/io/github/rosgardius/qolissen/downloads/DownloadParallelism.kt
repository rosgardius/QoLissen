package io.github.rosgardius.qolissen.downloads

import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import org.grakovne.lissen.BuildConfig
import org.grakovne.lissen.common.NetworkService
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sets how many files are fetched at once ([DownloadSlots]) from the total speed, once a second while the service
 * runs. A change of network or a pause starts the [ParallelismRegulator] over. A debug build takes a fixed number
 * from `files/qol_download_files` at the start of a run, for measuring.
 */
@Singleton
class DownloadParallelism internal constructor(
  private val slots: DownloadSlots,
  private val networkGeneration: () -> Long,
  private val now: () -> Long,
  private val fixedLevel: () -> Int?,
) {
  @Inject
  constructor(
    slots: DownloadSlots,
    network: NetworkService,
    @ApplicationContext context: Context,
  ) : this(
    slots = slots,
    networkGeneration = network::getNetworkGeneration,
    now = SystemClock::elapsedRealtime,
    fixedLevel = { if (BuildConfig.DEBUG) readFixedLevel(context) else null },
  )

  private val regulator = ParallelismRegulator()
  private var generation = networkGeneration()
  private var wasPaused = false
  private var fixed: Int? = null

  @Synchronized
  fun tick(
    bytes: Long,
    paused: Boolean,
  ) {
    if (paused) {
      wasPaused = true
      return
    }

    val current = networkGeneration()
    if (wasPaused || current != generation) {
      wasPaused = false
      generation = current
      regulator.reset()
    }

    slots.limit = fixed ?: regulator.sample(now(), bytes, slots.saturated)
  }

  /** A new run of downloads. */
  @Synchronized
  fun reset() {
    regulator.reset()
    generation = networkGeneration()
    wasPaused = false
    fixed = fixedLevel()?.also { Timber.d("Parallel files fixed at $it") }
    slots.limit = fixed ?: regulator.level
  }

  private companion object {
    fun readFixedLevel(context: Context): Int? =
      runCatching { File(context.filesDir, "qol_download_files").readText().trim().toInt() }
        .getOrNull()
        ?.takeIf { it in ParallelismRegulator.MIN..ParallelismRegulator.MAX }
  }
}
