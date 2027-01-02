package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageDownloadsTest {
  private fun row(code: String, dict: String = code, asr: Boolean = true, dictionary: Boolean = false, tts: Boolean = false) =
    LanguageAvailabilityEntry(
      Language(code, code, code, Script.LATIN, singleScript(Script.LATIN), dict),
      LangAvailability(true, true, ocrFiles = true, dictionaryFiles = dictionary, ttsFiles = tts, asrFiles = asr),
    )

  private fun speechGroup(code: String) = when (code) {
    "en", "ru", "uk" -> listOf("en", "ru", "uk")
    "id", "ms" -> listOf("id", "ms")
    else -> listOf(code)
  }

  private fun state(rows: List<LanguageAvailabilityEntry>, keys: Set<String>) =
    LanguageAvailabilityState(true, rows.map { it.selectedDownloads(keys) })

  private fun LanguageAvailabilityState.codes() = forPicker(true).sourceLanguages().map { it.code }

  @Test
  fun pickerReusesItsIndexUntilTheCatalogChanges() {
    val en = row("en")
    val rows = listOf(en, row("ru"))
    val first = state(rows, setOf("en:ASR"))
    assertSame(en, first.availableLanguages.first())
    assertSame(first, first.forPicker(false))
    assertSame(first.forPicker(true), first.forPicker(true))
    assertEquals(listOf("en"), first.codes())

    val second = state(rows, setOf("en:ASR", "ru:ASR"))
    assertSame(second, second.forPicker(true))
    assertEquals(listOf("en", "ru"), second.codes())
    assertEquals(listOf("en"), first.codes())
  }

  @Test
  fun addingThenRemovingLanguagesReusesOnlyTheRequestedFeatures() {
    val rows = listOf("en", "ru", "uk", "id", "ms").map { row(it) }
    val en = rows[0].language
    val ru = rows[1].language
    val keys = setOf("en:ASR", "id:ASR")
    val initial = state(rows, keys)
    assertEquals(listOf("en", "id"), initial.codes())
    assertEquals(initial.codes(), initial.forPicker(true).targetLanguages().map { it.code })
    assertEquals(5, initial.forPicker(false).targetLanguages().size)
    assertFalse(initial.sharedByAnotherLanguage(en, Feature.ASR, ::speechGroup))
    val added = keys + checkNotNull(DownloadRequest.Asr(ru).languageDownload()).key
    assertTrue(state(rows, added).sharedByAnotherLanguage(en, Feature.ASR, ::speechGroup))
    val remaining = state(rows, added - "en:ASR")
    assertEquals(listOf("ru", "id"), remaining.codes())
    assertFalse(remaining.sharedByAnotherLanguage(ru, Feature.ASR, ::speechGroup))
  }

  @Test
  fun ownershipRequiresFilesAndDoesNotSpreadAcrossFeatures() {
    val ru = row("ru", dictionary = true)
    val rows = listOf(row("en", asr = false), ru, row("uk", tts = true))
    val state = state(rows, setOf("en:ASR", "ru:DICTIONARY", "uk:TTS"))
    assertEquals(listOf("ru", "uk"), state.codes())
    assertTrue(state.speechSources.isEmpty())
    assertNull(DownloadRequest.Core(ru.language).languageDownload())
    assertNull(DownloadRequest.Repair.languageDownload())
  }

  @Test
  fun dictionaryIsKeptUntilLastOwnerLeaves() {
    val rows = listOf(row("zh", dictionary = true), row("zh_hant", "zh", dictionary = true))
    val keys = setOf("zh:DICTIONARY", "zh_hant:DICTIONARY")
    val zh = rows.first().language
    assertTrue(state(rows, keys).sharedByAnotherLanguage(zh, Feature.DICTIONARY, ::speechGroup))
    val single = state(rows, keys - "zh_hant:DICTIONARY")
    assertEquals(listOf("zh"), single.codes())
    assertFalse(single.sharedByAnotherLanguage(zh, Feature.DICTIONARY, ::speechGroup))
  }

  @Test
  fun filesAloneDoNotSelectLanguages() {
    val rows = listOf(row("en", tts = true), row("ru"), row("uk"), row("id"), row("ms"))
    assertTrue(state(rows, emptySet()).codes().isEmpty())
  }
}
