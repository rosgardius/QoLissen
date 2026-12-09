package org.grakovne.lissen.content.cache.temporary

import io.github.rosgardius.qolissen.covers.CoverCache
import io.github.rosgardius.qolissen.covers.CoverSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.common.GroupCoverComposer
import org.grakovne.lissen.content.cache.common.writeToFile
import timber.log.Timber
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GroupCoverProvider
  @Inject
  constructor(
    private val mediaProvider: LissenMediaProvider,
    private val composer: GroupCoverComposer,
    private val properties: ShortTermCacheStorageProperties,
  ) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun provideGroupCover(
      groupId: String,
      coverItemIds: List<String>,
    ): OperationResult<File> {
      if (CoverSetting.off) return CoverSetting.refused() // QoLissen
      val key = cacheKey(groupId, coverItemIds)
      val lock = locks.computeIfAbsent(key) { Mutex() }

      return lock.withLock {
        when (val cover = fetchCached(groupId, coverItemIds)) {
          null -> cache(groupId, coverItemIds).also { Timber.d("Composing group cover $groupId") }
          else -> OperationResult.Success(cover).also { Timber.d("Fetched cached group cover $groupId") }
        }
      }
    }

    fun clearCache() =
      properties
        .provideGroupCoverCacheFolder()
        .also(CoverCache::forget)
        .deleteRecursively()
        .also { Timber.d("Clear group cover short-term cache") }

    private suspend fun fetchCached(
      groupId: String,
      coverItemIds: List<String>,
    ): File? =
      withContext(Dispatchers.IO) {
        CoverCache
          .groupCoverFile(properties.provideGroupCoverCacheFolder(), groupId, coverItemIds)
          .takeIf { it.exists() }
          ?.also { CoverCache.touch(it) }
      }

    private suspend fun cache(
      groupId: String,
      coverItemIds: List<String>,
    ): OperationResult<File> {
      val covers =
        coroutineScope {
          coverItemIds
            .map { itemId ->
              async {
                mediaProvider
                  .fetchBookCover(itemId)
                  .fold(onSuccess = { it }, onFailure = { null })
              }
            }.awaitAll()
            .filterNotNull()
        }

      val composed = composer.compose(covers) ?: return OperationResult.Error(OperationError.InternalError)

      return withContext(Dispatchers.IO) {
        val folder = properties.provideGroupCoverCacheFolder()

        when {
          covers.size == coverItemIds.size -> {
            val dest = CoverCache.groupCoverFile(folder, groupId, coverItemIds)
            CoverCache.writeAtomically(dest) { composed.writeToFile(it) }
            CoverCache.deleteReplacedGroupCovers(dest, groupId)
            CoverCache.added(dest, CoverCache.GROUP_COVERS_LIMIT_BYTES)
            OperationResult.Success(dest)
          }

          else -> {
            Timber.w("Composed partial group cover for $groupId (${covers.size}/${coverItemIds.size}), skipping persistent cache")
            val partial = CoverCache.partialGroupCoverFile(folder, groupId, coverItemIds)
            CoverCache.writeAtomically(partial) { composed.writeToFile(it) }
            OperationResult.Success(partial)
          }
        }
      }
    }

    private fun cacheKey(
      groupId: String,
      coverItemIds: List<String>,
    ): String = groupId + coverItemIds.joinToString(",")
  }
