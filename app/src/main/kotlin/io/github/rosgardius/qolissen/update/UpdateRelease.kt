package io.github.rosgardius.qolissen.update

import com.squareup.moshi.JsonClass

/**
 * A published QoLissen release. [number] is the fork release number N, which is also its
 * versionCode; [version] is the full versionName, "N (Lissen X.Y.Z)".
 */
@JsonClass(generateAdapter = true)
data class UpdateRelease(
  val number: Int,
  val version: String,
  /** The release notes by language code; empty in releases cached by older builds. */
  val notes: Map<String, String> = emptyMap(),
  val apkUrl: String,
  val apkSize: Long,
  /** When the release was published, epoch millis; absent in releases cached by older builds. */
  val publishedAt: Long? = null,
)

enum class UpdateError {
  NO_NETWORK,
  GITHUB,
  RATE_LIMIT,
  STORAGE,
  BAD_APK,
  SIGNATURE,
  INSTALL_CANCELLED,
  UNKNOWN,
}

class UpdateException(
  val error: UpdateError,
  cause: Throwable? = null,
) : Exception(error.name, cause)

enum class UpdateStage { CHECK, DOWNLOAD, INSTALL }

sealed interface UpdateStatus {
  /** Nothing newer is known. */
  data object Idle : UpdateStatus

  data object Checking : UpdateStatus

  data class Available(
    val release: UpdateRelease,
  ) : UpdateStatus

  /** [percent] changes at most every [PROGRESS_INTERVAL_MS]. */
  data class Downloading(
    val release: UpdateRelease,
    val percent: Int,
    val paused: Boolean,
  ) : UpdateStatus

  /** [deferred]: the automatic install waits until the book is put away. */
  data class Downloaded(
    val release: UpdateRelease,
    val deferred: Boolean = false,
  ) : UpdateStatus

  data class Installing(
    val release: UpdateRelease,
  ) : UpdateStatus

  data class Failed(
    val stage: UpdateStage,
    val error: UpdateError,
    val release: UpdateRelease?,
  ) : UpdateStatus

  companion object {
    /** How often the download progress may change: a slow download still shows that it moves. */
    const val PROGRESS_INTERVAL_MS = 500L
  }
}

data class UpdateState(
  val status: UpdateStatus,
  /** Every release the last check saw, newest first. */
  val all: List<UpdateRelease>,
  /** The installed release number (versionCode). */
  val installed: Int,
  val lastCheckAt: Long?,
  val autoCheck: Boolean,
  val autoInstall: Boolean,
) {
  /** Releases newer than the installed one, newest first. */
  val newer: List<UpdateRelease> get() = all.filter { it.number > installed }

  /** The installed release, when the last check saw it. */
  val current: UpdateRelease? get() = all.firstOrNull { it.number == installed }

  val latest: UpdateRelease? get() = newer.firstOrNull()
}

/** [downloaded] of [total] bytes as a whole percent, rounded down. */
fun downloadPercent(
  downloaded: Long,
  total: Long,
): Int {
  if (total <= 0) return 0
  return (downloaded.coerceIn(0, total) * 100 / total).toInt()
}
