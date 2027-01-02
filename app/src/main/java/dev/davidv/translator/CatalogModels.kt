package dev.davidv.translator

import android.graphics.Bitmap
import uniffi.bindings.CatalogException
import uniffi.bindings.CatalogHandle
import uniffi.bindings.CpuCores
import uniffi.bindings.DocumentProgressEvent
import uniffi.bindings.DocumentProgressSink
import uniffi.bindings.InferenceCpuProbe
import uniffi.bindings.PdfImages
import uniffi.bindings.SpeechTranscription
import uniffi.bindings.TxtLayout
import uniffi.translator_asr.TranscriptionListener
import java.nio.ByteBuffer

// / Caller-chosen layout for `.txt` translation. Ignored for other
// / document types. `Reflow.wrapColumns == null` means do not re-wrap.
sealed class TxtLayoutChoice {
  data object Preserve : TxtLayoutChoice()

  data class Reflow(val wrapColumns: Int?) : TxtLayoutChoice()

  fun toUniffi(): TxtLayout =
    when (this) {
      Preserve -> TxtLayout.Preserve
      is Reflow -> TxtLayout.Reflow(wrap = wrapColumns?.toUInt())
    }
}

sealed class DocumentTranslationProgress {
  data object Preparing : DocumentTranslationProgress()

  data class PdfPlan(
    val textPages: Int,
    val imageXobjects: Int,
    val rasterPages: Int,
  ) : DocumentTranslationProgress()

  /** Text-translation completion as a smooth fraction in [0, 1]. */
  data class TranslatingText(
    val fraction: Float,
  ) : DocumentTranslationProgress()

  /** Image-XObject OCR pass: real item counts. */
  data class TranslatingImages(
    val current: Int,
    val total: Int,
  ) : DocumentTranslationProgress()

  /** Page-raster overlay pass: real item counts. */
  data class TranslatingRasterPages(
    val current: Int,
    val total: Int,
  ) : DocumentTranslationProgress()

  data object Writing : DocumentTranslationProgress()
}

private fun DocumentProgressEvent.toDocumentTranslationProgress(): DocumentTranslationProgress =
  when (this) {
    DocumentProgressEvent.Preparing -> DocumentTranslationProgress.Preparing
    is DocumentProgressEvent.PdfPlan ->
      DocumentTranslationProgress.PdfPlan(
        textPages = textPages.toInt(),
        imageXobjects = imageXobjects.toInt(),
        rasterPages = rasterPages.toInt(),
      )
    is DocumentProgressEvent.TranslatingText ->
      DocumentTranslationProgress.TranslatingText(fraction = fraction)
    is DocumentProgressEvent.TranslatingImages ->
      DocumentTranslationProgress.TranslatingImages(
        current = current.toInt(),
        total = total.toInt(),
      )
    is DocumentProgressEvent.TranslatingRasterPages ->
      DocumentTranslationProgress.TranslatingRasterPages(
        current = current.toInt(),
        total = total.toInt(),
      )
    DocumentProgressEvent.Writing -> DocumentTranslationProgress.Writing
  }

private fun rgbaBytes(bitmap: Bitmap): ByteArray =
  ByteArray(bitmap.byteCount).also { bitmap.copyPixelsToBuffer(ByteBuffer.wrap(it)) }

data class LanguageAvailabilityEntry(
  val language: Language,
  val availability: LangAvailability,
)

data class CatalogFileEntry(
  val name: String,
  val sizeBytes: Long,
  val installPath: String,
  val url: String,
)

