package io.github.rosgardius.qolissen.downloads

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What one run of the download service already fetched for every book: the library list and author images
 * are the same for all books of a series, so they are fetched once per run. Reset when the service stops.
 */
@Singleton
class DownloadRun
  @Inject
  constructor() {
    @Volatile
    var librariesCached = false

    private val authorIds = ConcurrentHashMap.newKeySet<String>()

    /** True the first time the author is seen in this run. */
    fun claimAuthor(authorId: String): Boolean = authorIds.add(authorId)

    fun reset() {
      librariesCached = false
      authorIds.clear()
    }
  }
