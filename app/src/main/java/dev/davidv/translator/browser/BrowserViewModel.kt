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

package dev.davidv.translator.browser

import android.os.Bundle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.LanguageMetadata
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.StoredSource
import dev.davidv.translator.TranslationCoordinator
import dev.davidv.translator.TranslationService
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.usableDefaults
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// What the page bridge translates from. Auto detects each page's language once, so a page that
// differs from the last one is translated without the user picking its language first.
sealed interface BrowserSource {
  data object Auto : BrowserSource

  data class Fixed(
    val language: Language,
  ) : BrowserSource
}

class BrowserViewModel(
  settingsManager: SettingsManager,
  catalogRepository: CatalogRepository,
  languageMetadataManager: LanguageMetadataManager,
  private val translationService: TranslationService,
  private val translationCoordinator: TranslationCoordinator,
  initialUrl: String,
  initialSourceCode: String?,
  initialTargetCode: String?,
) : ViewModel() {
  val settings = settingsManager.settings
  val languageStateManager = LanguageStateManager(viewModelScope, catalogRepository)

  val languageState: StateFlow<LanguageAvailabilityState> = languageStateManager.languageState
  val languageMetadata: StateFlow<Map<Language, LanguageMetadata>> = languageMetadataManager.metadata

  private val _from = MutableStateFlow<Language?>(null)
  val from: StateFlow<Language?> = _from.asStateFlow()

  private val _to = MutableStateFlow<Language?>(null)
  val to: StateFlow<Language?> = _to.asStateFlow()

  private val _detected = MutableStateFlow<Language?>(null)
  val detected: StateFlow<Language?> = _detected.asStateFlow()

  // Only survive activity recreation, never persist web history to disk.
  internal var navigationState: Bundle? = null

  private val _url = MutableStateFlow(initialUrl)
  val url: StateFlow<String> = _url.asStateFlow()

  init {
    viewModelScope.launch {
      languageState.collect { state ->
        if (!state.hasLanguages) {
          _from.value = null
          _to.value = null
          return@collect
        }
        val settings = settingsManager.settings.value
        val sourceCode = _from.value?.code ?: initialSourceCode
        val preferred = settings.copy(
          defaultSource = sourceCode?.let { StoredSource.Fixed(it) } ?: settings.defaultSource,
          defaultTargetLanguageCode = _to.value?.code ?: initialTargetCode ?: settings.defaultTargetLanguageCode,
        )
        val pair = usableDefaults(preferred, state)
        val source = state.sourceLanguages().first { it.code == pair.defaultSource.fixedCode }
        val target = state.targetLanguages().first { it.code == pair.defaultTargetLanguageCode }
        _from.value = source
        _to.value = target
        translationService.preloadModel(source, target)
      }
    }
  }

  fun onMessage(message: TranslatorMessage) {
    when (message) {
      is TranslatorMessage.FromLang -> {
        _from.value = message.language
      }
      is TranslatorMessage.ToLang -> _to.value = message.language
      is TranslatorMessage.SwapLanguages -> {
        val prevFrom = _from.value
        val prevTo = _to.value
        if (prevFrom != null && prevTo != null && canSwapLanguages(prevFrom, prevTo)) {
          _from.value = prevTo
          _to.value = prevFrom
        }
      }
      else -> {}
    }
    val fromLang = _from.value
    val toLang = _to.value
    if (fromLang != null && toLang != null && fromLang != toLang) {
      viewModelScope.launch { translationService.preloadModel(fromLang, toLang) }
    }
  }

  // Returns the language to translate the page from, or null when the page is in a language that
  // has no installed model into the target side.
  suspend fun detectPageLanguage(sample: String): Language? {
    val state = languageState.value
    val detected = translationCoordinator.detectLanguageRobust(sample, null, state.allLanguages())
    _detected.value = detected
    val source = detected?.takeIf { it in state.sourceLanguages() } ?: return null
    _from.value = source
    return source
  }

  fun loadUrl(value: String) {
    val normalized =
      when {
        value.startsWith("http://") || value.startsWith("https://") -> value
        value == "about:blank" -> value
        value.isBlank() -> return
        else -> "https://$value"
      }
    _url.value = normalized
  }

  fun canSwapLanguages(
    from: Language,
    to: Language,
  ): Boolean = languageStateManager.canSwapLanguages(from, to)
}

class BrowserViewModelFactory(
  private val settingsManager: SettingsManager,
  private val catalogRepository: CatalogRepository,
  private val languageMetadataManager: LanguageMetadataManager,
  private val translationService: TranslationService,
  private val translationCoordinator: TranslationCoordinator,
  private val initialUrl: String,
  private val initialSourceCode: String?,
  private val initialTargetCode: String?,
) : ViewModelProvider.Factory {
  override fun <T : ViewModel> create(modelClass: Class<T>): T {
    @Suppress("UNCHECKED_CAST")
    return BrowserViewModel(
      settingsManager = settingsManager,
      catalogRepository = catalogRepository,
      languageMetadataManager = languageMetadataManager,
      translationService = translationService,
      translationCoordinator = translationCoordinator,
      initialUrl = initialUrl,
      initialSourceCode = initialSourceCode,
      initialTargetCode = initialTargetCode,
    ) as T
  }
}
