package dev.davidv.translator

import android.graphics.Bitmap

// Only tightly packed software ARGB_8888 bitmaps can be passed to native OCR.
internal object NativeBitmap {
  init {
    System.loadLibrary("bindings")
  }

  private external fun lockPixels(bitmap: Bitmap): Long

  private external fun unlockPixels(bitmap: Bitmap)

  inline fun <T> withPixels(bitmap: Bitmap, use: (ULong) -> T): T {
    val address = lockPixels(bitmap)
    check(address != 0L) { "Cannot lock bitmap pixels" }
    return try {
      use(address.toULong())
    } finally {
      unlockPixels(bitmap)
    }
  }
}
