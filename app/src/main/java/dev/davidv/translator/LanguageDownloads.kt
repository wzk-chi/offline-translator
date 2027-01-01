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
  return copy(availability = availability.copy(
    asrFiles = availability.asrFiles && selected(Feature.ASR),
    dictionaryFiles = availability.dictionaryFiles && selected(Feature.DICTIONARY),
    ttsFiles = availability.ttsFiles && selected(Feature.TTS),
  ))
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

// Older versions only recorded physical files. Infer owners from unambiguous
// assets first. Use saved languages only for groups with no other evidence.
internal fun inferLanguageDownloads(
  rows: List<LanguageAvailabilityEntry>,
  savedCodes: Set<String>,
  speechGroup: (String) -> List<String>,
  voiceGroup: (String) -> List<String>,
): Set<String> {
  val groups = mutableSetOf<Pair<Feature, List<String>>>()
  val dictionaries = rows.filter { it.availability.dictionaryFiles }.groupBy { it.language.dictionaryCode }
  dictionaries.values.forEach { group -> groups += Feature.DICTIONARY to group.map { it.language.code } }
  for ((language, files) in rows) {
    val code = language.code
    if (files.asrFiles) groups += Feature.ASR to speechGroup(code)
    if (files.ttsFiles) groups += Feature.TTS to voiceGroup(code)
  }
  val known = groups.mapNotNull { (_, codes) -> codes.singleOrNull() }.toSet()
  return buildSet {
    for ((feature, codes) in groups) {
      val owners = codes.filter { it in known }.ifEmpty { codes.filter { it in savedCodes } }
      owners.forEach { add(LanguageDownload(it, feature).key) }
    }
  }
}

// All mutations run under CatalogRepository's publish lock.
internal class LanguageDownloads(context: Context) {
  private val prefs = context.getSharedPreferences("language_downloads", Context.MODE_PRIVATE)
  private val settings = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
  private var keys = prefs.getStringSet("features", null)?.toSet()

  private fun save(next: Set<String>) {
    if (keys == next) return
    keys = next
    prefs.edit().putStringSet("features", next).apply()
  }

  fun add(download: LanguageDownload) = save(checkNotNull(keys) + download.key)
  fun remove(download: LanguageDownload) = save(checkNotNull(keys) - download.key)

  fun selectedRows(
    rows: List<LanguageAvailabilityEntry>,
    handle: uniffi.bindings.CatalogHandle,
  ): List<LanguageAvailabilityEntry> {
    if (keys == null) {
      val saved = listOf("last_main_source_language", "last_main_target_language",
        "default_source_language", "default_target_language").mapNotNull { settings.getString(it, null) }.toSet()
      val voices = rows.filter { it.availability.ttsFiles }
        .groupBy({ handle.defaultTtsPackId(it.language.code) ?: it.language.code }, { it.language.code })
      val voiceGroups = voices.values.flatMap { group -> group.map { it to group } }.toMap()
      save(inferLanguageDownloads(rows, saved, handle::speechModelLanguages) { voiceGroups.getValue(it) })
    }
    val selected = checkNotNull(keys)
    return rows.map { it.selectedDownloads(selected) }
  }
}
