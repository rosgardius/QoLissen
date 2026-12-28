package io.github.rosgardius.qolissen.finished

import org.grakovne.lissen.content.cache.persistent.dao.CachedFinishedMarkDao

/**
 * Runs [action] without the marks the user set or dropped in the player for [itemIds]: Lissen sends them again after
 * later reports, and so would undo what [action] does on the server. They come back when it returns false.
 */
internal suspend fun CachedFinishedMarkDao.withoutMarks(
  itemIds: Collection<String>,
  action: suspend () -> Boolean,
): Boolean {
  val marks = itemIds.mapNotNull { fetchByLibraryItemId(it) }
  marks.forEach { delete(it.libraryItemId, it.syncState) }

  return action().also { done -> if (done.not()) marks.forEach { upsert(it) } }
}
