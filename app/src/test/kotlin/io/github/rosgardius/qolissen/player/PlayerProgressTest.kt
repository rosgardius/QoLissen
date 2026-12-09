package io.github.rosgardius.qolissen.player

import io.github.rosgardius.qolissen.groups.BookFacts
import io.github.rosgardius.qolissen.groups.GroupKind
import io.github.rosgardius.qolissen.groups.GroupRef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlayerProgressTest {
  private val ref = GroupRef(GroupKind.SERIES, "s", "Saga")

  @Test
  fun `the book span keeps the position within the book`() {
    assertEquals(ProgressSpan(100.0, 1000.0), bookSpan(100.0, 1000.0))
    assertEquals(ProgressSpan(1000.0, 1000.0), bookSpan(1500.0, 1000.0))
    assertEquals(ProgressSpan(0.0, 1000.0), bookSpan(Double.NaN, 1000.0))
    assertNull(bookSpan(10.0, 0.0))
  }

  @Test
  fun `the percent is rounded down and 100 only at the end`() {
    assertEquals(11, ProgressSpan(4325.0, 38700.0).percent)
    assertEquals(99, ProgressSpan(999.0, 1000.0).percent)
    assertEquals(100, ProgressSpan(1000.0, 1000.0).percent)
  }

  @Test
  fun `every value is divided by the speed and the percent stays`() {
    val span = ProgressSpan(3000.0, 6000.0).atSpeed(1.5f)
    assertEquals(2000.0, span.elapsed, 1e-9)
    assertEquals(4000.0, span.duration, 1e-9)
    assertEquals(2000.0, span.remaining, 1e-9)
    assertEquals(50, span.percent)
    assertEquals(ProgressSpan(10.0, 20.0), ProgressSpan(10.0, 20.0).atSpeed(0f))
  }

  @Test
  fun `the series counts the books before the live one as listened and the rest as not`() {
    val series =
      SeriesProgress(
        ref = ref,
        bookIds = listOf("a", "b", "c"),
        facts =
          mapOf(
            "a" to BookFacts(duration = 100.0, position = 0.0, finished = false),
            "c" to BookFacts(duration = 300.0, position = 300.0, finished = true),
          ),
      )

    assertEquals(2 to 3, series.position("b"))
    assertEquals(ProgressSpan(100.0 + 50.0, 600.0), series.span("b", ProgressSpan(50.0, 200.0)))
    assertEquals(
      ProgressSpan(0.0, 600.0),
      series.copy(facts = series.facts + ("b" to BookFacts(200.0, 0.0, false))).span("a", ProgressSpan(0.0, 100.0)),
    )
  }

  @Test
  fun `the series has no totals while a book is unknown`() {
    val series = SeriesProgress(ref, listOf("a", "b"), mapOf("a" to BookFacts(100.0, 0.0, false)))
    assertNull(series.span("a", ProgressSpan(0.0, 100.0)))
    assertNull(SeriesProgress(ref).position("a"))
    assertNull(SeriesProgress(ref, listOf("a")).position("x"))
    assertNull(SeriesProgress(ref, listOf("a")).span("x", ProgressSpan(0.0, 1.0)))
  }

  @Test
  fun `time parts are whole hours, minutes and seconds`() {
    assertEquals(TimeParts(1, 12, 5), timeParts(4325.9))
    assertEquals(TimeParts(0, 0, 59), timeParts(59.0))
    assertEquals(TimeParts(10, 0, 0), timeParts(36000.0))
    assertEquals(TimeParts(0, 0, 0), timeParts(-5.0))
    assertEquals(TimeParts(0, 0, 0), timeParts(Double.NaN))
  }
}
