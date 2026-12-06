package org.grakovne.lissen.domain

import androidx.annotation.Keep
import java.io.Serializable

@Keep
data class ContentCachingTask(
  val itemId: String,
  val options: DownloadOption,
  val currentPosition: Double,
  val libraryType: LibraryType? = null,
  val sequential: Boolean = false,
  val seriesId: String? = null,
  val auto: Boolean = false, // QoLissen: automatic download of the playing book, runs beside the queue
  val title: String? = null, // QoLissen: shown in the download queue before the book is fetched
) : Serializable
