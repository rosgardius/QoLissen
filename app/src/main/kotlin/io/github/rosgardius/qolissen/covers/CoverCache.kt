package io.github.rosgardius.qolissen.covers

import org.grakovne.lissen.content.cache.common.toFileKey
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Files of the short-term cover caches: atomic writes, a size limit that evicts the least recently used
 * covers, series covers named so that a replaced one can be found and removed, leftovers of interrupted work.
 */
object CoverCache {
  /** Book and author covers. */
  const val COVERS_LIMIT_BYTES = 100L * 1024 * 1024

  /** Composed series covers. */
  const val GROUP_COVERS_LIMIT_BYTES = 20L * 1024 * 1024

  /** A trimmed folder is brought down to this share of its limit, so the next trim is not one cover away. */
  private const val TRIM_TO = 0.8

  /** The last-use time of a cover is refreshed at most this often, to avoid a write on every look. */
  private const val TOUCH_INTERVAL_MS = 24 * 60 * 60 * 1000L

  /** Temp files younger than this may belong to work still running. */
  const val LEFTOVER_AGE_MS = 10 * 60 * 1000L

  private const val TEMP_SUFFIX = ".tmp"
  private const val PARTIAL_SUFFIX = ".partial"
  private const val KEY_LENGTH = 16

  /** Folder path to the size of its files as last known; -1 when not known yet. */
  private val sizes = ConcurrentHashMap<String, Long>()

  /** Writes through a temp file renamed over [dest], so a reader never sees half a cover. */
  fun writeAtomically(
    dest: File,
    write: (File) -> Unit,
  ) {
    val folder = dest.parentFile ?: throw IOException("no folder for $dest")
    folder.mkdirs()
    val temp = File.createTempFile("cover-", TEMP_SUFFIX, folder)
    try {
      write(temp)
      // Android renames over an existing file; the JVM on Windows does not
      if (!temp.renameTo(dest) && !(dest.delete() && temp.renameTo(dest))) {
        throw IOException("cannot move $temp to $dest")
      }
    } finally {
      temp.delete()
    }
  }

  /** Marks [file] as used now, for the eviction order. */
  fun touch(
    file: File,
    now: Long = System.currentTimeMillis(),
  ) {
    if (now - file.lastModified() > TOUCH_INTERVAL_MS) {
      file.setLastModified(now)
    }
  }

  /** Accounts a file just written to its folder and evicts the oldest covers when over [limitBytes]. */
  @Synchronized
  fun added(
    file: File,
    limitBytes: Long,
  ) {
    val folder = file.parentFile ?: return
    val key = folder.absolutePath
    val known = sizes[key]

    val size =
      when (known) {
        null -> folderSize(folder)
        else -> known + file.length()
      }
    sizes[key] = size

    if (size > limitBytes) trim(folder, limitBytes)
  }

  /** Deletes the least recently used files of [folder] until it is within [limitBytes]. */
  @Synchronized
  fun trim(
    folder: File,
    limitBytes: Long,
  ) {
    val files = folder.listFiles()?.filter { it.isFile }.orEmpty()
    var size = files.sumOf { it.length() }

    if (size > limitBytes) {
      val target = (limitBytes * TRIM_TO).toLong()
      var deleted = 0

      for (file in files.sortedBy { it.lastModified() }) {
        if (size <= target) break
        val length = file.length()
        if (file.delete()) {
          size -= length
          deleted++
        }
      }
      Timber.d("Trimmed cover cache ${folder.name}: $deleted files deleted, $size bytes left")
    }

    sizes[folder.absolutePath] = size
  }

  /** Forgets the known size of [folder], after it was cleared. */
  fun forget(folder: File) {
    sizes.remove(folder.absolutePath)
  }

  /** The composed cover of a series as these books make it up. */
  fun groupCoverFile(
    folder: File,
    groupId: String,
    coverItemIds: List<String>,
  ): File = folder.resolve(groupPrefix(groupId) + coverItemIds.joinToString(",").toFileKey().take(KEY_LENGTH))

  /** A cover of a series made while some of its books' covers could not be loaded: shown, never reused. */
  fun partialGroupCoverFile(
    folder: File,
    groupId: String,
    coverItemIds: List<String>,
  ): File = File(groupCoverFile(folder, groupId, coverItemIds).path + PARTIAL_SUFFIX)

  /** Deletes the other covers of the series of [current]: made from an earlier set of books, or partial. */
  fun deleteReplacedGroupCovers(
    current: File,
    groupId: String,
  ) {
    val prefix = groupPrefix(groupId)
    current
      .parentFile
      ?.listFiles { file -> file.name.startsWith(prefix) && file.name != current.name }
      ?.forEach { it.delete() }
  }

  /**
   * Deletes temp and partial files older than [LEFTOVER_AGE_MS] in [folder], and files whose names do not
   * match [isCurrentName] (an earlier naming).
   */
  fun deleteLeftovers(
    folder: File,
    now: Long = System.currentTimeMillis(),
    isCurrentName: (String) -> Boolean = { true },
  ): Int {
    val files = folder.listFiles()?.filter { it.isFile }.orEmpty()

    val leftovers =
      files.filter { file ->
        val temporary = file.name.endsWith(TEMP_SUFFIX) || file.name.endsWith(PARTIAL_SUFFIX)
        when {
          temporary -> now - file.lastModified() > LEFTOVER_AGE_MS
          else -> !isCurrentName(file.name)
        }
      }

    return leftovers.count { it.delete() }.also { if (it > 0) forget(folder) }
  }

  /** Whether [name] is a series cover named by [groupCoverFile]. */
  fun isGroupCoverName(name: String): Boolean = GROUP_NAME.matches(name)

  private fun groupPrefix(groupId: String) = groupId.toFileKey().take(KEY_LENGTH) + "-"

  private fun folderSize(folder: File): Long = folder.listFiles()?.sumOf { it.length() } ?: 0L

  private val GROUP_NAME = Regex("[0-9a-f]{$KEY_LENGTH}-[0-9a-f]{$KEY_LENGTH}")
}
