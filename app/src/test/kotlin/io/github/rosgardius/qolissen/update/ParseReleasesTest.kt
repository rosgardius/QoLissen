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
  fun `percent moves in steps of five`() {
    assertEquals(0, steppedPercent(4, 100))
    assertEquals(5, steppedPercent(9, 100))
    assertEquals(45, steppedPercent(499, 1000))
    assertEquals(100, steppedPercent(1000, 1000))
    assertEquals(0, steppedPercent(10, 0))
  }
}

private const val PUBLISHED = "2026-12-05T13:26:25Z"
