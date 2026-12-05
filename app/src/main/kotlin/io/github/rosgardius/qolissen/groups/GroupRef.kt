package io.github.rosgardius.qolissen.groups

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import org.grakovne.lissen.domain.LibraryEntry

enum class GroupKind {
  SERIES,
  AUTHOR,
  GENRE,
  NARRATOR,
  PLAYLIST,
}

/** What the group screen is given: enough to show its header at once and to fetch its books again. */
data class GroupRef(
  val kind: GroupKind,
  val id: String,
  val title: String,
  val subtitle: String? = null,
  val coverItemIds: List<String> = emptyList(),
)

fun LibraryEntry.toGroupRef(): GroupRef? =
  when (this) {
    is LibraryEntry.SeriesEntry -> GroupRef(GroupKind.SERIES, id, title, author?.takeIf { it.isNotBlank() }, coverItemIds)
    is LibraryEntry.AuthorEntry -> GroupRef(GroupKind.AUTHOR, id, name)
    is LibraryEntry.GenreEntry -> GroupRef(GroupKind.GENRE, id, name)
    is LibraryEntry.NarratorEntry -> GroupRef(GroupKind.NARRATOR, id, name)
    is LibraryEntry.PlaylistEntry -> GroupRef(GroupKind.PLAYLIST, id, name, coverItemIds = coverItemIds)
    is LibraryEntry.BookEntry -> null
  }

private const val ROUTE_GROUP = "qolissen_group"
private const val ARG_KIND = "kind"
private const val ARG_ID = "id"
private const val ARG_TITLE = "title"
private const val ARG_SUBTITLE = "subtitle"
private const val ARG_COVERS = "covers"

internal val GROUP_PATH_ARGS = listOf(ARG_KIND, ARG_ID)
internal val GROUP_QUERY_ARGS = listOf(ARG_TITLE, ARG_SUBTITLE, ARG_COVERS)

internal const val ROUTE_GROUP_PATTERN =
  "$ROUTE_GROUP/{$ARG_KIND}/{$ARG_ID}?$ARG_TITLE={$ARG_TITLE}&$ARG_SUBTITLE={$ARG_SUBTITLE}&$ARG_COVERS={$ARG_COVERS}"

fun groupRoute(ref: GroupRef): String =
  buildString {
    append("$ROUTE_GROUP/${ref.kind.name}/${Uri.encode(ref.id)}")
    append("?$ARG_TITLE=${Uri.encode(ref.title)}")
    append("&$ARG_SUBTITLE=${Uri.encode(ref.subtitle.orEmpty())}")
    append("&$ARG_COVERS=${Uri.encode(ref.coverItemIds.joinToString(","))}")
  }

fun SavedStateHandle.groupRef(): GroupRef? {
  val kind = get<String>(ARG_KIND)?.let { name -> GroupKind.entries.firstOrNull { it.name == name } } ?: return null
  val id = get<String>(ARG_ID) ?: return null

  return GroupRef(
    kind = kind,
    id = id,
    title = get<String>(ARG_TITLE).orEmpty(),
    subtitle = get<String>(ARG_SUBTITLE)?.takeIf { it.isNotBlank() },
    coverItemIds = get<String>(ARG_COVERS)?.split(",")?.filter { it.isNotBlank() }.orEmpty(),
  )
}
