package io.github.rosgardius.qolissen.stream

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.rosgardius.qolissen.downloads.DownloadTracker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.grakovne.lissen.channel.audiobookshelf.common.api.RequestHeadersProvider
import org.grakovne.lissen.channel.common.createOkHttpClient
import org.grakovne.lissen.common.NetworkService
import org.grakovne.lissen.common.RunningComponent
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.persistence.preferences.ConnectionPreferences
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import org.grakovne.lissen.persistence.preferences.SessionPreferences
import org.grakovne.lissen.playback.MediaRepository
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the next [StreamReserveSetting] minutes of the playing book in the player's disk cache, so that it plays on
 * through a lost network and after a restart of the app without fetching them again. Not a download: one stream, no
 * queue, no progress; it stands while the downloads fetch the same book.
 */
@Singleton
@OptIn(UnstableApi::class)
class StreamReserve
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val mediaRepository: MediaRepository,
    private val mediaProvider: LissenMediaProvider,
    private val libraryPreferences: LibraryPreferences,
    private val networkService: NetworkService,
    private val tracker: DownloadTracker,
    private val cache: Cache,
    private val requestHeadersProvider: RequestHeadersProvider,
    private val session: SessionPreferences,
    private val connection: ConnectionPreferences,
    private val copies: PlaybackCacheCopies,
  ) : RunningComponent {
    private val scope =
      CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
          CoroutineExceptionHandler { _, error -> Timber.e(error, "Stream reserve failed") },
      )

    private val played = PlayedTime(SystemClock::elapsedRealtime)

    private val sourceFactory by lazy {
      val headers = requestHeadersProvider.fetchRequestHeaders()

      CacheDataSource
        .Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory(
          OkHttpDataSource
            .Factory(createOkHttpClient(headers, session, connection, context))
            .setDefaultRequestProperties(headers.associate { it.name to it.value }),
        ).setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache))
    }

    override fun onCreate() {
      scope.launch {
        combine(mediaRepository.playingBook, mediaRepository.isPlaying) { book, playing -> book?.id to playing }
          .distinctUntilChanged()
          .collect { (bookId, playing) -> played.update(bookId, playing) }
      }

      scope.launch {
        combine(
          mediaRepository.playingBook,
          mediaRepository.isPlaying,
          mediaRepository.currentChapterIndex,
          StreamReserveSetting.minutes(context),
          libraryPreferences.forceCacheFlow,
        ) { book, playing, chapter, minutes, offline -> Turn(book, playing, chapter, minutes, offline) }
          .distinctUntilChanged()
          .collectLatest { turn -> keep(turn) }
      }
    }

    private data class Turn(
      val book: DetailedItem?,
      val playing: Boolean,
      val chapter: Int,
      val minutes: Int,
      val offline: Boolean,
    )

    private suspend fun keep(turn: Turn) {
      val book = turn.book
      if (book == null || turn.offline || turn.minutes <= StreamReserveSetting.MIN) {
        ReserveWindowState.clear()
        return
      }
      if (turn.playing.not()) return

      val untilStart = START_AFTER_MS - played.playedMs(book.id)
      Timber.d("Stream reserve of ${turn.minutes} min for ${book.id} starts in ${untilStart.coerceAtLeast(0)} ms")
      if (untilStart > 0) delay(untilStart)

      while (true) {
        try {
          fill(book, turn.minutes)
        } catch (error: IOException) {
          Timber.d("Stream reserve stopped: ${error.message}")
        }
        delay(REFILL_MS)
      }
    }

    private suspend fun fill(
      book: DetailedItem,
      minutes: Int,
    ) {
      if (networkService.isNetworkAvailable().not() || tracker.isFetching(book.id)) {
        Timber.d("Stream reserve waits: no network or the book is being downloaded")
        return
      }

      val uris = mutableMapOf<String, Uri?>()

      fun uriOf(file: BookFile) = uris.getOrPut(file.id) { mediaProvider.provideFileUri(book.id, file.id).fold({ it }, { null }) }

      val ranges =
        StreamReserveWindow.ranges(
          files = book.files,
          position = mediaRepository.totalPosition.value,
          seconds = minutes * 60.0,
          maxBytes = maxBytes(),
          onDisk = { uriOf(it)?.scheme !in REMOTE_SCHEMES },
        )

      // Copies of files downloaded since; the downloads drop those of files they finish, this catches the rest.
      book.files.filter { uriOf(it)?.scheme == "file" }.forEach { copies.drop(book.id, it.id) }

      val kept = ranges.mapNotNull { range -> uriOf(range.file)?.let { KeptRange(it.toString(), range.start, range.end) } }
      ReserveWindowState.set(kept, kept.sumOf { it.end - it.start })
      Timber.d("Stream reserve window: ${kept.joinToString { "${it.start}-${it.end}" }} of ${book.files.size} files")

      for (range in ranges) {
        val uri = uriOf(range.file) ?: continue
        fetch(uri, range)
      }
    }

    private suspend fun fetch(
      uri: Uri,
      range: ReserveRange,
    ) {
      val key = uri.toString()
      range.file.size?.let { rememberLength(key, it) }

      var position = range.start
      while (position < range.end) {
        currentCoroutineContext().ensureActive()

        val cached = cache.getCachedLength(key, position, range.end - position)
        if (cached > 0) {
          position += cached
          continue
        }

        val hole = if (cached < 0) -cached else range.end - position
        val length = minOf(hole, CHUNK_BYTES)
        val spec =
          DataSpec
            .Builder()
            .setUri(uri)
            .setPosition(position)
            .setLength(length)
            .build()

        CacheWriter(sourceFactory.createDataSourceForDownloading(), spec, null, null).cache()
        position += length
      }
    }

    // Without the length the player, opening a file that it only has from the reserve, could not seek in it offline.
    private fun rememberLength(
      key: String,
      length: Long,
    ) {
      if (ContentMetadata.getContentLength(cache.getContentMetadata(key)) != C.LENGTH_UNSET.toLong()) return
      cache.applyContentMetadataMutations(key, ContentMetadataMutations().also { ContentMetadataMutations.setContentLength(it, length) })
    }

    // The cache grows by the window (ReserveCacheEvictor); only the free space of the device bounds it.
    private fun maxBytes(): Long {
      val folder = context.externalCacheDir?.takeIf { it.exists() && it.canWrite() } ?: context.cacheDir
      return StatFs(folder.path).availableBytes - KEEP_FREE_BYTES + ReserveWindowState.bytes
    }

    private companion object {
      val REMOTE_SCHEMES = setOf("http", "https")
      const val START_AFTER_MS = 60_000L
      const val REFILL_MS = 60_000L
      const val CHUNK_BYTES = ChunkedDataSource.CHUNK_BYTES
      const val KEEP_FREE_BYTES = 20L * 1024 * 1024
    }
  }

@Module
@InstallIn(SingletonComponent::class)
interface StreamReserveModule {
  @Binds
  @IntoSet
  fun bindStreamReserve(reserve: StreamReserve): RunningComponent
}
