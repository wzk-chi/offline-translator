package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceSettingsTest {
  @Test
  fun speedOverridesAreQuantizedAndScopedByLanguageAndVoice() {
    val settings = AppSettings().withPlaybackSpeed("en", null, 0.1f)
      .withPlaybackSpeed("en", "A", 1.24f)
      .withPlaybackSpeed("es", "A", 3f)
    assertEquals(1.2f, settings.playbackSpeedFor("en", "A"), 0.001f)
    assertEquals(2f, settings.playbackSpeedFor("es", "A"), 0.001f)
    assertEquals(0.5f, settings.playbackSpeedFor("en", "B"), 0.001f)
    assertEquals(0.5f, settings.playbackSpeedFor("es", null), 0.001f)
  }

  @Test
  fun voiceSelectionPreservesLegacyNamesAndOtherLanguages() {
    val settings = AppSettings(ttsVoiceOverrides = mapOf("en" to "old")).withVoice("fr", "pack", "A")
    assertEquals(VoiceOverride(null, "old"), parseVoiceOverride(settings.ttsVoiceOverrides["en"]))
    assertEquals(VoiceOverride("pack", "A"), parseVoiceOverride(settings.ttsVoiceOverrides["fr"]))
  }
}
