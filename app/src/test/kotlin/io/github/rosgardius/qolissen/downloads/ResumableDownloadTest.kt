package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ResumableDownloadTest {
  private val server = MockWebServer()

  @TempDir
  lateinit var dir: File

  private val dest get() = File(dir, "book/f0")
  private val part get() = File(dir, "book/f0.part")
  private val etag get() = File(dir, "book/f0.etag")

  private val content = (0 until 100_000).map { ('a' + it % 26) }.joinToString("")
  private val size = content.length.toLong()

  private var network = true
  private val counted = mutableListOf<Long>()
  private var received = 0

  private val download = ResumableDownload(OkHttpClient(), { network }, { received++ })

  @BeforeEach
  fun setUp() = server.start()

  @AfterEach
  fun tearDown() = server.close()

  private fun fetch(size: Long? = this.size) = runBlocking { download.fetch(server.url("/file").toString(), dest, size) { counted += it } }

  private fun full(body: String = content) =
    MockResponse
      .Builder()
      .code(200)
      .addHeader("ETag", "W/\"v1\"")
      .body(body)
      .build()

  private fun partial(from: Int) =
    MockResponse
      .Builder()
      .code(206)
      .addHeader("ETag", "W/\"v1\"")
      .addHeader("Content-Range", "bytes $from-${content.length - 1}/${content.length}")
      .body(content.substring(from))
      .build()

  private fun leavePart(length: Int) {
    part.parentFile!!.mkdirs()
    part.writeText(content.substring(0, length))
    etag.writeText("W/\"v1\"")
  }

  @Test
  fun `fetches a file whole and leaves no part behind`() {
    server.enqueue(full())

    fetch()

    assertEquals(content, dest.readText())
    assertFalse(part.exists())
    assertFalse(etag.exists())
    assertEquals(size, counted.sum())
    assertTrue(received > 0)
    assertEquals("identity", server.takeRequest().headers["Accept-Encoding"])
  }

  @Test
  fun `a connection lost mid-file keeps the part and its etag`() {
    server.enqueue(
      MockResponse
        .Builder()
        .code(200)
        .addHeader("ETag", "W/\"v1\"")
        .body(content)
        .onResponseBody(SocketEffect.ShutdownConnection)
        .build(),
    )

    val stopped = assertThrows<DownloadStopped> { fetch() }

    assertEquals(StopReason.SERVER_UNREACHABLE, stopped.reason)
    assertFalse(dest.exists())
    assertTrue(part.length() in 1 until size, "${part.length()}")
    assertEquals(content.substring(0, part.length().toInt()), part.readText())
    assertEquals("W/\"v1\"", etag.readText())
  }

  @Test
  fun `a lost connection without a network waits for the network`() {
    network = false
    server.enqueue(full().newBuilder().onResponseBody(SocketEffect.ShutdownConnection).build())

    assertEquals(StopReason.NO_NETWORK, assertThrows<DownloadStopped> { fetch() }.reason)
  }

  @Test
  fun `the next attempt continues from the byte it stopped at`() {
    leavePart(40_000)
    server.enqueue(partial(40_000))

    fetch()

    val request = server.takeRequest()
    assertEquals("bytes=40000-", request.headers["Range"])
    assertEquals("W/\"v1\"", request.headers["If-Range"])
    assertEquals(content, dest.readText())
    assertEquals(size, counted.sum())
    assertFalse(part.exists())
  }

  @Test
  fun `a whole file instead of the range replaces the part`() {
    leavePart(40_000)
    val changed = content.reversed()
    server.enqueue(full(changed).newBuilder().setHeader("ETag", "W/\"v2\"").build())

    fetch()

    assertEquals(changed, dest.readText())
    assertEquals(size, counted.sum())
  }

  @Test
  fun `a range from another byte starts the file over`() {
    leavePart(40_000)
    server.enqueue(partial(30_000))
    server.enqueue(full())

    fetch()

    assertEquals("bytes=40000-", server.takeRequest().headers["Range"])
    assertNull(server.takeRequest().headers["Range"])
    assertEquals(content, dest.readText())
  }

  @Test
  fun `a refused range starts the file over once`() {
    leavePart(40_000)
    server.enqueue(MockResponse.Builder().code(416).build())
    server.enqueue(full())

    fetch()

    assertEquals("bytes=40000-", server.takeRequest().headers["Range"])
    assertNull(server.takeRequest().headers["Range"])
    assertEquals(content, dest.readText())
  }

  @Test
  fun `a part without an etag is not continued`() {
    leavePart(40_000)
    etag.delete()
    server.enqueue(full())

    fetch()

    assertNull(server.takeRequest().headers["Range"])
    assertEquals(content, dest.readText())
  }

  @Test
  fun `a file of the wrong size fails the book and is not kept`() {
    server.enqueue(full(content.dropLast(1)))

    val stopped = assertThrows<DownloadStopped> { fetch() }

    assertEquals(StopReason.BOOK_FAILED, stopped.reason)
    assertFalse(dest.exists())
    assertFalse(part.exists())
  }

  @Test
  fun `a complete file on disk is counted and not fetched again`() {
    dest.parentFile!!.mkdirs()
    dest.writeText(content)

    fetch()

    assertEquals(0, server.requestCount)
    assertEquals(listOf(size), counted)
  }

  @Test
  fun `a file on disk of another size is fetched again`() {
    dest.parentFile!!.mkdirs()
    dest.writeText("old")
    server.enqueue(full())

    fetch()

    assertEquals(content, dest.readText())
  }

  @Test
  fun `server answers are told apart`() {
    server.enqueue(MockResponse.Builder().code(404).build())
    server.enqueue(MockResponse.Builder().code(503).build())
    server.enqueue(MockResponse.Builder().code(401).build())

    assertEquals(StopReason.BOOK_FAILED, assertThrows<DownloadStopped> { fetch() }.reason)
    assertEquals(StopReason.SERVER_UNREACHABLE, assertThrows<DownloadStopped> { fetch() }.reason)
    assertEquals(StopReason.UNAUTHORIZED, assertThrows<DownloadStopped> { fetch() }.reason)
  }

  @Test
  fun `an unreachable host waits for the server`() {
    val url = server.url("/file").toString()
    server.close()

    val stopped =
      assertThrows<DownloadStopped> { runBlocking { download.fetch(url, dest, size) { counted += it } } }

    assertEquals(StopReason.SERVER_UNREACHABLE, stopped.reason)
  }

  @Test
  fun `reads time out after 30 seconds`() {
    assertEquals(30_000, ResumableDownload(OkHttpClient(), { true }).readTimeoutMillis())
  }
}
