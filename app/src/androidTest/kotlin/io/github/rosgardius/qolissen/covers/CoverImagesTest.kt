package io.github.rosgardius.qolissen.covers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CoverImagesTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val folder = File(context.cacheDir, "cover-images-test").apply { deleteRecursively() }

  @Test
  fun keepsASquareCoverThatFitsAsItCame() {
    val source = image("square.png", 1000, 1001, Bitmap.CompressFormat.PNG)
    val dest = File(folder, "dest")

    CoverImages.prepare(source, dest, context)

    assertArrayEquals(source.readBytes(), dest.readBytes())
  }

  @Test
  fun scalesALargeNearlySquareCoverToASquareJpeg() {
    val dest = File(folder, "dest")

    CoverImages.prepare(image("large.png", 3000, 3002, Bitmap.CompressFormat.PNG), dest, context)

    assertImage(dest, 1024, 1024, "image/jpeg")
  }

  @Test
  fun putsATallCoverOnASquareBackdrop() {
    val dest = File(folder, "dest")

    CoverImages.prepare(image("tall.jpg", 800, 1200, Bitmap.CompressFormat.JPEG), dest, context)

    assertImage(dest, 1024, 1024, "image/jpeg")
    val bitmap = BitmapFactory.decodeFile(dest.path)
    // the cover itself in the middle, the blurred backdrop of the same color at the sides
    assertEquals(Color.RED, nearest(bitmap.getPixel(512, 512)))
    assertEquals(Color.RED, nearest(bitmap.getPixel(10, 512)))
  }

  @Test
  fun keepsWhatCannotBeDecoded() {
    val source = File(folder.apply { mkdirs() }, "text").apply { writeText("not an image") }
    val dest = File(folder, "dest")

    CoverImages.prepare(source, dest, context)

    assertEquals("not an image", dest.readText())
  }

  private fun image(
    name: String,
    width: Int,
    height: Int,
    format: Bitmap.CompressFormat,
  ): File {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).drawColor(Color.RED)
    folder.mkdirs()
    return File(folder, name).apply { outputStream().use { bitmap.compress(format, 95, it) } }
  }

  private fun assertImage(
    file: File,
    width: Int,
    height: Int,
    mimeType: String,
  ) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    assertEquals(width, bounds.outWidth)
    assertEquals(height, bounds.outHeight)
    assertEquals(mimeType, bounds.outMimeType)
  }

  /** Takes a JPEG-shifted red for pure red. */
  private fun nearest(color: Int): Int =
    when {
      Color.red(color) > 200 && Color.green(color) < 50 && Color.blue(color) < 50 -> Color.RED
      else -> color
    }
}
