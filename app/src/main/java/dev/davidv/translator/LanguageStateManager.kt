/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LangAvailability(
  val hasFromEnglish: Boolean,
  val hasToEnglish: Boolean,
  val ocrFiles: Boolean,
  val dictionaryFiles: Boolean,
  val ttsFiles: Boolean = false,
  val asrFiles: Boolean = false,
) {
  val translatorFiles: Boolean get() = hasFromEnglish || hasToEnglish
}

data class LanguageAvailabilityState(
  val hasLanguages: Boolean = false,
  val availableLanguages: List<LanguageAvailabilityEntry> = emptyList(),
  val activeModel: HyModel? = null,
) {
  private val byCode = availableLanguages.associateBy { it.language.code }
  private val all = availableLanguages.map { it.language }

  fun languageByCode(code: String): Language? = byCode[code]?.language

  fun availabilityFor(language: Language?): LangAvailability? = language?.let { byCode[it.code]?.availability }

  fun allLanguages(): List<Language> = all

  // Restrict picker candidates only. Existing pairs and the download catalog stay usable.
  fun forPicker(downloadedOnly: Boolean): LanguageAvailabilityState =
    if (!downloadedOnly) this else copy(availableLanguages = availableLanguages.filter {
      with(it.availability) { asrFiles || dictionaryFiles || ttsFiles }
    })

  private fun isSource(entry: LanguageAvailabilityEntry): Boolean = entry.availability.hasToEnglish
  private fun isTarget(entry: LanguageAvailabilityEntry): Boolean = entry.availability.hasFromEnglish

  private val sources = availableLanguages.filter(::isSource).map { it.language }
  val speechSources = all.filter { availabilityFor(it)?.asrFiles == true }
  private val ocrSources = sources.filter { availabilityFor(it)?.ocrFiles == true }
  private val targets = availableLanguages.filter(::isTarget).map { it.language }

  fun canBeSource(language: Language): Boolean = byCode[language.code]?.let(::isSource) == true

  fun canBeTarget(language: Language): Boolean = byCode[language.code]?.let(::isTarget) == true

  fun sourceLanguages(requireOcr: Boolean = false): List<Language> = if (requireOcr) ocrSources else sources

  fun targetLanguages(): List<Language> = targets

  companion object {
    fun of(catalog: LanguageCatalog): LanguageAvailabilityState = catalog.availability
  }
}

class LanguageStateManager(
  private val scope: CoroutineScope,
  private val catalogRepository: CatalogRepository,
) {
  val catalog: StateFlow<LanguageCatalog> = catalogRepository.catalog
  val languageState: StateFlow<LanguageAvailabilityState> =
    catalog
      .map(LanguageAvailabilityState::of)
      .stateIn(scope, SharingStarted.Eagerly, LanguageAvailabilityState.of(catalog.value))

  private val _fileEvents = MutableSharedFlow<FileEvent>()
  val fileEvents: SharedFlow<FileEvent> = _fileEvents.asSharedFlow()

  private var downloadErrorsJob: kotlinx.coroutines.Job? = null

  fun languageByCode(code: String): Language? = catalog.value.languageByCode(code)

  fun connectToDownloadErrors(downloadErrors: SharedFlow<String>) {
    downloadErrorsJob?.cancel()
    downloadErrorsJob =
      scope.launch {
        downloadErrors.collect { message ->
          Log.w("LanguageStateManager", "Download error: $message")
          _fileEvents.emit(FileEvent.Error(message))
        }
      }
  }

  // Install state can drift without the app touching it (files lost to storage issues, an
  // external-storage folder edited by hand), so screens that surface it re-check the disk.
  fun refreshLanguageAvailability() {
    scope.launch(Dispatchers.IO) { catalogRepository.refresh() }
  }

  fun deleteDict(language: Language) {
    catalogRepository.applyDeletePlan(catalog.value.prepareDelete(language.code, Feature.DICTIONARY))
    Log.i("LanguageStateManager", "Removed dictionary for language: ${language.displayName}")
  }

  fun deleteLanguage(language: Language) {
    catalogRepository.applyDeletePlan(catalog.value.prepareDelete(language.code, Feature.CORE))
    Log.i("LanguageStateManager", "Removed language: ${language.displayName}")
  }

  fun deleteTts(language: Language) {
    catalogRepository.applyDeletePlan(catalog.value.prepareDelete(language.code, Feature.TTS))
    Log.i("LanguageStateManager", "Removed TTS for language: ${language.displayName}")
  }

  fun deleteAsr(language: Language) {
    catalogRepository.applyDeletePlan(catalog.value.prepareDelete(language.code, Feature.ASR))
    Log.i("LanguageStateManager", "Removed speech recognition for language: ${language.displayName}")
  }

  fun deleteTtsPack(
    language: Language,
    packId: String,
  ) {
    catalogRepository.applyDeletePlan(catalog.value.prepareDeleteTtsPack(packId))
    Log.i("LanguageStateManager", "Removed TTS pack $packId for language: ${language.displayName}")
  }

  fun deleteSupportByKind(kind: String) {
    catalogRepository.applyDeletePlan(catalog.value.prepareDeleteSupportByKind(kind))
    Log.i("LanguageStateManager", "Removed support files for kind: $kind")
  }

  fun canSwapLanguages(
    from: Language,
    to: Language,
  ): Boolean = catalog.value.canSwapLanguages(from, to)

  fun canTranslate(
    from: Language,
    to: Language,
  ): Boolean {
    return catalog.value.canTranslate(from, to)
  }
}
