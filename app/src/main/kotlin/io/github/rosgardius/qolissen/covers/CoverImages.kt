package io.github.rosgardius.qolissen.covers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.hoko.blur.HokoBlur
import com.hoko.blur.HokoBlur.MODE_GAUSSIAN
import com.hoko.blur.HokoBlur.SCHEME_NATIVE
import timber.log.Timber
import java.io.File
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How covers are sized and encoded before they are cached. */
object CoverImages {
  /** The side of a cached cover, asked from the server; the largest view is the player's, a third of the screen height. */
  const val COVER_SIZE = 1024

  /** The side of a composed series cover: a list tile or an Android Auto grid cell. */
  const val GROUP_COVER_SIZE = 512

  /** Sides differing by at most this share count as square: the cover is stretched, without a backdrop. */
  private const val SQUARE_TOLERANCE = 0.02f

  private const val JPEG_QUALITY = 90
  private const val WEBP_QUALITY = 85

  private const val BACKDROP_WORK_SIZE = 512
  private const val BASE_RADIUS = 32

  fun isNearSquare(
    width: Int,
    height: Int,
  ): Boolean = abs(width - height) <= max(width, height) * SQUARE_TOLERANCE

  /** Whether an image of this size is cached as it came. */
  fun keepsAsIs(
    width: Int,
    height: Int,
  ): Boolean = isNearSquare(width, height) && max(width, height) <= COVER_SIZE

  /** The side of the square cover made from an image of this size. */
  fun squareSide(
    width: Int,
    height: Int,
  ): Int = min(max(width, height), COVER_SIZE)

  /** The largest power of two to subsample by that still decodes at least [side] on the long side. */
  fun sampleSize(
    width: Int,
    height: Int,
    side: Int,
  ): Int {
    var sample = 1
    while (max(width, height) / (sample * 2) >= side) sample *= 2
    return sample
  }

  /**
   * Writes the downloaded image [source] to [dest] as a square cover of at most [COVER_SIZE]. An image that
   * already fits is kept as it is; otherwise it is scaled down, put on a blurred backdrop of itself when far
   * from square, and saved as JPEG. What cannot be decoded is kept as it is.
   */
  fun prepare(
    source: File,
    dest: File,
    context: Context,
  ) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight

    val square =
      when {
        width <= 0 || height <= 0 || keepsAsIs(width, height) -> null
        else -> runCatching { squareCover(source, width, height, context) }.onFailure { Timber.w(it, "Unable to resize cover") }.getOrNull()
      }

    if (square == null) {
      CoverCache.writeAtomically(dest) { source.copyTo(it, overwrite = true) }
      return
    }

    try {
      CoverCache.writeAtomically(dest) { file ->
        file.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
      }
    } finally {
      square.recycle()
    }
  }

  /** Encodes a composed series cover: lossy WebP keeps its transparent corners at a fraction of PNG's size. */
  fun encodeGroupCover(
    bitmap: Bitmap,
    out: OutputStream,
  ) {
    val format =
      when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
          Bitmap.CompressFormat.WEBP_LOSSY
        }

        // before Android 11 a quality below 100 makes it lossy
        else -> {
          @Suppress("DEPRECATION")
          Bitmap.CompressFormat.WEBP
        }
      }
    bitmap.compress(format, WEBP_QUALITY, out)
  }

  private fun squareCover(
    source: File,
    width: Int,
    height: Int,
    context: Context,
  ): Bitmap? {
    val side = squareSide(width, height)
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(width, height, side) }
    val original = BitmapFactory.decodeFile(source.path, options) ?: return null

    if (isNearSquare(width, height)) {
      return original.scale(side, side).also { if (it !== original) original.recycle() }
    }

    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val result = createBitmap(side, side)
    val canvas = Canvas(result)

    val backdrop = blurredBackdrop(original, side, context)
    canvas.drawBitmap(backdrop, null, Rect(0, 0, side, side), paint)
    backdrop.recycle()

    val scale = side.toFloat() / max(original.width, original.height)
    val scaledWidth = original.width * scale
    val scaledHeight = original.height * scale
    val left = (side - scaledWidth) / 2f
    val top = (side - scaledHeight) / 2f
    canvas.drawBitmap(original, null, RectF(left, top, left + scaledWidth, top + scaledHeight), paint)
    original.recycle()

    return result
  }

  /** The image stretched to a square and blurred, as upstream Lissen draws it behind non-square covers. */
  private fun blurredBackdrop(
    original: Bitmap,
    side: Int,
    context: Context,
  ): Bitmap {
    val radius =
      (BASE_RADIUS.toFloat() * BACKDROP_WORK_SIZE / side)
        .roundToInt()
        .coerceIn(1, BASE_RADIUS)
    val padding = radius * 2

    val padded = original.scale(BACKDROP_WORK_SIZE + padding, BACKDROP_WORK_SIZE + padding)

    val blurred =
      HokoBlur
        .with(context)
        .scheme(SCHEME_NATIVE)
        .mode(MODE_GAUSSIAN)
        .radius(radius)
        .forceCopy(true)
        .blur(padded)

    if (blurred !== padded) {
      padded.recycle()
    }

    val cropped = Bitmap.createBitmap(blurred, padding / 2, padding / 2, BACKDROP_WORK_SIZE, BACKDROP_WORK_SIZE)
    if (cropped !== blurred) {
      blurred.recycle()
    }

    return cropped
  }
}
