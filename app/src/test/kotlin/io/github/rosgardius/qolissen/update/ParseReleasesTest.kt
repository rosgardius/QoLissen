package io.github.rosgardius.qolissen.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

class ParseReleasesTest {
  private fun release(
    tag: String,
    name: String,
    apk: String?,
    draft: Boolean = false,
    prerelease: Boolean = false,
  ): String {
    val assets =
      listOfNotNull(
        """{"name":"QoLissen-1-mapping.prt","size":5,"browser_download_url":"https://x/map"}""",
        apk?.let { """{"name":"$it","size":11,"browser_download_url":"https://x/$it"}""" },
      ).joinToString(",")
    return """{"tag_name":"$tag","name":"$name","body":"notes $tag","draft":$draft,"prerelease":$prerelease,""" +
      """"published_at":"$PUBLISHED","assets":[$assets]}"""
  }

  @Test
  fun `keeps published releases with their APK, newest first`() {
    val json =
      "[" +
        listOf(
          release("v2", "QoLissen 2 (Lissen 1.13.7)", "QoLissen-2.apk"),
          release("v3", "QoLissen 3 (Lissen 1.13.8)", "QoLissen-3.apk", draft = true),
          release("v4", "QoLissen 4 (Lissen 1.13.8)", "QoLissen-4.apk", prerelease = true),
          release("v5", "QoLissen 5 (Lissen 1.13.8)", null),
          release("1.13.6-release", "Lissen", "QoLissen-1.apk"),
          release("v1", "QoLissen 1", "QoLissen-1.apk"),
        ).joinToString(",") + "]"

    val releases = parseReleases(json)

    assertEquals(listOf(2, 1), releases.map { it.number })
    assertEquals(
      UpdateRelease(2, "2 (Lissen 1.13.7)", "notes v2", "https://x/QoLissen-2.apk", 11, Instant.parse(PUBLISHED).toEpochMilli()),
      releases[0],
    )
    // the first release was titled without the upstream version
    assertEquals("1", releases[1].version)
  }

  @Test
  fun `percent moves in steps of five`() {
    assertEquals(0, steppedPercent(4, 100))
    assertEquals(5, steppedPercent(9, 100))
    assertEquals(45, steppedPercent(499, 1000))
    assertEquals(100, steppedPercent(1000, 1000))
    assertEquals(0, steppedPercent(10, 0))
  }
}

private const val PUBLISHED = "2026-12-05T13:26:25Z"
