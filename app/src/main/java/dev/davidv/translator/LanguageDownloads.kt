package dev.davidv.translator

import android.content.Context

// A file can serve several languages. Remember which features the user added
// independently of whether installing them required a network transfer.
internal data class LanguageDownload(val code: String, val feature: Feature) {
  val key: String get() = "$code:${feature.name}"
}

internal fun DownloadRequest.languageDownload(): LanguageDownload? = when (this) {
  is DownloadRequest.Asr -> LanguageDownload(language.code, Feature.ASR)
  is DownloadRequest.Dictionary -> LanguageDownload(language.code, Feature.DICTIONARY)
  is DownloadRequest.Tts -> LanguageDownload(language.code, Feature.TTS)
  else -> null
}

internal fun LanguageAvailabilityEntry.selectedDownloads(keys: Set<String>): LanguageAvailabilityEntry {
  if (!availability.asrFiles && !availability.dictionaryFiles && !availability.ttsFiles) return this
  fun selected(feature: Feature) = LanguageDownload(language.code, feature).key in keys
  val asr = availability.asrFiles && selected(Feature.ASR)
  val dictionary = availability.dictionaryFiles && selected(Feature.DICTIONARY)
  val tts = availability.ttsFiles && selected(Feature.TTS)
  if (asr == availability.asrFiles && dictionary == availability.dictionaryFiles && tts == availability.ttsFiles) return this
  return copy(availability = availability.copy(asrFiles = asr, dictionaryFiles = dictionary, ttsFiles = tts))
}

// The native delete plan removes the entire listening model or dictionary.
internal fun LanguageAvailabilityState.sharedByAnotherLanguage(
  language: Language,
  feature: Feature,
  speechGroup: (String) -> List<String>,
): Boolean = when (feature) {
  Feature.ASR -> speechGroup(language.code).any { code ->
    code != language.code && availabilityFor(languageByCode(code))?.asrFiles == true
  }
  Feature.DICTIONARY -> availableLanguages.any {
    it.language != language && it.language.dictionaryCode == language.dictionaryCode && it.availability.dictionaryFiles
  }
  Feature.CORE, Feature.TTS -> false
}

// All mutations run under CatalogRepository's publish lock.
internal class LanguageDownloads(context: Context) {
  private val prefs = context.getSharedPreferences("language_downloads", Context.MODE_PRIVATE)
  var keys = prefs.getStringSet("features", null).orEmpty().toSet()
    private set

  private fun save(next: Set<String>) {
    keys = next
    prefs.edit().putStringSet("features", next).apply()
  }

  fun add(download: LanguageDownload): Boolean {
    val key = download.key
    if (key in keys) return false
    save(keys + key)
    return true
  }

  fun remove(download: LanguageDownload) {
    val key = download.key
    if (key in keys) save(keys - key)
  }
}
