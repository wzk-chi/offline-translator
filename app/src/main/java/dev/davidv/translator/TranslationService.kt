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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.bindings.CatalogException
import uniffi.bindings.PdfImages

class TranslationService(
  private val settingsManager: SettingsManager,
  private val filePathManager: FilePathManager,
  private val catalogRepository: CatalogRepository,
) {
  private val transliterateBinding = TransliterateBinding()

  // Native translations wait for each other where cancellation can't reach, so they wait here instead.
  private val engineTurn = Mutex()

  // The native context is shared by every language direction.
  suspend fun preloadModel(
    from: Language,
    to: Language,
  ) = withContext(Dispatchers.IO) {
    if (from == to) return@withContext

    val catalog = catalogRepository.catalog.value
    catalog.warmTranslationModels(from, to)
  }

  suspend fun translateHtmlFragments(
    from: Language,
    to: Language,
    fragments: List<String>,
  ): List<String> =
    withContext(Dispatchers.IO) {
      if (fragments.isEmpty() || from == to) return@withContext fragments
      catalogRepository.catalog.value.translateHtmlFragments(from, to, fragments)
    }

  suspend fun translateMixedTexts(
    inputs: List<String>,
    forcedSourceLanguage: Language?,
    targetLanguage: Language,
    availableLanguages: List<Language>,
  ): BatchTextTranslationOutput =
    withContext(Dispatchers.IO) {
      val catalog = catalogRepository.catalog.value

      val result =
        catalog.translateMixedTexts(inputs, forcedSourceLanguage, targetLanguage, availableLanguages)

      val nothingReason = result.nothingReason
      if (nothingReason != null && result.translations.isEmpty()) {
        return@withContext BatchTextTranslationOutput.NothingToTranslate(nothingReason)
      }

      val translatedByText = linkedMapOf<String, String>()
      result.translations.forEach { translation ->
        translatedByText[translation.sourceText] = translation.translatedText
      }
      BatchTextTranslationOutput.Translated(translatedByText)
    }

  suspend fun translate(
    from: Language,
    to: Language,
    text: String,
  ): TranslationResult =
    withContext(Dispatchers.IO) {
      val result =
        try {
          engineTurn.withLock { catalogRepository.catalog.value.translateText(from, to, text) }
        } catch (e: CatalogException.MissingAsset) {
          return@withContext TranslationResult.Error("Translation model unavailable")
        } catch (e: CatalogException.Other) {
          Log.e("TranslationService", "Translation failed", e)
          return@withContext TranslationResult.Error("Translation failed: ${e.message}")
        }
      currentCoroutineContext().ensureActive()
      val transliterated =
        if (to.code != "zh" && to.code != "zh_hant" && settingsManager.settings.value.enableOutputTransliteration) {
          transliterate(result, to)
        } else {
          null
        }
      TranslationResult.Success(TranslatedText(result, transliterated))
    }

  /**
   * Abort the in-flight document translation. Non-suspending so the cancel
   * button can call it directly; the cached catalog is the same instance
   * running the translation, so generation stops at the next cancellation check.
   */
  fun cancelDocumentTranslation() {
    catalogRepository.catalog.value.cancelOngoingWork()
  }

  suspend fun translateDocumentPath(
    inputPath: String,
    outputPath: String,
    from: Language,
    to: Language,
    pdfImages: PdfImages,
    txtLayout: TxtLayoutChoice,
    onProgress: (DocumentTranslationProgress) -> Unit = {},
    isCancelled: () -> Boolean = { false },
  ): Result<String> =
    withContext(Dispatchers.IO) {
      val catalog = catalogRepository.catalog.value
      try {
        Result.success(
          catalog.translateDocumentPath(inputPath, outputPath, from, to, pdfImages, txtLayout, onProgress, isCancelled),
        )
      } catch (e: CatalogException.MissingAsset) {
        Result.failure(IllegalStateException("Translation model unavailable", e))
      } catch (e: CatalogException.Cancelled) {
        // User-initiated cancel — not an error, no stack trace logged.
        Result.failure(kotlinx.coroutines.CancellationException("translation cancelled"))
      } catch (e: CatalogException.Other) {
        Log.e("TranslationService", "Document translation failed", e)
        Result.failure(IllegalStateException("Document translation failed: ${e.message}", e))
      }
    }

  fun transliterate(
    text: String,
    from: Language,
  ): String? {
    val settings = settingsManager.settings.value
    val mucabPath = if (from.code == "ja") filePathManager.getMucabFile().takeIf { it.exists() }?.absolutePath else null
    return try {
      transliterateBinding.transliterate(
        text = text,
        languageCode = from.code,
        writingSystem = from.writingSystem,
        japaneseDictPath = mucabPath,
        japaneseSpaced = settings.addSpacesForJapaneseTransliteration,
      )
    } catch (e: Exception) {
      Log.w("TranslationService", "Failed to transliterate text for $from", e)
      null
    }
  }
}

sealed class TranslationResult {
  data class Success(
    val result: TranslatedText,
  ) : TranslationResult()

  data class Error(
    val message: String,
  ) : TranslationResult()
}
