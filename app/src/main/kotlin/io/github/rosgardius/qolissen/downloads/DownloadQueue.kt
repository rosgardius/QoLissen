package io.github.rosgardius.qolissen.downloads

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.makeDownloadOption
import org.grakovne.lissen.domain.makeId
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** A book waiting for download or being downloaded. [key] tells apart two requests for the same book. */
@JsonClass(generateAdapter = true)
data class QueuedDownload(
  val key: String,
  val itemId: String,
  val option: String,
  val position: Double,
  val libraryType: LibraryType?,
  val seriesId: String?,
  val auto: Boolean,
)

fun ContentCachingTask.toQueued(key: String = UUID.randomUUID().toString()) =
  QueuedDownload(
    key = key,
    itemId = itemId,
    option = options.makeId(),
    position = currentPosition,
    libraryType = libraryType,
    seriesId = seriesId,
    auto = auto,
  )

/** Null when the option is not known to this version of the app. */
fun QueuedDownload.toTask(): ContentCachingTask? =
  option.makeDownloadOption()?.let {
    ContentCachingTask(
      itemId = itemId,
      options = it,
      currentPosition = position,
      libraryType = libraryType,
      sequential = !auto,
      seriesId = seriesId,
      auto = auto,
    )
  }

@JsonClass(generateAdapter = true)
internal data class QueueFile(
  val version: Int = 1,
  val entries: List<QueuedDownload>,
)

/** The queue on disk: written whole to a temporary file and renamed over the old one. */
class DownloadQueueStore(
  private val file: File,
) {
  private val adapter = Moshi.Builder().build().adapter(QueueFile::class.java)

  fun read(): List<QueuedDownload> {
    if (!file.exists()) return emptyList()

    return try {
      adapter.fromJson(file.readText())?.entries.orEmpty()
    } catch (e: Exception) {
      Timber.w(e, "Download queue file is unreadable, starting with an empty queue")
      emptyList()
    }
  }

  fun write(entries: List<QueuedDownload>) {
    val temp = File(file.parentFile, "${file.name}.tmp")

    try {
      temp.writeText(adapter.toJson(QueueFile(entries = entries)))
      Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: IOException) {
      Timber.e(e, "Unable to save the download queue")
      temp.delete()
    }
  }
}

/**
 * Every requested download, in the order of requests, kept on disk so that it outlives the process.
 * Holds at most one entry per book: a new request for a book replaces its entry and goes to the end.
 * An entry is removed when its download ends or is cancelled, and stays when the service is torn down.
 */
@Singleton
class DownloadQueue internal constructor(
  private val store: DownloadQueueStore,
  writeDispatcher: CoroutineDispatcher,
) {
  @Inject
  constructor(
    @ApplicationContext context: Context,
  ) : this(DownloadQueueStore(File(context.filesDir, FILE_NAME)), Dispatchers.IO)

  private val _entries = MutableStateFlow(store.read())
  val entries: StateFlow<List<QueuedDownload>> = _entries.asStateFlow()

  // every change is sent here under the lock, so the file gets the latest state even before the writer starts
  private val writes = Channel<List<QueuedDownload>>(Channel.CONFLATED)

  init {
    CoroutineScope(SupervisorJob() + writeDispatcher).launch {
      for (snapshot in writes) store.write(snapshot)
    }
  }

  private inline fun change(transform: (List<QueuedDownload>) -> List<QueuedDownload>) {
    synchronized(this) {
      val current = _entries.value
      val next = transform(current)
      if (next == current) return
      _entries.value = next
      writes.trySend(next)
    }
  }

  /**
   * Queues [task] and returns its entry, or null when it is an automatic download of a book the user already queued:
   * the user's request is kept, the automatic one would replace it with fewer chapters.
   */
  fun put(task: ContentCachingTask): QueuedDownload? {
    var added: QueuedDownload? = null

    change { current ->
      val existing = current.find { it.itemId == task.itemId }

      when {
        task.auto && existing != null && !existing.auto -> {
          current
        }

        else -> {
          val entry = task.toQueued()
          added = entry
          current.filterNot { it.itemId == task.itemId } + entry
        }
      }
    }

    return added
  }

  /** Removes the entry only if it is still the one with [key]: a newer request for the book stays. */
  fun remove(key: String) = change { current -> current.filterNot { it.key == key } }

  fun clear() = change { emptyList() }

  fun contains(itemId: String): Boolean = _entries.value.any { it.itemId == itemId }

  companion object {
    const val FILE_NAME = "qol_downloads.json"
  }
}
