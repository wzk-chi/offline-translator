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

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import dev.davidv.translator.ui.components.ImageWordSelection
import dev.davidv.translator.ui.components.WordLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.bindings.AvailableLanguage
import uniffi.bindings.CatalogException
import uniffi.bindings.OcrImage
import uniffi.bindings.PdfImages
import uniffi.bindings.RetranslateResult
import uniffi.bindings.detectLanguageRobustCodeRecord
import uniffi.translator_core.OcrSourceSelection
import uniffi.translator_core.PreparedImageOverlay
import kotlin.system.measureTimeMillis

class TranslationCoordinator(
  private val translationService: TranslationService,
  private val speechService: SpeechService,
  private val catalogRepository: CatalogRepository,
  private val imageProcessor: ImageProcessor,
  private val settingsManager: SettingsManager,
) {
  suspend fun preloadModel(
    from: Language,
    to: Language,
  ) = translationService.preloadModel(from, to)

  suspend fun translateText(
    from: Language,
    to: Language,
    text: String,
  ): TranslationResult {
    if (text.isBlank()) return TranslationResult.Success(TranslatedText("", ""))

    val result: TranslationResult
    val elapsed =
      measureTimeMillis {
        result = translationService.translate(from, to, text)
      }
    Log.d("TranslationCoordinator", "Translating ${text.length} chars from ${from.displayName} to ${to.displayName} took ${elapsed}ms")
    return result
  }

  /** Abort the in-flight document translation (fast, mid-batch). */
  fun cancelDocumentTranslation() = translationService.cancelDocumentTranslation()

  suspend fun translateDocumentPath(
    inputPath: String,
    outputPath: String,
    from: Language,
    to: Language,
    translatePdfImages: Boolean,
    txtLayout: TxtLayoutChoice,
    onProgress: (DocumentTranslationProgress) -> Unit = {},
    isCancelled: () -> Boolean = { false },
  ): Result<String> {
    val result =
      translationService.translateDocumentPath(
        inputPath = inputPath,
        outputPath = outputPath,
        from = from,
        to = to,
        pdfImages =
          if (translatePdfImages) {
            PdfImages.Translate(settingsManager.settings.value.maxImageSize.toUInt())
          } else {
            PdfImages.Skip
          },
        txtLayout = txtLayout,
        onProgress = onProgress,
        isCancelled = isCancelled,
      )
    result.onSuccess { path ->
      Log.d("TranslationCoordinator", "Translated document to $path")
    }
    return result
  }

  suspend fun detectLanguageRobust(
    text: String,
    hint: Language?,
    availableLanguages: List<Language>,
    isHtml: Boolean = false,
  ): Language? =
    withContext(Dispatchers.Default) {
      val code =
        detectLanguageRobustCodeRecord(
          text,
          hint?.code,
          availableLanguages.map { AvailableLanguage(it.code, it.script) },
          isHtml,
        )
      code?.let(catalogRepository.catalog.value::languageByCode)
    }

  suspend fun translateHtml(
    from: Language,
    to: Language,
    html: String,
  ): String = translationService.translateHtmlFragments(from, to, listOf(html)).single()

  suspend fun correctBitmap(
    uri: Uri,
    deleteAfterLoad: Boolean = false,
  ): Bitmap =
    withContext(Dispatchers.IO) {
      try {
        val originalBitmap = imageProcessor.loadBitmapFromUri(uri)
        val correctedBitmap = imageProcessor.correctImageOrientation(uri, originalBitmap)

        if (correctedBitmap !== originalBitmap && !originalBitmap.isRecycled) {
          originalBitmap.recycle()
        }

        correctedBitmap
      } finally {
        if (deleteAfterLoad) {
          imageProcessor.deleteTemporaryImageUri(uri)
        }
      }
    }

  suspend fun translateImageWithOverlay(
    source: OverlaySource,
    to: Language,
    finalBitmap: Bitmap,
    onOcrUnavailable: () -> Unit = {},
    onNoText: () -> Unit = {},
    onDetectedRegions: (List<uniffi.translator_core.OrientedRect>, Int, Int) -> Unit = { _, _, _ -> },
    tryCache: ((OcrImage, PreparedImageOverlay) -> Boolean)? = null,
  ): ProcessedImageResult? {
    // Transfer ownership only after dispatch back to the caller succeeds. One-shot
    // overlays and cancelled requests release all native buffers here.
    var pending: OcrImage? = null
    try {
      val result =
        withContext(Dispatchers.IO) {
          val catalog = catalogRepository.catalog.value
          val settings = settingsManager.settings.value
          val width = finalBitmap.width
          val height = finalBitmap.height
          val image =
            NativeBitmap.withPixels(finalBitmap) { address ->
              OcrImage.fromPixels(address, width.toUInt(), height.toUInt())
            }
          pending = image
          ensureActive()
          val regions = image.detect(catalog.handle, settings.maxImageSize.toUInt())
          ensureActive()
          if (regions.isEmpty()) {
            onNoText()
            return@withContext null
          }
          onDetectedRegions(regions, width, height)

          val selection =
            when (source) {
              is OverlaySource.Auto -> OcrSourceSelection.Auto
              is OverlaySource.Fixed -> OcrSourceSelection.Specific(uniffi.translator_core.LanguageCode(source.language.code))
            }
          val recognized =
            catalog.ocrImagePlan(
              image,
              selection,
              to,
              settings.minConfidence,
              source.readingOrder,
              settings.backgroundMode,
            )
          ensureActive()
          val language = checkNotNull(catalog.languageByCode(recognized.sourceCode.code))
          val plan = recognized.overlay
          renderImage(language, plan) { address ->
            RetranslateResult(plan, image.renderInto(plan, to.code, MIN_OVERLAY_FONT_SIZE_PX, address))
          }
        }
      if (result != null && tryCache?.invoke(checkNotNull(pending), result.metadata) == true) {
        pending = null
      }
      return result
    } catch (e: CancellationException) {
      throw e
    } catch (e: CatalogException.MissingAsset) {
      onOcrUnavailable()
      Log.w("OCR", "Missing image translation resource", e)
      return null
    } catch (e: CatalogException.Other) {
      if (e.reason.contains("No text found", ignoreCase = true)) onNoText()
      Log.w("OCR", "Image processing failed", e)
      return null
    } catch (e: Exception) {
      Log.e("OCR", "Image translation failed", e)
      return null
    } finally {
      pending?.close()
    }
  }

  suspend fun retranslateImageWithOverlay(
    cachedPlan: PreparedImageOverlay,
    from: Language,
    to: Language,
    ocrImage: OcrImage,
  ): ProcessedImageResult? =
    withContext(Dispatchers.IO) {
      try {
        val catalog = catalogRepository.catalog.value
        renderImage(from, cachedPlan) { address ->
          catalog.ocrImageRetranslateInto(ocrImage, cachedPlan, from, to, MIN_OVERLAY_FONT_SIZE_PX, address)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.e("OCR", "Image retranslation failed", e)
        null
      }
    }

  private suspend fun renderImage(
    source: Language,
    plan: PreparedImageOverlay,
    draw: suspend (ULong) -> RetranslateResult,
  ): ProcessedImageResult {
    val bitmap = Bitmap.createBitmap(plan.width.toInt(), plan.height.toInt(), Bitmap.Config.ARGB_8888)
    try {
      val rendered = NativeBitmap.withPixels(bitmap) { draw(it) }
      currentCoroutineContext().ensureActive()
      return ProcessedImageResult(source, bitmap, rendered.plan, rendered.words)
    } catch (e: Throwable) {
      bitmap.recycle()
      throw e
    }
  }

  fun transliterate(
    text: String,
    from: Language,
  ): String? = translationService.transliterate(text, from)

  suspend fun synthesizeSpeech(
    language: Language,
    text: String,
  ): SpeechSynthesisResult = speechService.synthesizeSpeech(language, text)

  private companion object {
    const val MIN_OVERLAY_FONT_SIZE_PX: Float = 8.0f
  }
}

data class ProcessedImageResult(
  // The language the image's text was read as; under auto-detect only OCR knows it.
  val source: Language,
  val correctedBitmap: Bitmap,
  val metadata: PreparedImageOverlay,
  // Per-word boxes of the rendered translation (image space). Source-word boxes for the
  // original text live on `metadata.sourceWords`. Both drive drag-to-copy.
  val translatedWords: List<uniffi.translator_core.PositionedWord>,
)

fun ProcessedImageResult.wordSelection(target: Language): ImageWordSelection =
  ImageWordSelection(
    imageWidth = metadata.width.toInt(),
    imageHeight = metadata.height.toInt(),
    source = WordLayer(source, metadata.sourceWords),
    translated = WordLayer(target, translatedWords),
  )
