package io.github.rosgardius.qolissen.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.grakovne.lissen.BuildConfig
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `qolissen.json`, attached to every release: all releases so far, newest first. The release
 * workflow builds it from the previous release's copy and the notes in `release-notes/`.
 */
@JsonClass(generateAdapter = true)
internal data class ReleaseManifest(
  val releases: List<ManifestRelease> = emptyList(),
)

@JsonClass(generateAdapter = true)
internal data class ManifestRelease(
  val number: Int,
  /** "N (Lissen X.Y.Z)". */
  val version: String,
  /** ISO 8601, UTC. */
  val published: String? = null,
  val apk: ManifestApk,
  /** Markdown by language code: "en", "ru". */
  val notes: Map<String, String> = emptyMap(),
)

@JsonClass(generateAdapter = true)
internal data class ManifestApk(
  val url: String,
  val size: Long,
)

/** HTTP for the updater: GitHub only, apart from the client that talks to the ABS server. */
@Singleton
class UpdateHttp
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
  ) {
    val client: OkHttpClient =
      OkHttpClient
        .Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
          chain.proceed(
            chain
              .request()
              .newBuilder()
              .header("User-Agent", "QoLissen/${BuildConfig.VERSION_CODE}")
              .build(),
          )
        }.build()

    /** The error of a failed request: no network at all, or GitHub itself. */
    fun errorOf(e: IOException): UpdateError =
      when (hasInternet()) {
        true -> UpdateError.GITHUB
        false -> UpdateError.NO_NETWORK
      }

    private fun hasInternet(): Boolean {
      val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
      val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
      return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
  }

/**
 * Reads the release manifest of the latest release. The address is not GitHub's API, so the
 * API's 60 requests an hour do not apply, and the file is asked with its ETag: until a new
 * release comes out, GitHub answers 304 without the file.
 */
@Singleton
class GitHubReleaseSource
  @Inject
  constructor(
    private val http: UpdateHttp,
    private val prefs: UpdatePreferences,
  ) {
    suspend fun fetch(): List<UpdateRelease> =
      withContext(Dispatchers.IO) {
        val cached = prefs.manifest
        val request =
          Request
            .Builder()
            .url(BuildConfig.QOLISSEN_UPDATE_URL)
            .apply { prefs.manifestEtag?.takeIf { cached != null }?.let { header("If-None-Match", it) } }
            .build()

        // the response, and its ETag when it is a new file
        val (json, etag) =
          try {
            http.client.newCall(request).execute().use { response ->
              when {
                response.code == HTTP_NOT_MODIFIED && cached != null -> cached to null
                response.code == HTTP_TOO_MANY_REQUESTS -> throw UpdateException(UpdateError.RATE_LIMIT)
                !response.isSuccessful -> throw UpdateException(UpdateError.GITHUB)
                else -> response.body.string() to response.header("ETag")
              }
            }
          } catch (e: IOException) {
            throw UpdateException(http.errorOf(e), e)
          }

        val releases =
          try {
            parseManifest(json)
          } catch (e: JsonDataException) {
            throw UpdateException(UpdateError.GITHUB, e)
          } catch (e: IOException) {
            throw UpdateException(UpdateError.GITHUB, e)
          }

        if (json !== cached) {
          prefs.manifest = json
          prefs.manifestEtag = etag
        }
        releases
      }

    companion object {
      private const val HTTP_NOT_MODIFIED = 304
      private const val HTTP_TOO_MANY_REQUESTS = 429
    }
  }

private val manifestAdapter = Moshi.Builder().build().adapter(ReleaseManifest::class.java)

/** The releases of a manifest, newest first. */
internal fun parseManifest(json: String): List<UpdateRelease> =
  manifestAdapter
    .fromJson(json)
    ?.releases
    .orEmpty()
    .map { release ->
      UpdateRelease(
        number = release.number,
        version = release.version,
        notes = release.notes,
        apkUrl = release.apk.url,
        apkSize = release.apk.size,
        publishedAt = release.published?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
      )
    }.sortedByDescending { it.number }
