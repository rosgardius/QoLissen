package org.grakovne.lissen.content.cache.persistent

import android.content.Context
import android.net.Uri
import com.squareup.moshi.Moshi
import io.github.rosgardius.qolissen.downloads.DownloadPause
import io.github.rosgardius.qolissen.downloads.DownloadRun
import io.github.rosgardius.qolissen.downloads.DownloadSlots
import io.github.rosgardius.qolissen.downloads.DownloadStopped
import io.github.rosgardius.qolissen.downloads.DownloadTracker
import io.github.rosgardius.qolissen.downloads.StopReason
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.grakovne.lissen.channel.audiobookshelf.AudiobookshelfHostProvider
import org.grakovne.lissen.channel.audiobookshelf.Host
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookShelfApiService
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookshelfRepository
import org.grakovne.lissen.channel.audiobookshelf.common.api.ConditionalCache
import org.grakovne.lissen.channel.audiobookshelf.common.api.RequestHeadersProvider
import org.grakovne.lissen.channel.audiobookshelf.common.api.library.AudioBookshelfLibrarySyncService
import org.grakovne.lissen.channel.audiobookshelf.common.client.AudiobookshelfApiClient
import org.grakovne.lissen.channel.audiobookshelf.common.converter.BookmarkItemResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.BookmarksResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.ConnectionInfoResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryAuthorsResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryListResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryNarratorsResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryPageResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryPlaylistsResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LibraryStatsResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LocalSessionSyncResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.LoginResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.OfflineSessionRequestConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.PlaybackSessionResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.common.converter.RecentListeningResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.library.LibraryAudiobookshelfChannel
import org.grakovne.lissen.channel.audiobookshelf.library.converter.BookResponseConverter
import org.grakovne.lissen.channel.audiobookshelf.library.converter.LibraryFilteringRequestConverter
import org.grakovne.lissen.channel.audiobookshelf.library.converter.LibraryOrderingRequestConverter
import org.grakovne.lissen.channel.audiobookshelf.library.converter.LibrarySearchItemsConverter
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.content.cache.persistent.api.CachedLibraryRepository
import org.grakovne.lissen.domain.AllItemsDownloadOption
import org.grakovne.lissen.domain.BookAuthor
import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.CacheStatus
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.Library
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.MediaProgress
import org.grakovne.lissen.domain.PlayingChapter
import org.grakovne.lissen.persistence.preferences.ConnectionPreferences
import org.grakovne.lissen.persistence.preferences.DownloadPreferences
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import org.grakovne.lissen.persistence.preferences.SessionPreferences
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class ContentCachingIntegrationTest {
  private val server = MockWebServer()

  @TempDir
  lateinit var storageDir: File

  private val hostProvider = mockk<AudiobookshelfHostProvider>()
  private val session = mockk<SessionPreferences>(relaxed = true)
  private val connection = mockk<ConnectionPreferences>(relaxed = true)
  private val requestHeadersProvider = mockk<RequestHeadersProvider>()
  private val loginResponseConverter = mockk<LoginResponseConverter>(relaxed = true)

  private val bookRepository = mockk<CachedBookRepository>(relaxed = true)
  private val libraryRepository = mockk<CachedLibraryRepository>(relaxed = true)
  private val downloadPreferences =
    mockk<DownloadPreferences> {
      every { getDownloadStoragePath() } returns null
    }

  private lateinit var context: Context
  private lateinit var properties: OfflineBookStorageProperties
  private lateinit var channel: LibraryAudiobookshelfChannel
  private lateinit var manager: ContentCachingManager
  private val downloadRun = DownloadRun()
  private val tracker = DownloadTracker { 0L }

  // one file at a time: the queued responses follow the order of the requests
  private val slots = DownloadSlots(1)

  private val chapters =
    listOf(
      PlayingChapter(true, null, 10.0, 0.0, 10.0, "Chapter 1", "c0"),
      PlayingChapter(true, null, 10.0, 10.0, 20.0, "Chapter 2", "c1"),
    )

  private val book =
    DetailedItem(
      id = "book",
      title = "Book",
      subtitle = null,
      author = null,
      narrator = null,
      publisher = null,
      series = emptyList(),
      year = null,
      abstract = null,
      files =
        listOf(
          BookFile("f0", "f0.mp3", 10.0, 8, "audio/mpeg"),
          BookFile("f1", "f1.mp3", 10.0, 8, "audio/mpeg"),
        ),
      chapters = chapters,
      progress = null,
      libraryId = "lib1",
      libraryType = LibraryType.LIBRARY,
      localProvided = false,
      createdAt = 0L,
      updatedAt = 0L,
    )

  @BeforeEach
  fun setUp() {
    server.start()
    stubUriParsing()

    context =
      mockk {
        every { getExternalFilesDir(OfflineBookStorageProperties.MEDIA_CACHE_FOLDER) } returns storageDir
        every { cacheDir } returns File(storageDir.parentFile, "cache")
        every { getSystemService(any<Class<Any>>()) } returns null
      }

    coEvery { hostProvider.resolveHost() } returns Host.external(server.url("").toString())
    every { hostProvider.provideHost() } returns Host.external(server.url("").toString())
    every { hostProvider.invalidateInternalHost() } just Runs
    every { session.getAccessToken() } returns "token"
    every { connection.getSslBypass() } returns false
    every { connection.getClientCertAlias() } returns null
    every { requestHeadersProvider.fetchRequestHeaders() } returns emptyList()

    val service =
      AudioBookShelfApiService(
        context = context,
        hostProvider = hostProvider,
        session = session,
        connection = connection,
        requestHeadersProvider = requestHeadersProvider,
        loginResponseConverter = loginResponseConverter,
        conditionalCache = ConditionalCache(),
      )

    val http = OkHttpClient.Builder().build()

    val api =
      Retrofit
        .Builder()
        .baseUrl(server.url(""))
        .client(http)
        .addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().build()))
        .build()
        .create(AudiobookshelfApiClient::class.java)

    service.clientFactory = { _ -> AudioBookShelfApiService.ChannelClients(api = api, http = http) }

    val repository = AudioBookshelfRepository(context, service)

    channel =
      LibraryAudiobookshelfChannel(
        hostProvider = hostProvider,
        repository = repository,
        recentListeningResponseConverter = RecentListeningResponseConverter(),
        preferences = mockk<LibraryPreferences>(relaxed = true),
        syncService = mockk<AudioBookshelfLibrarySyncService>(relaxed = true),
        sessionResponseConverter = PlaybackSessionResponseConverter(),
        libraryListResponseConverter = LibraryListResponseConverter(),
        libraryResponseConverter = LibraryResponseConverter(),
        connectionInfoResponseConverter = ConnectionInfoResponseConverter(),
        bookmarksResponseConverter = BookmarksResponseConverter(BookmarkItemResponseConverter()),
        bookmarkItemResponseConverter = BookmarkItemResponseConverter(),
        offlineSessionRequestConverter = OfflineSessionRequestConverter(),
        localSessionSyncResponseConverter = LocalSessionSyncResponseConverter(),
        libraryOrderingRequestConverter = LibraryOrderingRequestConverter(),
        libraryFilteringRequestConverter = LibraryFilteringRequestConverter(),
        libraryPageResponseConverter = LibraryPageResponseConverter(),
        libraryAuthorsResponseConverter = LibraryAuthorsResponseConverter(),
        libraryStatsResponseConverter = LibraryStatsResponseConverter(),
        libraryNarratorsResponseConverter = LibraryNarratorsResponseConverter(),
        bookResponseConverter = BookResponseConverter(),
        librarySearchItemsConverter = LibrarySearchItemsConverter(),
        libraryPlaylistsResponseConverter = LibraryPlaylistsResponseConverter(),
      )

    properties = OfflineBookStorageProperties(context, downloadPreferences)

    manager =
      ContentCachingManager(
        context = context,
        bookRepository = bookRepository,
        libraryRepository = libraryRepository,
        properties = properties,
        registry = CachingSessionRegistry(),
        progress = ContentCachingProgress(),
        downloadQueue = mockk(relaxed = true),
        downloadRun = downloadRun,
        downloadPause = DownloadPause({ true }, { 0L }, { 0L }, Random(0)),
        tracker = tracker,
        slots = slots,
        leftovers = mockk(relaxed = true),
        playbackCopies = mockk(relaxed = true),
      )
  }

  @AfterEach
  fun tearDown() {
    runCatching { server.close() }
    unmockkAll()
  }

  @Test
  fun `downloads all chapters into the hashed cache and records the book`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(audio("bytes-f1"))
      server.enqueue(libraries())

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), states.last())
      assertTrue(states.contains(CacheState(CacheStatus.Caching)))

      assertEquals("bytes-f0", properties.provideMediaCachePatch("book", "f0").readText())
      assertEquals("bytes-f1", properties.provideMediaCachePatch("book", "f1").readText())
      assertTrue(properties.provideBookCache("book").walkTopDown().none { it.name.endsWith(".part") || it.name.endsWith(".etag") })

      // the cover comes with the first chapter on disk
      assertEquals("/api/items/book/file/f0", server.takeRequest().url.encodedPath)
      assertEquals("/api/items/book/cover", server.takeRequest().url.encodedPath)
      assertEquals("/api/items/book/file/f1", server.takeRequest().url.encodedPath)
      assertEquals("/api/libraries", server.takeRequest().url.encodedPath)

      coVerifyOrder {
        bookRepository.cacheBook(book, listOf(chapters[0]), emptyList())
        bookRepository.cacheBook(book, listOf(chapters[1]), emptyList())
        bookRepository.cacheBook(book, chapters, emptyList())
      }
      coVerify { libraryRepository.cacheLibraries(listOf(Library("lib1", "Audio", LibraryType.LIBRARY))) }
    }

  @Test
  fun `fetches the library list and author images once per run`() =
    runBlocking {
      // an unexpected request gets a 404 instead of waiting for a response forever
      (server.dispatcher as QueueDispatcher).setFailFast(true)
      val authored = book.copy(authors = listOf(BookAuthor("a1", "Author")))
      coEvery { bookRepository.fetchBook(any()) } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(audio("bytes-f1"))

      manager.cacheMediaItem(authored, AllItemsDownloadOption, channel, 0.0).toList()
      val second = manager.cacheMediaItem(authored.copy(id = "book2"), AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), second.last())
      val paths = List(server.requestCount) { server.takeRequest().url.encodedPath }
      assertEquals(1, paths.count { it == "/api/libraries" })
      assertEquals(1, paths.count { it.startsWith("/api/authors/") })
      assertEquals(8, paths.size)

      downloadRun.reset()
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())

      manager.cacheMediaItem(authored.copy(id = "book3"), AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(13, server.requestCount)
    }

  @Test
  fun `serves already cached chapters without re-downloading them`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns
        book.copy(chapters = chapters.map { it.copy(available = it.id == "c0") })
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), states.last())
      assertEquals(3, server.requestCount)
      assertFalse(properties.provideMediaCachePatch("book", "f0").exists())
      assertEquals("bytes-f1", properties.provideMediaCachePatch("book", "f1").readText())
    }

  @Test
  fun `already cached chapters are recognised by id when the playing item is reordered`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns
        book.copy(chapters = chapters.map { it.copy(available = it.id == "c0") })
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())

      val reordered =
        book.copy(
          chapters =
            listOf(
              chapters[1].copy(start = 0.0, end = 10.0),
              chapters[0].copy(start = 10.0, end = 20.0),
            ),
          files = book.files.reversed(),
        )

      val states = manager.cacheMediaItem(reordered, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), states.last())
      assertEquals(3, server.requestCount)
      assertFalse(properties.provideMediaCachePatch("book", "f0").exists())
      assertEquals("bytes-f1", properties.provideMediaCachePatch("book", "f1").readText())
    }

  @Test
  fun `a failed download keeps the chapters that were already on disk`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns
        book.copy(chapters = chapters.map { it.copy(available = it.id == "c0") })
      val alreadyThere = properties.provideMediaCachePatch("book", "f0")
      alreadyThere.parentFile?.mkdirs()
      alreadyThere.writeText("bytes-f0")
      server.enqueue(MockResponse.Builder().code(404).build())

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Error), states.last())
      assertEquals("bytes-f0", alreadyThere.readText())
      assertFalse(properties.provideMediaCachePatch("book", "f1").exists())

      coVerify(exactly = 0) { bookRepository.cacheBook(any(), any(), match { dropped -> dropped.any { it.id == "c0" } }) }
    }

  @Test
  fun `a book that fails keeps the chapters it fetched`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(notFound())

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Error), states.last())
      assertEquals("bytes-f0", properties.provideMediaCachePatch("book", "f0").readText())
      assertFalse(properties.provideMediaCachePatch("book", "f1").exists())
      coVerify(exactly = 1) { bookRepository.cacheBook(any(), any(), any()) }
      coVerify { bookRepository.cacheBook(book, listOf(chapters[0]), emptyList()) }
    }

  @Test
  fun `the progress from the server is written only for a book without local progress`() =
    runBlocking {
      val serverProgress = MediaProgress(currentTime = 5.0, isFinished = false, lastUpdate = 1L)
      val withProgress = book.copy(progress = serverProgress)
      coEvery { bookRepository.fetchBook(any()) } returns null
      coEvery { bookRepository.fetchMediaProgress("book") } returns null
      coEvery { bookRepository.fetchMediaProgress("book2") } returns mockk()
      repeat(2) {
        server.enqueue(audio("bytes-f0"))
        server.enqueue(notFound())
        server.enqueue(notFound())
      }

      manager.cacheMediaItem(withProgress, AllItemsDownloadOption, channel, 0.0).toList()
      manager.cacheMediaItem(withProgress.copy(id = "book2"), AllItemsDownloadOption, channel, 0.0).toList()

      coVerify { bookRepository.cacheBook(match { it.id == "book" && it.progress == serverProgress }, any(), any()) }
      coVerify(exactly = 0) { bookRepository.cacheBook(match { it.id == "book2" && it.progress != null }, any(), any()) }
    }

  @Test
  fun `an unreachable server stops the attempt for a retry, keeping the files fetched`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(MockResponse.Builder().code(503).build())

      val stopped =
        assertThrows<DownloadStopped> {
          runBlocking { manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList() }
        }

      assertEquals(StopReason.SERVER_UNREACHABLE, stopped.reason)
      assertEquals("bytes-f0", properties.provideMediaCachePatch("book", "f0").readText())
      coVerify { bookRepository.cacheBook(book, listOf(chapters[0]), emptyList()) }

      // the retry finds the first chapter recorded
      coEvery { bookRepository.fetchBook("book") } returns book.copy(chapters = chapters.map { it.copy(available = it.id == "c0") })
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), states.last())
      assertEquals(6, server.requestCount)
    }

  @Test
  fun `the tracker counts the bytes of a book across a retry`() =
    runBlocking {
      tracker.queued("book", "key")
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(MockResponse.Builder().code(503).build())

      assertThrows<DownloadStopped> {
        runBlocking { manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList() }
      }

      tracker.tick()
      assertEquals(8L, tracker.progress.value?.doneBytes)
      assertEquals(16L, tracker.progress.value?.totalBytes)

      coEvery { bookRepository.fetchBook("book") } returns book.copy(chapters = chapters.map { it.copy(available = it.id == "c0") })
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())

      manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()
      tracker.tick()

      assertEquals(16L, tracker.progress.value?.doneBytes)
      assertEquals(16L, tracker.progress.value?.totalBytes)
    }

  @Test
  fun `a new run counts what an earlier one fetched`() =
    runBlocking {
      tracker.queued("book", "key")
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(MockResponse.Builder().code(503).build())

      assertThrows<DownloadStopped> {
        runBlocking { manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList() }
      }

      // paused and continued: the run starts anew
      tracker.reset()
      tracker.queued("book", "key-2")
      coEvery { bookRepository.fetchBook("book") } returns book.copy(chapters = chapters.map { it.copy(available = it.id == "c0") })
      server.enqueue(audio("bytes-f1"))
      server.enqueue(notFound())
      server.enqueue(libraries())

      manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()
      tracker.tick()

      assertEquals(16L to 16L, tracker.progress.value?.let { it.doneBytes to it.totalBytes })
    }

  @Test
  fun `files of a book go in parallel and each chapter is recorded when its file is done`() =
    runBlocking {
      slots.limit = 2
      coEvery { bookRepository.fetchBook("book") } returns null
      val secondRequested = CountDownLatch(1)

      // the first file is served only once the second was asked for
      server.dispatcher =
        object : Dispatcher() {
          override fun dispatch(request: RecordedRequest): MockResponse =
            when (request.url.encodedPath) {
              "/api/items/book/file/f0" -> if (secondRequested.await(5, TimeUnit.SECONDS)) audio("bytes-f0") else notFound()
              "/api/items/book/file/f1" -> audio("bytes-f1").also { secondRequested.countDown() }
              "/api/libraries" -> libraries()
              else -> notFound()
            }
        }

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), states.last())
      assertEquals("bytes-f0", properties.provideMediaCachePatch("book", "f0").readText())
      assertEquals("bytes-f1", properties.provideMediaCachePatch("book", "f1").readText())
      coVerify { bookRepository.cacheBook(book, listOf(chapters[0]), emptyList()) }
      coVerify { bookRepository.cacheBook(book, listOf(chapters[1]), emptyList()) }
    }

  @Test
  fun `a failed library list does not fail the book`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(audio("bytes-f1"))
      server.enqueue(MockResponse.Builder().code(500).build())

      val states = manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      assertEquals(CacheState(CacheStatus.Completed), states.last())
      coVerify { bookRepository.cacheBook(book, chapters, emptyList()) }
      assertFalse(downloadRun.librariesCached)
    }

  @Test
  fun `dropping a chapter removes its file from the disk and keeps the rest`() =
    runBlocking {
      coEvery { bookRepository.fetchBook("book") } returns null
      server.enqueue(audio("bytes-f0"))
      server.enqueue(notFound())
      server.enqueue(audio("bytes-f1"))
      server.enqueue(libraries())
      manager.cacheMediaItem(book, AllItemsDownloadOption, channel, 0.0).toList()

      manager.dropCache(book, chapters.last())

      assertEquals("bytes-f0", properties.provideMediaCachePatch("book", "f0").readText())
      assertFalse(properties.provideMediaCachePatch("book", "f1").exists())
      coVerify { bookRepository.cacheBook(book, emptyList(), listOf(chapters.last())) }
    }

  private fun audio(content: String) =
    MockResponse
      .Builder()
      .code(200)
      .body(content)
      .build()

  private fun notFound() = MockResponse.Builder().code(404).build()

  private fun libraries() =
    MockResponse
      .Builder()
      .code(200)
      .body("""{"libraries":[{"id":"lib1","name":"Audio","mediaType":"book","displayOrder":1}]}""")
      .addHeader("Content-Type", "application/json")
      .build()

  private fun stubUriParsing() {
    mockkStatic(Uri::class)

    every { Uri.parse(any()) } answers {
      val parts = mutableListOf(firstArg<String>().trimEnd('/'))

      val uri = mockk<Uri>()
      val builder = mockk<Uri.Builder>()
      every { uri.buildUpon() } returns builder
      every { builder.appendPath(any()) } answers {
        parts.add("/" + firstArg<String>())
        builder
      }
      every { builder.build() } answers {
        val built = mockk<Uri>()
        every { built.toString() } returns parts.joinToString("")
        built
      }

      uri
    }
  }
}
