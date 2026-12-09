package io.github.rosgardius.qolissen.covers

import android.content.Context
import androidx.core.content.edit
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.grakovne.lissen.common.RunningComponent
import org.grakovne.lissen.content.cache.temporary.ShortTermCacheStorageProperties
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tidies the cover caches at every start, off the main thread: drops covers cached in the earlier full-size
 * format once, deletes leftovers of interrupted work and brings the caches within their limits. While covers
 * are off ([CoverSetting]), the caches are deleted, at start and when covers are switched off.
 */
@Singleton
class CoverCacheStartup
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val properties: ShortTermCacheStorageProperties,
  ) : RunningComponent {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // before any running component starts: they may ask for covers
    init {
      CoverSetting.init(context)
    }

    override fun onCreate() {
      scope.launch {
        runCatching { tidy() }.onFailure { Timber.w(it, "Unable to tidy the cover caches") }
      }

      CoverSetting
        .enabled(context)
        .drop(1)
        .filter { !it }
        .onEach { runCatching { dropCaches() }.onFailure { e -> Timber.w(e, "Unable to drop the cover caches") } }
        .launchIn(scope)
    }

    private fun dropCaches() {
      properties.provideCoverCacheFolder().also(CoverCache::forget).deleteRecursively()
      properties.provideGroupCoverCacheFolder().also(CoverCache::forget).deleteRecursively()
      Timber.d("Dropped the cover caches: covers are off")
    }

    private fun tidy() {
      val covers = properties.provideCoverCacheFolder()
      val groupCovers = properties.provideGroupCoverCacheFolder()

      val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      if (prefs.getInt(KEY_FORMAT, 0) < FORMAT) {
        covers.deleteRecursively()
        groupCovers.deleteRecursively()
        prefs.edit { putInt(KEY_FORMAT, FORMAT) }
        Timber.d("Dropped the cover caches of an earlier format")
      }

      if (CoverSetting.off) {
        dropCaches()
        deleteDownloadLeftovers(context.cacheDir)
        return
      }

      val deleted =
        CoverCache.deleteLeftovers(covers) +
          CoverCache.deleteLeftovers(groupCovers, isCurrentName = CoverCache::isGroupCoverName) +
          deleteDownloadLeftovers(context.cacheDir)
      if (deleted > 0) Timber.d("Deleted $deleted leftover cover files")

      CoverCache.trim(covers, CoverCache.COVERS_LIMIT_BYTES)
      CoverCache.trim(groupCovers, CoverCache.GROUP_COVERS_LIMIT_BYTES)
    }

    /** Downloaded covers and upstream's blurred covers whose processing did not finish. */
    private fun deleteDownloadLeftovers(folder: File): Int {
      val now = System.currentTimeMillis()
      return folder
        .listFiles { file ->
          file.isFile &&
            DOWNLOAD_LEFTOVERS.any { it.matches(file.name) } &&
            now - file.lastModified() > CoverCache.LEFTOVER_AGE_MS
        }.orEmpty()
        .count { it.delete() }
    }

    companion object {
      private const val PREFS = "qolissen_covers"
      private const val KEY_FORMAT = "format"

      /** 1: covers asked at [CoverImages.COVER_SIZE], series covers in WebP named by [CoverCache.groupCoverFile]. */
      private const val FORMAT = 1

      // see AudioBookshelfRepository.writeBounded and ImageBlur.withBlur
      private val DOWNLOAD_LEFTOVERS = listOf(Regex("cover_\\d+\\.img"), Regex("blurred_\\d+\\.png"))
    }
  }

@Module
@InstallIn(SingletonComponent::class)
interface CoverCacheModule {
  @Binds
  @IntoSet
  fun bindCoverCacheStartup(component: CoverCacheStartup): RunningComponent
}
