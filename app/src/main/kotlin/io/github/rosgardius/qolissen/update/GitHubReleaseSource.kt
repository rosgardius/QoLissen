package io.github.rosgardius.qolissen.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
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

@JsonClass(generateAdapter = true)
internal data class GitHubRelease(
  @Json(name = "tag_name") val tagName: String,
  val name: String?,
  val body: String?,
  val draft: Boolean = false,
  val prerelease: Boolean = false,
  val assets: List<GitHubAsset> = emptyList(),
  @Json(name = "published_at") val publishedAt: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class GitHubAsset(
  val name: String,
  val size: Long,
  @Json(name = "browser_download_url") val downloadUrl: String,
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

@Singleton
class GitHubReleaseSource
  @Inject
  constructor(
    private val http: UpdateHttp,
  ) {
    suspend fun fetch(): List<UpdateRelease> =
      withContext(Dispatchers.IO) {
        val request =
          Request
            .Builder()
            .url("${BuildConfig.QOLISSEN_UPDATE_API}/releases?per_page=$PAGE_SIZE")
            .header("Accept", "application/vnd.github+json")
            .build()

        val json =
          try {
            http.client.newCall(request).execute().use { response ->
              val limited = response.code == 403 || response.code == 429
              if (limited && response.header("x-ratelimit-remaining") == "0") throw UpdateException(UpdateError.RATE_LIMIT)
              if (!response.isSuccessful) throw UpdateException(UpdateError.GITHUB)
              response.body.string()
            }
          } catch (e: IOException) {
            throw UpdateException(http.errorOf(e), e)
          }

        try {
          parseReleases(json)
        } catch (e: JsonDataException) {
          throw UpdateException(UpdateError.GITHUB, e)
        } catch (e: IOException) {
          throw UpdateException(UpdateError.GITHUB, e)
        }
      }

    companion object {
      private const val PAGE_SIZE = 100
    }
  }

private val tag = Regex("^v(\\d+)$")

private val releasesAdapter =
  Moshi
    .Builder()
    .build()
    .adapter<List<GitHubRelease>>(Types.newParameterizedType(List::class.java, GitHubRelease::class.java))

/** Published releases `vN` that carry `QoLissen-N.apk`, newest first. */
internal fun parseReleases(json: String): List<UpdateRelease> =
  releasesAdapter
    .fromJson(json)
    .orEmpty()
    .asSequence()
    .filter { !it.draft && !it.prerelease }
    .mapNotNull { release ->
      val number =
        tag
          .matchEntire(release.tagName)
          ?.groupValues
          ?.get(1)
          ?.toIntOrNull() ?: return@mapNotNull null
      val apk = release.assets.firstOrNull { it.name == "QoLissen-$number.apk" } ?: return@mapNotNull null
      UpdateRelease(
        number = number,
        // the title is "QoLissen N (Lissen X.Y.Z)"; the first releases were titled "QoLissen N"
        version =
          release.name
            ?.removePrefix("QoLissen")
            ?.trim()
            ?.takeIf { it.isNotEmpty() } ?: number.toString(),
        body = release.body.orEmpty(),
        apkUrl = apk.downloadUrl,
        apkSize = apk.size,
        publishedAt = release.publishedAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
      )
    }.sortedByDescending { it.number }
    .toList()
