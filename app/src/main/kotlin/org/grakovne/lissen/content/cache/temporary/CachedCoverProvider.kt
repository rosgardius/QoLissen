package org.grakovne.lissen.content.cache.temporary

import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosgardius.qolissen.covers.CoverCache
import io.github.rosgardius.qolissen.covers.CoverDownloads
import io.github.rosgardius.qolissen.covers.CoverImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.grakovne.lissen.channel.common.MediaChannel
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CachedCoverProvider
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val properties: ShortTermCacheStorageProperties,
  ) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun provideCover(
      channel: MediaChannel,
      itemId: String,
    ): OperationResult<File> = provide(itemId) { channel.fetchBookCover(itemId) }

    suspend fun provideAuthorCover(
      channel: MediaChannel,
      authorId: String,
    ): OperationResult<File> = provide(authorId) { channel.fetchAuthorCover(authorId) }

    private suspend fun provide(
      cacheKey: String,
      fetch: suspend () -> OperationResult<File>,
    ): OperationResult<File> {
      val lock = locks.computeIfAbsent(cacheKey) { Mutex() }
      return lock.withLock {
        when (val cover = fetchCachedCover(cacheKey)) {
          null -> cacheCover(cacheKey, fetch).also { Timber.d("Caching cover $cacheKey") }
          else -> OperationResult.Success(cover).also { Timber.d("Fetched cached $cacheKey") }
        }
      }
    }

    fun clearCache() =
      properties
        .provideCoverCacheFolder()
        .also(CoverCache::forget)
        .deleteRecursively()
        .also { Timber.d("Clear cover short-term cache") }

    private suspend fun fetchCachedCover(itemId: String): File? =
      withContext(Dispatchers.IO) {
        properties.provideCoverPath(itemId).takeIf { it.exists() }?.also { CoverCache.touch(it) }
      }

    private suspend fun cacheCover(
      cacheKey: String,
      fetch: suspend () -> OperationResult<File>,
    ): OperationResult<File> {
      val dest = properties.provideCoverPath(cacheKey)

      return withContext(Dispatchers.IO) {
        val queued = SystemClock.elapsedRealtime()
        var started = queued
        CoverDownloads
          .limited {
            started = SystemClock.elapsedRealtime()
            fetch()
          }.fold(
            onSuccess = { source ->
              try {
                val fetched = SystemClock.elapsedRealtime()
                CoverImages.prepare(source, dest, context)
                CoverCache.added(dest, CoverCache.COVERS_LIMIT_BYTES)
                Timber.d(
                  "Cover $cacheKey: ${source.length() / 1024} KB in ${fetched - started} ms after ${started - queued} ms " +
                    "in the queue, prepared in ${SystemClock.elapsedRealtime() - fetched} ms",
                )
                OperationResult.Success(dest)
              } catch (ex: IOException) {
                OperationResult.Error(OperationError.InternalError, ex.message)
              } finally {
                source.delete()
              }
            },
            onFailure = { OperationResult.Error(OperationError.InternalError, it.message) },
          )
      }
    }
  }
