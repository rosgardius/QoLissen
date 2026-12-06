package io.github.rosgardius.qolissen.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

class ParseReleasesTest {
  @Test
  fun `reads the releases of the manifest, newest first`() {
    val json =
      """
      {
        "format": 1,
        "releases": [
          {
            "number": 1,
            "version": "1 (Lissen 1.13.6)",
            "apk": { "url": "https://x/QoLissen-1.apk", "size": 10 }
          },
          {
            "number": 2,
            "version": "2 (Lissen 1.13.6)",
            "published": "$PUBLISHED",
            "apk": { "url": "https://x/QoLissen-2.apk", "size": 11 },
            "notes": { "en": "## New\n- a thing", "ru": "## Новое\n- штука" },
            "unknown": true
          }
        ]
      }
      """.trimIndent()

    val releases = parseManifest(json)

    assertEquals(listOf(2, 1), releases.map { it.number })
    assertEquals(
      UpdateRelease(
        number = 2,
        version = "2 (Lissen 1.13.6)",
        notes = mapOf("en" to "## New\n- a thing", "ru" to "## Новое\n- штука"),
        apkUrl = "https://x/QoLissen-2.apk",
        apkSize = 11,
        publishedAt = Instant.parse(PUBLISHED).toEpochMilli(),
      ),
      releases[0],
    )
    assertEquals(emptyMap<String, String>(), releases[1].notes)
    assertEquals(null, releases[1].publishedAt)
  }

  @Test
  fun `percent is whole and rounded down`() {
    assertEquals(0, downloadPercent(9, 1000))
    assertEquals(9, downloadPercent(9, 100))
    assertEquals(49, downloadPercent(499, 1000))
    assertEquals(100, downloadPercent(1000, 1000))
    assertEquals(0, downloadPercent(10, 0))
  }
}

private const val PUBLISHED = "2026-12-05T13:26:25Z"
