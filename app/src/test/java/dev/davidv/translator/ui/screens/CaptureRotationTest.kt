package dev.davidv.translator.ui.screens

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureRotationTest {
  @Test
  fun lockedPortraitDoesNotForceThePhotoUpright() {
    assertEquals(Surface.ROTATION_270, captureRotation(90, Surface.ROTATION_0))
    assertEquals(Surface.ROTATION_90, captureRotation(270, Surface.ROTATION_0))
    assertEquals(Surface.ROTATION_180, captureRotation(180, Surface.ROTATION_0))
    assertEquals(Surface.ROTATION_0, captureRotation(359, Surface.ROTATION_90))
  }

  @Test
  fun flatOrDiagonalDeviceKeepsItsLastStableRotation() {
    for (degrees in listOf(-1, 45, 135, 225, 315)) {
      assertEquals(Surface.ROTATION_90, captureRotation(degrees, Surface.ROTATION_90))
      assertEquals(Surface.ROTATION_0, captureRotation(degrees, Surface.ROTATION_0))
    }
  }
}