// Rows are copied out when the repository publishes; handle queries read the session live. A new
// LanguageCatalog follows every install-state change, so the two only diverge until that publish.
class LanguageCatalog private constructor(
  internal val handle: CatalogHandle,
  val baseDir: String,
  val languageRows: List<LanguageAvailabilityEntry>,
) {
  val availability = LanguageAvailabilityState(
    hasLanguages = languageRows.any { !it.language.isEnglish && it.availability.translatorFiles },
    availableLanguages = languageRows,
  )
  val languageList: List<Language> get() = availability.allLanguages()

  companion object {
    internal fun of(handle: CatalogHandle, downloads: LanguageDownloads): LanguageCatalog {
      val rows = handle.languageRows()
      val languageRows =
        rows.map { row ->
          LanguageAvailabilityEntry(
            language =
              Language(
                code = row.language.code,
                displayName = row.language.displayName,
                shortDisplayName = row.language.shortDisplayName,
                script = row.language.script,
                writingSystem = row.language.writingSystem,
                dictionaryCode = row.language.dictionaryCode,
              ),
            availability =
              LangAvailability(
                hasFromEnglish = row.availability.hasFromEnglish,
                hasToEnglish = row.availability.hasToEnglish,
                ocrFiles = row.availability.ocrFiles,
                dictionaryFiles = row.availability.dictionaryFiles,
                ttsFiles = row.availability.ttsFiles,
                asrFiles = row.availability.asrFiles,
              ),
          ).selectedDownloads(downloads.keys)
        }
      return LanguageCatalog(
        handle = handle,
        baseDir = handle.baseDir(),
        languageRows = languageRows,
      )
    }
  }

  val english: Language by lazy {
    checkNotNull(languageByCode("en"))
  }

  fun languageByCode(code: String): Language? = availability.languageByCode(code)

  fun dictionaryInfoFor(language: Language): DictionaryInfo? = dictionaryInfo(language.dictionaryCode)

  fun dictionaryInfo(dictionaryCode: String): DictionaryInfo? =
    handle.dictionaryInfo(dictionaryCode)?.let {
      DictionaryInfo(date = it.date, filename = it.filename, size = it.size.toLong(), type = it.typeName, wordCount = it.wordCount.toLong())
    }

  fun supportFilesByKind(kind: String): List<CatalogFileEntry> =
    handle.supportFilesByKind(kind).map { file ->
      CatalogFileEntry(
        name = file.name,
        sizeBytes = file.sizeBytes.toLong(),
        installPath = file.installPath,
        url = file.url,
      )
    }

  @Throws(CatalogException::class)
  fun lookupDictionary(
    language: Language,
    word: String,
  ): WordWithTaggedEntries? = handle.lookupDictionary(language.code, word)

  @Throws(CatalogException::class)
  fun startTranscription(
    spoken: SpokenLanguage,
    listener: TranscriptionListener,
  ): SpeechTranscription =
    when (spoken) {
      is SpokenLanguage.Known -> handle.startTranscription(spoken.language.code, listener)
      is SpokenLanguage.Detect ->
        handle.startTranscriptionDetecting(spoken.first.code, spoken.others.map { it.code }, listener)
    }

  fun hasSpeechModel(languageCode: String): Boolean = handle.speechModelLanguages(languageCode).isNotEmpty()

  fun speechModelLanguages(languageCode: String): List<Language> = handle.speechModelLanguages(languageCode).map { checkNotNull(languageByCode(it)) }

  fun availabilityFor(language: Language?): LangAvailability? = availability.availabilityFor(language)

  fun hasTtsVoices(languageCode: String): Boolean = handle.hasTtsVoices(languageCode)

  fun cpuCores(): CpuCores = handle.cpuCores()

  fun probeInferenceCpu(): InferenceCpuProbe = handle.probeInferenceCpu()

  fun installedOcrEngines(languageCode: String): List<String> = handle.installedOcrEngines(languageCode)

  fun availableOcrEngines(languageCode: String): List<String> = handle.availableOcrEngines(languageCode)

  fun planOcrEngineDownload(
    languageCode: String,
    engine: String,
  ): DownloadPlan? = handle.planOcrEngineDownload(languageCode, engine)

  fun planOcrEngineDownloads(
    languageCodes: List<String>,
    engine: String,
  ): DownloadPlan = handle.planOcrEngineDownloads(languageCodes, engine)

  fun planOcrEngineUpgrades(
    languageCodes: List<String>,
    engine: String,
  ): DownloadPlan = handle.planOcrEngineUpgrades(languageCodes, engine)

  fun planTtsUpgrades(languageCodes: List<String>): DownloadPlan = handle.planTtsUpgrades(languageCodes)

  fun ttsUpgradeLanguageCodes(): List<String> = handle.ttsUpgradeLanguageCodes()

  fun planRepair(): DownloadPlan = handle.planRepair()

  fun ocrEngineReady(): Boolean = handle.ocrEngineReady()

  fun ttsVoicePickerRegions(languageCode: String): List<TtsVoicePickerRegion> = handle.ttsVoicePickerRegions(languageCode)

  fun installedTtsVoicePickerRegions(languageCode: String): List<TtsVoicePickerRegion> = handle.installedTtsVoicePickerRegions(languageCode)

  fun ttsSampleText(languageCode: String): String? = handle.ttsSampleText(languageCode)

  fun canSwapLanguages(from: Language, to: Language): Boolean = from != to && canTranslate(to, from)

  fun canTranslate(from: Language, to: Language): Boolean =
    from.code == to.code || (availability.canBeSource(from) && availability.canBeTarget(to))

  fun warmTranslationModels(
    from: Language,
    to: Language,
  ): Boolean = handle.warmTranslationModels(from.code, to.code)

  @Throws(CatalogException::class)
  suspend fun translateText(
    from: Language,
    to: Language,
    text: String,
  ): String = translationRequest { handle.translateText(from.code, to.code, text, it) }

  fun translateMixedTexts(
    inputs: List<String>,
    forcedSourceLanguage: Language?,
    targetLanguage: Language,
    availableLanguages: List<Language>,
  ): uniffi.translator_translate.MixedTextTranslationResult =
    handle.translateMixedTexts(
      inputs,
      forcedSourceLanguage?.code,
      targetLanguage.code,
      availableLanguages.map { it.code },
    )

  @Throws(CatalogException::class)
  fun translateHtmlFragments(
    from: Language,
    to: Language,
    fragments: List<String>,
  ): List<String> = handle.translateHtmlFragments(from.code, to.code, fragments)

  private suspend fun <T> translationRequest(call: (uniffi.bindings.VoxRequest) -> T): T =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
      val request = uniffi.bindings.VoxRequest()
      continuation.invokeOnCancellation { request.cancel() }
      if (continuation.isActive) continuation.resumeWith(runCatching { call(request) })
    }

  @Throws(CatalogException::class)
  suspend fun ocrImagePlan(
    img: uniffi.bindings.OcrImage,
    sourceSelection: uniffi.translator_core.OcrSourceSelection,
    to: Language,
    minConfidence: Int,
    readingOrder: ReadingOrder?,
    backgroundMode: BackgroundMode,
  ): uniffi.translator_core.RecognizedImageOverlay =
    translationRequest { request ->
      img.ocr(
        handle,
        sourceSelection,
        to.code,
        minConfidence.toUInt(),
        readingOrder,
        backgroundMode,
        request,
      )
    }

  @Throws(CatalogException::class)
  suspend fun ocrImageRetranslateInto(
    img: uniffi.bindings.OcrImage,
    plan: uniffi.translator_core.PreparedImageOverlay,
    from: Language,
    to: Language,
    minFontSizePx: Float,
    dstAddr: ULong,
  ): uniffi.bindings.RetranslateResult =
    translationRequest { img.retranslateInto(handle, plan, from.code, to.code, minFontSizePx, dstAddr, it) }

  @Throws(CatalogException::class)
  fun detectDocumentQuad(bitmap: Bitmap): uniffi.translator_align.DocumentDetection? =
    handle.detectDocumentQuad(rgbaBytes(bitmap), bitmap.width.toUInt(), bitmap.height.toUInt())

  @Throws(CatalogException::class)
  fun warpDocumentRgba(
    bitmap: Bitmap,
    quad: uniffi.translator_align.DocumentQuad,
    outWidth: Int? = null,
    outHeight: Int? = null,
    postprocess: Boolean = true,
  ): uniffi.translator_align.WarpedImageRgba =
    handle.warpDocumentRgba(
      rgbaBytes(bitmap),
      bitmap.width.toUInt(),
      bitmap.height.toUInt(),
      quad,
      outWidth?.toUInt(),
      outHeight?.toUInt(),
      postprocess,
    )

  @Throws(CatalogException::class)
  fun translateDocumentPath(
    inputPath: String,
    outputPath: String,
    from: Language,
    to: Language,
    pdfImages: PdfImages,
    txtLayout: TxtLayoutChoice,
    onProgress: (DocumentTranslationProgress) -> Unit = {},
    isCancelled: () -> Boolean = { false },
  ): String =
    handle.translateDocumentPathWithProgress(
      inputPath,
      outputPath,
      from.code,
      to.code,
      pdfImages,
      txtLayout.toUniffi(),
      object : DocumentProgressSink {
        override fun onProgress(event: DocumentProgressEvent) {
          onProgress(event.toDocumentTranslationProgress())
        }

        override fun isCancelled(): Boolean = isCancelled()
      },
    )

  /** Abort an in-flight document translation; workers stop within ~one batch. */
  fun cancelOngoingWork() = handle.cancelOngoingWork()

  fun planDownload(
    languageCode: String,
    feature: Feature,
    selectedTtsPackId: String? = null,
  ): DownloadPlan? = handle.planDownload(languageCode, feature, selectedTtsPackId)

  fun planSupportDownloadByKind(kind: String): DownloadPlan? = handle.planSupportDownloadByKind(kind)

  fun downloadTaskInstalled(task: DownloadTask): Boolean = handle.downloadTaskInstalled(task)

  fun prepareDelete(
    languageCode: String,
    feature: Feature,
  ): DeletePlan = handle.prepareDelete(languageCode, feature)

  fun prepareDeleteSupportByKind(kind: String): DeletePlan = handle.prepareDeleteSupportByKind(kind)

  fun prepareDeleteSupersededTts(
    languageCode: String,
    selectedPackId: String,
  ): DeletePlan = handle.prepareDeleteSupersededTts(languageCode, selectedPackId)

  fun prepareDeleteTtsPack(packId: String): DeletePlan = handle.prepareDeleteTtsPack(packId)

  fun defaultTtsPackIdForLanguage(languageCode: String): String? = handle.defaultTtsPackId(languageCode)

  fun sizeBytesForFeature(
    languageCode: String,
    feature: Feature,
  ): Long = handle.sizeBytes(languageCode, feature).toLong()

  fun supportSizeBytesByKind(kind: String): Long = handle.supportSizeBytesByKind(kind).toLong()

  fun supportInstalledByKind(kind: String): Boolean {
    val sizeBytes = supportSizeBytesByKind(kind)
    val plan = planSupportDownloadByKind(kind)
    val installed = plan != null && sizeBytes > 0 && plan.tasks.isEmpty()
    android.util.Log.i(
      "CatalogSupport",
      "supportInstalledByKind $kind: size=$sizeBytes tasks=${plan?.tasks?.size ?: -1} -> $installed",
    )
    return installed
  }

  fun availableTtsVoices(languageCode: String): List<TtsVoiceOption> =
    handle.availableTtsVoices(languageCode).map { voice ->
      TtsVoiceOption(
        name = voice.name,
        speakerId = voice.speakerId.toInt(),
        displayName = voice.displayName,
      )
    }

  fun installedTtsVoices(languageCode: String): List<uniffi.translator_core.InstalledTtsPack> = handle.installedTtsVoices(languageCode)

  @Throws(CatalogException::class)
  fun planSpeechChunks(
    languageCode: String,
    text: String,
    packId: String? = null,
    readUrlsAndHashtags: Boolean = false,
  ): List<SpeechChunkPlan> =
    handle
      .planSpeechChunks(
        languageCode,
        text,
        packId,
        if (readUrlsAndHashtags) UrlsAndHashtags.READ else UrlsAndHashtags.SKIP,
      ).map { chunk ->
        SpeechChunkPlan(
          content = chunk.content,
          isPhonemes = chunk.isPhonemes,
          pauseAfterMs = chunk.pauseAfterMs,
        )
      }

  @Throws(CatalogException::class)
  fun synthesizeSpeechPcm(
    languageCode: String,
    text: String,
    speechSpeed: Float,
    voiceName: String?,
    isPhonemes: Boolean,
    packId: String? = null,
  ): PcmAudio {
    val audio =
      handle.synthesizeSpeechPcm(languageCode, text, speechSpeed, voiceName, isPhonemes, packId)
    return PcmAudio(sampleRate = audio.sampleRate, pcmSamples = audio.pcmSamples.toShortArray())
  }
}
