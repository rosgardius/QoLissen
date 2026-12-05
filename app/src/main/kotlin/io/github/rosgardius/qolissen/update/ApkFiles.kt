package io.github.rosgardius.qolissen.update

import android.content.Context
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** Downloaded update APKs: `QoLissen-N.apk.part` while downloading, `QoLissen-N.apk` when complete. */
@Singleton
class ApkStore
  @Inject
  constructor(
    @ApplicationContext context: Context,
  ) {
    private val dir = File(context.noBackupFilesDir, "updates")

    fun part(release: UpdateRelease) = File(dir, "QoLissen-${release.number}.apk.part")

    fun apk(release: UpdateRelease) = File(dir, "QoLissen-${release.number}.apk")

    fun isComplete(release: UpdateRelease) = apk(release).let { it.exists() && it.length() == release.apkSize }

    fun partBytes(release: UpdateRelease) = part(release).takeIf { it.exists() }?.length() ?: 0L

    fun usableSpace(): Long = dir.apply { mkdirs() }.usableSpace

    /** Removes every file but those of [keep]. */
    fun clean(keep: UpdateRelease? = null) {
      val kept = setOfNotNull(keep?.let { part(it).name }, keep?.let { apk(it).name })
      dir.listFiles()?.filter { it.name !in kept }?.forEach { it.delete() }
    }
  }

@Singleton
class ApkDownloader
  @Inject
  constructor(
    private val http: UpdateHttp,
    private val store: ApkStore,
  ) {
    /**
     * Downloads [release], continuing a partial file, and returns the complete APK. Cancellation
     * keeps the partial file for a later resume. [onProgress] gets the bytes on disk.
     */
    suspend fun download(
      release: UpdateRelease,
      onProgress: (Long) -> Unit,
    ): File =
      withContext(Dispatchers.IO) {
        val target = store.apk(release)
        if (store.isComplete(release)) return@withContext target

        val part = store.part(release)
        var offset = store.partBytes(release)
        if (offset > release.apkSize) {
          part.delete()
          offset = 0L
        }
        if (store.usableSpace() < release.apkSize - offset + SPACE_MARGIN) throw UpdateException(UpdateError.STORAGE)

        val request =
          Request
            .Builder()
            .url(release.apkUrl)
            .apply { if (offset > 0) header("Range", "bytes=$offset-") }
            .build()
        val call = http.client.newCall(request)

        try {
          coroutineScope {
            // a blocked read only ends when the call is cancelled
            val canceller =
              launch {
                try {
                  awaitCancellation()
                } finally {
                  call.cancel()
                }
              }

            try {
              call.execute().use { response ->
                val append =
                  when (response.code) {
                    206 -> true
                    200 -> false
                    else -> throw UpdateException(UpdateError.GITHUB)
                  }
                var written = if (append) offset else 0L
                onProgress(written)

                FileOutputStream(part, append).use { output ->
                  response.body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                      ensureActive()
                      val read = input.read(buffer)
                      if (read < 0) break
                      output.write(buffer, 0, read)
                      written += read
                      onProgress(written)
                    }
                  }
                }
              }
            } finally {
              canceller.cancel()
            }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: UpdateException) {
          throw e
        } catch (e: IOException) {
          ensureActive()
          val error =
            when {
              e.message?.contains("ENOSPC") == true -> UpdateError.STORAGE
              else -> http.errorOf(e)
            }
          throw UpdateException(error, e)
        }

        if (part.length() != release.apkSize) {
          part.delete()
          throw UpdateException(UpdateError.BAD_APK)
        }
        if (!part.renameTo(target)) throw UpdateException(UpdateError.STORAGE)
        target
      }

    companion object {
      private const val BUFFER_SIZE = 64 * 1024
      private const val SPACE_MARGIN = 10L * 1024 * 1024
    }
  }

@Singleton
class ApkVerifier
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
  ) {
    /** The APK must be this app at [release]'s versionCode, signed with the installed key. */
    fun verify(
      apk: File,
      release: UpdateRelease,
    ) {
      val packageManager = context.packageManager
      val archive =
        packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
          ?: throw UpdateException(UpdateError.BAD_APK)

      if (archive.packageName != context.packageName) throw UpdateException(UpdateError.BAD_APK)
      if (archive.longVersionCode != release.number.toLong()) throw UpdateException(UpdateError.BAD_APK)

      val installed = packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
      val archiveSigners =
        archive.signingInfo
          ?.apkContentsSigners
          ?.toSet()
          .orEmpty()
      val installedSigners =
        installed.signingInfo
          ?.apkContentsSigners
          ?.toSet()
          .orEmpty()
      if (archiveSigners.isEmpty() || archiveSigners != installedSigners) throw UpdateException(UpdateError.SIGNATURE)
    }
  }
