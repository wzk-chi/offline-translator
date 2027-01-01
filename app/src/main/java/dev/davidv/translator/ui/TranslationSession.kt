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

package dev.davidv.translator.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import dev.davidv.translator.Feature
import dev.davidv.translator.HistoryTranslation
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.MainLanguagePair
import dev.davidv.translator.MainSelection
import dev.davidv.translator.MainSelectionRules
import dev.davidv.translator.OverlaySource
import dev.davidv.translator.PreparedImageOverlay
import dev.davidv.translator.ReadingOrder
import dev.davidv.translator.Script
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.TranslatedText
import dev.davidv.translator.TranslationCoordinator
import dev.davidv.translator.TranslationHistoryStore
import dev.davidv.translator.TranslationResult
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.nextReadingOrder
import dev.davidv.translator.ui.components.DetectedRegions
import dev.davidv.translator.ui.components.ImageWordSelection
import dev.davidv.translator.usableDefaults
import dev.davidv.translator.wordSelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface MainInput {
  val text: String

  data class Text(
    override val text: String,
  ) : MainInput

  // `display` starts as the original and becomes the rendered translation once OCR has run;
  // `text` is what OCR extracted from it.
  data class Image(
    val original: Bitmap,
    val display: Bitmap,
    override val text: String,
    val words: ImageWordSelection?,
  ) : MainInput

  data object Document : MainInput {
    override val text: String get() = ""
  }
}

// A detection belongs to the text revision that produced it.
internal data class LanguageDetection(
  val language: Language,
  val inputLength: Int,
)

internal fun refreshedDetection(
  text: String,
  detected: Language?,
): LanguageDetection? =
  if (text.isBlank()) null else detected?.let { LanguageDetection(it, text.length) }

enum class TextIssueKind { Detecting, Translating, Uncertain, NoTranslation, SameLanguage, MissingModel, MissingImageAssets, UnsupportedImage, Unsupported, Failed }

data class TextIssue(
  val kind: TextIssueKind,
  val from: Language? = null,
  val to: Language? = null,
  val missing: Language? = null,
  val downloadBytes: Long = 0L,
)

internal fun textDirectionIssue(
  from: Language,
  to: Language,
  state: LanguageAvailabilityState,
  canTranslate: (Language, Language) -> Boolean,
): TextIssue? {
  if (from == to) return TextIssue(TextIssueKind.SameLanguage, from, to)
  if (canTranslate(from, to)) return null
  // A missing catalog entry or an installed one-way pack cannot be fixed by downloading it again.
  val missing = when {
    !from.isEnglish && !state.canBeSource(from) -> from
    !to.isEnglish && !state.canBeTarget(to) -> to
    else -> null
  }?.takeIf { state.availabilityFor(it)?.translatorFiles == false }
  return TextIssue(
    if (missing != null) TextIssueKind.MissingModel else TextIssueKind.Unsupported,
    from, to, missing,
  )
}

internal fun TextIssue.withDownloadAvailability(available: Boolean): TextIssue =
  if (kind == TextIssueKind.MissingModel && !available) TextIssue(TextIssueKind.Unsupported, from, to) else this

internal fun ConversationDraft.needsReplacementConfirmation(saved: Boolean): Boolean =
  historyEligible && text.isNotBlank() && !saved

internal fun LanguageAvailabilityState.translationFiles(language: Language): Pair<Boolean, Boolean>? =
  availabilityFor(language)?.let { it.hasFromEnglish to it.hasToEnglish }

// Text, image and steer runs all write the same output for the same pair, so they share one
// in-flight job: starting any of them cancels the previous one, and so does every write to the
// selection or the input from outside the job. The exception is text that keeps changing, whose
// runs follow each other: each has to take the pair and the text once, when it starts.
class TranslationSession(
  private val scope: CoroutineScope,
  private val appContext: Context,
  private val translationCoordinator: TranslationCoordinator,
  private val settingsManager: SettingsManager,
  private val languageStateManager: LanguageStateManager,
  private val languageMetadataManager: LanguageMetadataManager,
  private val uiEvents: UiEvents,
  initialText: String,
  historyStore: TranslationHistoryStore? = null,
) {
  // Shared-text popups and bubbles use the configured defaults independently.
  private val isMainSession = historyStore != null
  private val _selection = MutableStateFlow(selectionRules().initial())
  val selection: StateFlow<MainSelection> = _selection.asStateFlow()

  private val _input = MutableStateFlow<MainInput>(MainInput.Text(initialText))
  val input: StateFlow<MainInput> = _input.asStateFlow()

  private val _output = MutableStateFlow<TranslatedText?>(null)
  val output: StateFlow<TranslatedText?> = _output.asStateFlow()
  private val _textIssue = MutableStateFlow<TextIssue?>(null)
  val textIssue: StateFlow<TextIssue?> = _textIssue.asStateFlow()

  private val history = historyStore?.let { ConversationHistoryRecorder(scope, it) }
  private val _activeInputSide = MutableStateFlow(ConversationSide.LOWER)
  val activeInputSide: StateFlow<ConversationSide> = _activeInputSide.asStateFlow()
  private val _upperText = MutableStateFlow("")
  val upperText: StateFlow<String> = _upperText.asStateFlow()
  private var lowerDraft = ConversationDraft(text = initialText, historyEligible = initialText.isBlank())
  private var upperDraft = ConversationDraft()
  private var draftSelection = _selection.value as? MainSelection.Ready
  private val savedDrafts = DraftCache()
  private val _requestVersions = MutableStateFlow(0L)
  internal val requestVersions = _requestVersions.asStateFlow()
  private val requestVersion: Long get() = _requestVersions.value
  private val detection = MutableStateFlow<LanguageDetection?>(null)
  val currentDetectedLanguage: StateFlow<Language?> =
    detection
      .map { it?.language }
      .stateIn(scope, SharingStarted.Eagerly, null)

  private val _ocrReadingOrder = MutableStateFlow<ReadingOrder?>(null)
  val ocrReadingOrder: StateFlow<ReadingOrder?> = _ocrReadingOrder.asStateFlow()

  private data class OcrCacheEntry(
    val plan: PreparedImageOverlay,
    val imageRef: Bitmap,
    val sourceScript: Script,
    val readingOrder: ReadingOrder?,
    // Owns the source pixels rust-side so a language switch re-renders without re-OCR or any
    // image copy across the FFI. Null for images translated via the legacy copying path.
    val ocrImage: uniffi.bindings.OcrImage?,
  )

  private var ocrCache: OcrCacheEntry? = null

  private var translationJob: Job? = null
  // Preserve alternatives and transliteration if the user taps back without editing.
  private var previousTranslation: TranslatedText? = null

  // A cancelled image run's cleanup can land after its replacement has started, so each run
  // clears only its own token instead of a shared boolean. The regions it found die with it.
  private class ImageRun {
    val regions = MutableStateFlow<DetectedRegions?>(null)
  }

  private val activeImageRun = MutableStateFlow<ImageRun?>(null)
  val isImageProcessing: StateFlow<Boolean> =
    activeImageRun.map { it != null }.stateIn(scope, SharingStarted.Eagerly, false)

  @OptIn(ExperimentalCoroutinesApi::class)
  val detectedRegions: StateFlow<DetectedRegions?> =
    activeImageRun
      .flatMapLatest { it?.regions ?: flowOf(null) }
      .stateIn(scope, SharingStarted.Eagerly, null)

  // japaneseSpaced is read by TranslationService itself; it is carried here only so
  // toggling the setting invalidates the request and re-runs the transliteration.
  private data class TransliterationRequest(
    val text: String,
    val from: Language,
    val japaneseSpaced: Boolean,
  )

  @OptIn(ExperimentalCoroutinesApi::class)
  val inputTransliterated: StateFlow<String?> =
    combine(_input, _upperText, _activeInputSide, _selection, settingsManager.settings) { input, upper, side, selection, settings ->
      val text = if (side == ConversationSide.UPPER) upper else input.text
      val enabled = settings.showTransliterationOnInput && input is MainInput.Text
      if (!enabled || selection !is MainSelection.Ready || text.isBlank()) {
        null
      } else {
        val from = if (side == ConversationSide.UPPER) selection.target else selection.source
        TransliterationRequest(text, from, from.code == "ja" && settings.addSpacesForJapaneseTransliteration)
      }
    }.distinctUntilChanged()
      .mapLatest { request ->
        if (request == null) {
          null
        } else {
          withContext(Dispatchers.Default) { translationCoordinator.transliterate(request.text, request.from) }
        }
      }.stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

  init {
    scope.launch {
      var lastAvailability = languageStateManager.languageState.value
      languageStateManager.languageState.collect { availability ->
        val previous = _selection.value
        val modelChanged = lastAvailability.activeModel != availability.activeModel
        val relevantChange = modelChanged || previous is MainSelection.Ready &&
          listOfNotNull(previous.source, previous.target, _textIssue.value?.missing, detection.value?.language).any {
            lastAvailability.translationFiles(it) != availability.translationFiles(it) ||
              (_input.value is MainInput.Image && _textIssue.value?.missing == it &&
                lastAvailability.availabilityFor(it)?.ocrFiles != availability.availabilityFor(it)?.ocrFiles)
          }
        // A source chosen from a suggestion can become usable only after its model downloads.
        if (previous is MainSelection.Ready && relevantChange &&
          (!lastAvailability.canBeSource(previous.source) || !lastAvailability.canBeTarget(previous.target)) &&
          availability.canBeSource(previous.source) && availability.canBeTarget(previous.target)
        ) {
          rememberMainPair(previous)
        }
        lastAvailability = availability
        // Preserve selected targets while a model is being installed.
        val next =
          if (!modelChanged && previous is MainSelection.Ready && availability.hasLanguages &&
            previous.targets.tabs.all { availability.availabilityFor(it) != null } &&
            availability.availabilityFor(previous.source) != null
          ) previous else selectionRules(availability).reconciled(previous)
        if (next == previous) {
          if (next is MainSelection.Ready && relevantChange) {
            ensureInputSide(next)
            retranslate(next)
          }
          return@collect
        }
        syncDraftLanguages(previous, next, preserveLower = lowerDraft.text.isNotBlank())
        _selection.value = next
        when (next) {
          // A language deletion can leave nothing to translate while a run is in flight.
          MainSelection.NoLanguages -> {
            invalidateRequest()
            _activeInputSide.value = ConversationSide.LOWER
            detection.value = null
            _output.value = null
            _textIssue.value = null
          }
          // A deleted language can take the pair the output was produced for with it.
          is MainSelection.Ready ->
            if (previous is MainSelection.Ready || history != null || _input.value.text.isNotBlank()) {
              ensureInputSide(next)
              _output.value = null
              retranslate(next)
            }
        }
      }
    }

    scope.launch {
      settingsManager.settings
        .map { it.disableCLD }
        .distinctUntilChanged()
        .drop(1)
        .collectLatest { disabled ->
          if (disabled) {
            detection.value = null
          } else {
            val selection = _selection.value as? MainSelection.Ready ?: return@collectLatest
            val input = _input.value
            if (_activeInputSide.value == ConversationSide.LOWER && input is MainInput.Text && !draft(ConversationSide.LOWER).composing) {
              refreshDetection(input.text, selection, requestVersion)
            }
          }
        }
    }

    // The availability collector handles pending text when the first model is installed.
    if (initialText.isNotBlank()) (_selection.value as? MainSelection.Ready)?.let { retranslate(it) }

    scope.launch {
      _selection
        .filterIsInstance<MainSelection.Ready>()
        .take(1)
        .collect { selection ->
          val from = selection.source
          val to = selection.target
          if (from != to && languageStateManager.canTranslate(from, to)) translationCoordinator.preloadModel(from, to)
        }
    }
  }

  fun handle(message: TranslatorMessage.PairMessage) {
    val selection = _selection.value as? MainSelection.Ready ?: return
    when (message) {
      is TranslatorMessage.TextInput -> setText(message.text, selection, message.pasted)
      is TranslatorMessage.EditAsText -> editAsText(message.text, message.language, selection)
      is TranslatorMessage.FromLang -> {
        detection.value = null
        select(selectionRules().withExplicitSource(selection, message.language), preserveCurrent = true)
      }
      is TranslatorMessage.ToLang ->
        select(selection.copy(targets = selection.targets.select(message.language)), preserveCurrent = true)
      is TranslatorMessage.AddTab ->
        select(selection.copy(targets = selection.targets.add(message.language)), preserveCurrent = true)
      is TranslatorMessage.RemoveTab -> removeTab(message.language, selection)
      TranslatorMessage.SwapLanguages -> {
        val source = selection.source
        if (source != selection.target && languageStateManager.canTranslate(selection.target, source)) {
          val swapped = selection.copy(source = selection.target, targets = selection.targets.select(source))
          detection.value = null
          select(swapped)
        }
      }
      is TranslatorMessage.SetImageUri -> {
        history?.flush()
        _textIssue.value = null
        _output.value = null
        replaceRun { version ->
          val bitmap = translationCoordinator.correctBitmap(message.uri, message.deleteAfterLoad)
          if (version != requestVersion) {
            bitmap.recycle()
            return@replaceRun
          }
          ocrCache = null
          val image = MainInput.Image(bitmap, bitmap, "", null)
          _input.value = image
          detection.value = null
          _output.value = null
          runImageTranslation(image, selection, version)
        }
      }
      TranslatorMessage.ToggleJapaneseOcrMode -> {
        _ocrReadingOrder.value = nextReadingOrder(_ocrReadingOrder.value)
        if (_input.value is MainInput.Image && textLanguages(selection, _activeInputSide.value).first.code == "ja") {
          retranslate(selection)
        }
      }
      is TranslatorMessage.Steer -> steer(message.forcedPrefix, selection)
    }
  }

  // Which language was spoken is already known, so the text isn't used to guess it.
  fun showDictated(
    text: String,
    language: Language,
  ) {
    // The last words can land after the last language was deleted.
    val selection = _selection.value as? MainSelection.Ready ?: return
    val side = if (history != null) _activeInputSide.value else ConversationSide.LOWER
    setDraft(side, ConversationDraft(text = text))
    val spoken = MainInput.Text(text)
    ocrCache = null
    if (side == ConversationSide.LOWER) _input.value = spoken
    _output.value = null
    _textIssue.value = null
    replaceRun { version ->
      if (side == ConversationSide.LOWER && !settingsManager.settings.value.disableCLD) {
        detection.value = LanguageDetection(language, text.length)
      }
      translate(spoken, selection, text, side, draft(side), version)
    }
  }

  fun setDefaultTarget(language: Language) {
    val availability = languageStateManager.languageState.value
    settingsManager.update {
      val updated = it.copy(defaultTargetLanguageCode = language.code, lastMainPair = null)
      if (availability.hasLanguages) usableDefaults(updated, availability) else updated
    }
    when (val selection = _selection.value) {
      // Settings is reachable before any pair is installed; the saved default is what the
      // first selection starts from once one is.
      MainSelection.NoLanguages -> Unit
      is MainSelection.Ready ->
        // A change in Settings should not overwrite an explicitly configured default source
        // with the source that happens to be open on the translation screen.
        select(selectionRules(availability).withDefaultTarget(selection, language), preserveCurrent = true, rememberPair = false)
    }
  }

  fun clearInput() {
    history?.flush()
    val side = _activeInputSide.value
    if (history != null && _input.value is MainInput.Text) {
      setDraft(ConversationSide.LOWER, ConversationDraft())
      setDraft(ConversationSide.UPPER, ConversationDraft())
      resetInput(MainInput.Text(""), side)
    } else if (history != null) {
      restoreConversation()
    } else {
      setDraft(side, ConversationDraft())
      resetInput(MainInput.Text(""))
    }
  }

  fun retryText() {
    (_selection.value as? MainSelection.Ready)?.let { retranslate(it) }
  }

  // A new share only replaces the lower draft. Unedited previews can be replaced directly.
  fun needsShareConfirmation(): Boolean =
    _input.value !is MainInput.Text ||
      lowerDraft.needsReplacementConfirmation(history?.isSaved(lowerDraft) == true)

  // A new external intent replaces the preview and invalidates its pending result.
  fun receiveSharedText(text: String) {
    history?.flush()
    resetInput(MainInput.Text(text))
    setDraft(ConversationSide.LOWER, ConversationDraft(text = text, historyEligible = false))
    (_selection.value as? MainSelection.Ready)?.let { retranslate(it) }
  }

  fun showDocument() {
    history?.flush()
    resetInput(MainInput.Document, _activeInputSide.value)
  }

  fun leaveDocument() {
    if (_input.value != MainInput.Document) return
    restoreConversation()
  }

  private fun restoreConversation() {
    resetInput(MainInput.Text(if (history != null) lowerDraft.text else ""), _activeInputSide.value)
    if (history != null) (_selection.value as? MainSelection.Ready)?.let { retranslate(it) }
  }

  fun shareImage() {
    val image = _input.value as? MainInput.Image ?: return
    uiEvents.send(UiEvent.ShareImage(image.display))
  }

  suspend fun sentencePreview(): TranslatedText? {
    val selection = _selection.value as? MainSelection.Ready ?: return null
    val original = _output.value ?: return null
    if (original.source.isBlank()) return null
    val version = requestVersion
    val (from, to) = textLanguages(selection, _activeInputSide.value)
    val result = translationCoordinator.steer(from, to, original.source, "")
    return (result as? TranslationResult.Success)?.result?.takeIf { version == requestVersion }
  }

  fun applySentence(original: TranslatedText, alternative: TranslatedText) {
    val selection = _selection.value as? MainSelection.Ready ?: return
    if (_output.value !== original || original.source != alternative.source) return
    val side = _activeInputSide.value
    val (from, to) = textLanguages(selection, side)
    publishText(alternative, invalidateRequest(), side, draft(side), from, to)
  }

  // Run a steer without committing it, for previewing what an alternative would
  // produce. Returns the fully re-decoded translation (not a spliced tail).
  suspend fun steerPreview(forcedPrefix: String): String? {
    val selection = _selection.value as? MainSelection.Ready ?: return null
    val source = _output.value?.source
    if (source.isNullOrBlank()) return null
    val version = requestVersion
    val (from, to) = textLanguages(selection, _activeInputSide.value)
    return when (val r = translationCoordinator.steer(from, to, source, forcedPrefix)) {
      is TranslationResult.Success -> r.result.translated.takeIf { version == requestVersion }
      is TranslationResult.Error -> null
    }
  }

  fun release() {
    val image = _input.value as? MainInput.Image ?: return
    if (!image.display.isRecycled) image.display.recycle()
    if (!image.original.isRecycled) image.original.recycle()
  }

  fun activateConversationSide(side: ConversationSide): Boolean {
    val selection = _selection.value as? MainSelection.Ready ?: return false
    if (history == null || !canUseSide(selection, side)) return false
    val previousSide = _activeInputSide.value
    if (previousSide == side && _input.value is MainInput.Text) return true
    history.flush()
    if (_input.value !is MainInput.Text) {
      resetInput(MainInput.Text(lowerDraft.text), side)
      retranslate(selection)
      return true
    }

    val source = draft(previousSide)
    val visible = _output.value
    val restored = previousTranslation?.takeIf { it.translated == source.text }
    invalidateRequest()
    previousTranslation = visible
    setDraft(previousSide, source.copy(composing = false))
    setDraft(side, draft(side).asVisibleInput(visible?.translated.orEmpty()))
    _input.value = MainInput.Text(lowerDraft.text)
    _output.value = restored ?: source.text.takeIf { it.isNotEmpty() }?.let { TranslatedText(it, null) }
    _textIssue.value = null
    detection.value = null
    _activeInputSide.value = side
    return true
  }

  fun enterHistory() {
    history?.flush()
    if (_activeInputSide.value == ConversationSide.UPPER) activateConversationSide(ConversationSide.LOWER)
  }

  fun editConversationText(side: ConversationSide, text: String, composing: Boolean = false, pasted: Boolean = false) {
    val selection = _selection.value as? MainSelection.Ready ?: return
    if (history == null || side != _activeInputSide.value || !canUseSide(selection, side)) return
    val previous = draft(side)
    if (previous.text == text && previous.composing == composing && _input.value is MainInput.Text) return
    val next =
      if (text.isEmpty() && !composing) {
        ConversationDraft(revision = previous.revision + 1)
      } else {
        previous.copy(
          text = text,
          revision = previous.revision + 1,
          composing = composing,
          historyEligible = previous.historyEligible || previous.text != text,
        )
      }
    setDraft(side, next)
    if (side == ConversationSide.LOWER) {
      ocrCache = null
      _input.value = MainInput.Text(text)
      detection.value = null
    }
    if (composing) {
      _output.value = null
      _textIssue.value = null
      invalidateRequest()
      return
    }
    retranslate(selection, debounce = !pasted && text.isNotBlank())
  }

  fun beginConversationSpeech(side: ConversationSide): ConversationSpeechRequest? {
    val selection = _selection.value as? MainSelection.Ready ?: return null
    if (history == null || !canUseSide(selection, side)) return null
    val (from, to) = textLanguages(selection, side)
    val draft = draft(side)
    history.flush()
    return ConversationSpeechRequest(side, from.code, to.code, draft.id, draft.revision, requestVersion)
  }

  fun acceptConversationSpeech(request: ConversationSpeechRequest, text: String) {
    val selection = _selection.value as? MainSelection.Ready ?: return
    val (from, to) = textLanguages(selection, request.side)
    val previous = draft(request.side)
    if (text.isBlank() || request.sessionVersion != requestVersion ||
      request.fromCode != from.code || request.toCode != to.code ||
      previous.id != request.draftId || previous.revision != request.revision ||
      !canUseSide(selection, request.side)
    ) {
      return
    }
    _activeInputSide.value = request.side
    if (request.side == ConversationSide.LOWER) detection.value = null
    setDraft(request.side, ConversationDraft(text = text))
    _input.value = MainInput.Text(lowerDraft.text)
    ocrCache = null
    _output.value = null
    retranslate(selection)
  }

  internal fun unsavedDraft(side: ConversationSide): ConversationDraft? =
    draft(side).takeIf {
      val visible = side == _activeInputSide.value || it.text == _output.value?.translated
      visible && it.needsReplacementConfirmation(history?.isSaved(it) == true)
    }

  private fun draft(side: ConversationSide): ConversationDraft =
    if (side == ConversationSide.UPPER) upperDraft else lowerDraft

  private fun setDraft(side: ConversationSide, draft: ConversationDraft) {
    if (side == ConversationSide.UPPER) {
      upperDraft = draft
      _upperText.value = draft.text
    } else {
      lowerDraft = draft
    }
  }

  private fun textLanguages(selection: MainSelection.Ready, side: ConversationSide): Pair<Language, Language> =
    if (side == ConversationSide.UPPER) selection.target to selection.source else selection.source to selection.target

  private fun canUseSide(selection: MainSelection.Ready, side: ConversationSide): Boolean =
    side == ConversationSide.LOWER || languageStateManager.canSwapLanguages(selection.source, selection.target)

  private fun ensureInputSide(selection: MainSelection.Ready) {
    if (!canUseSide(selection, _activeInputSide.value)) _activeInputSide.value = ConversationSide.LOWER
  }

  private fun syncDraftLanguages(
    previous: MainSelection,
    next: MainSelection,
    preserveLower: Boolean = false,
    preserveUpper: Boolean = false,
  ) {
    if (history == null || next !is MainSelection.Ready) return
    val oldSelection = draftSelection ?: previous as? MainSelection.Ready
    draftSelection = next
    if (oldSelection == null) return
    for (side in ConversationSide.entries) {
      val old = if (side == ConversationSide.UPPER) oldSelection.target else oldSelection.source
      val new = if (side == ConversationSide.UPPER) next.target else next.source
      val preserve = if (side == ConversationSide.LOWER) preserveLower else preserveUpper
      if (old.code == new.code || (preserve && draft(side).text.isNotBlank())) continue
      savedDrafts.save(side, old.code, draft(side))
      setDraft(side, savedDrafts.restore(side, new.code) ?: ConversationDraft())
      if (side == ConversationSide.LOWER && _input.value is MainInput.Text) {
        _input.value = MainInput.Text(lowerDraft.text)
        detection.value = null
      }
    }
  }

  private fun setText(
    text: String,
    selection: MainSelection.Ready,
    pasted: Boolean,
  ) {
    if (history != null) {
      if (activateConversationSide(ConversationSide.LOWER)) editConversationText(ConversationSide.LOWER, text, pasted = pasted)
      return
    }
    val current = _input.value
    if (current is MainInput.Text && current.text == text) return
    setDraft(ConversationSide.LOWER, ConversationDraft(text = text))
    ocrCache = null
    _input.value = MainInput.Text(text)
    detection.value = null
    retranslate(selection, debounce = !pasted && text.isNotBlank())
  }

  private fun editAsText(
    text: String,
    language: Language,
    selection: MainSelection.Ready,
  ) {
    if (history != null) {
      if (_activeInputSide.value == ConversationSide.UPPER && language == selection.target) {
        savedDrafts.save(ConversationSide.UPPER, language.code, upperDraft)
        setDraft(ConversationSide.UPPER, ConversationDraft(text = text, historyEligible = false))
        ocrCache = null
        detection.value = null
        _input.value = MainInput.Text(lowerDraft.text)
        retranslate(selection)
        return
      }
      val next = selection.copy(source = language)
      detection.value = null
      savedDrafts.save(ConversationSide.LOWER, selection.source.code, lowerDraft)
      draftSelection = next
      _selection.value = next
      setDraft(ConversationSide.LOWER, ConversationDraft(text = text, historyEligible = false))
      resetInput(MainInput.Text(text))
      retranslate(next)
      return
    }
    setDraft(ConversationSide.LOWER, ConversationDraft(text = text, historyEligible = false))
    resetInput(MainInput.Text(text))
    if (language == selection.source) {
      select(selection)
      return
    }
    select(selection.copy(source = language), preserveCurrent = true)
  }

  private fun removeTab(
    language: Language,
    selection: MainSelection.Ready,
  ) {
    val targets = selection.targets.remove(language)
    if (targets == selection.targets) return
    val next = selection.copy(targets = targets)
    if (next.target != selection.target) {
      select(next)
    } else {
      _selection.value = next
    }
  }

  private fun steer(
    forcedPrefix: String,
    selection: MainSelection.Ready,
  ) {
    val source = _output.value?.source
    if (source.isNullOrBlank()) return
    val side = _activeInputSide.value
    val current = draft(side)
    val (from, to) = textLanguages(selection, side)
    replaceRun { version ->
      when (val r = translationCoordinator.steer(from, to, source, forcedPrefix)) {
        is TranslationResult.Success -> publishText(r.result, version, side, current, from, to)
        is TranslationResult.Error -> Log.e("Steer", "Could not apply alternative")
      }
    }
  }

  private fun rememberMainPair(next: MainSelection.Ready) {
    if (!isMainSession || next.source == next.target || !languageStateManager.canTranslate(next.source, next.target)) return
    val pair = MainLanguagePair(next.source.code, next.target.code)
    settingsManager.update { it.copy(lastMainPair = pair) }
  }

  private fun select(
    next: MainSelection.Ready,
    preserveCurrent: Boolean = false,
    rememberPair: Boolean = true,
  ) {
    if (rememberPair) rememberMainPair(next)
    history?.flush()
    syncDraftLanguages(
      _selection.value, next,
      preserveLower = preserveCurrent,
      preserveUpper = preserveCurrent && _activeInputSide.value == ConversationSide.UPPER,
    )
    _selection.value = next
    ensureInputSide(next)
    _output.value = null
    retranslate(next)
  }

  private fun resetInput(next: MainInput, side: ConversationSide = ConversationSide.LOWER) {
    invalidateRequest()
    _activeInputSide.value = side
    ocrCache = null
    _input.value = next
    _output.value = null
    _textIssue.value = null
    detection.value = null
  }

  private fun invalidateRequest(): Long {
    previousTranslation = null
    history?.cancel()
    _requestVersions.value += 1
    translationJob?.cancel()
    translationJob = null
    return requestVersion
  }

  private fun replaceRun(block: suspend (Long) -> Unit) {
    val version = invalidateRequest()
    translationJob = scope.launch { block(version) }
  }

  private fun retranslate(selection: MainSelection.Ready, debounce: Boolean = false) {
    val input = _input.value
    val side = _activeInputSide.value
    val current = draft(side)
    _output.value = null
    _textIssue.value = null
    val text = if (side == ConversationSide.UPPER) current.text else input.text
    if (input is MainInput.Text && (current.composing || text.isBlank())) {
      invalidateRequest()
      if (side == ConversationSide.LOWER) detection.value = null
      return
    }
    replaceRun { version ->
      if (debounce) delay(300)
      if (side == ConversationSide.LOWER && input is MainInput.Text) {
        refreshDetection(text, selection, version)
      }
      if (version == requestVersion) translate(input, selection, text, side, current, version)
    }
  }

  private suspend fun refreshDetection(
    text: String,
    selection: MainSelection.Ready,
    version: Long,
  ) {
    if (settingsManager.settings.value.disableCLD) return
    val detected =
      if (text.none { it.isLetter() }) {
        null
      } else {
        detectLanguage(text, selection)
      }
    if (version != requestVersion || settingsManager.settings.value.disableCLD) return
    detection.value = refreshedDetection(text, detected)
  }

  private suspend fun detectLanguage(
    text: String,
    selection: MainSelection.Ready,
  ): Language? =
    translationCoordinator.detectLanguageRobust(
      text,
      hint = selection.source,
      languageStateManager.languageState.value.allLanguages(),
    )

  private suspend fun directionIssue(from: Language, to: Language): TextIssue? {
    val catalog = languageStateManager.catalog.value
    val issue = textDirectionIssue(from, to, catalog.availability, canTranslate = catalog::canTranslate)
    // Per-language downloads cannot add translation directions.
    return issue?.withDownloadAvailability(false)
  }

  private suspend fun translate(
    input: MainInput,
    selection: MainSelection.Ready,
    text: String,
    side: ConversationSide,
    draft: ConversationDraft,
    version: Long,
  ) {
    when (input) {
      is MainInput.Text -> {
        if (text.isBlank()) {
          _output.value = null
          _textIssue.value = null
          return
        }
        if (text.none { it.isLetter() }) {
          _output.value = null
          _textIssue.value = TextIssue(TextIssueKind.NoTranslation)
          return
        }
        val (from, to) = textLanguages(selection, side)
        if (side == ConversationSide.UPPER && !canUseSide(selection, side)) return
        val issue = directionIssue(from, to)
        if (version != requestVersion) return
        if (issue != null) {
          _textIssue.value = issue
          return
        }
        _textIssue.value = TextIssue(TextIssueKind.Translating, from, to)
        val result = translationCoordinator.translateText(from, to, text.trim())
        if (version != requestVersion) return
        when (result) {
          is TranslationResult.Success -> {
            _textIssue.value = null
            publishText(result.result, version, side, draft, from, to)
          }
          is TranslationResult.Error -> {
            _output.value = null
            _textIssue.value = TextIssue(TextIssueKind.Failed, from, to)
            Log.w("TranslationSession", "Translation failed: ${result.message}")
          }
        }
      }
      is MainInput.Image -> runImageTranslation(input, selection, version)
      MainInput.Document -> _output.value = null
    }
  }

  private fun publishText(
    result: TranslatedText,
    version: Long,
    side: ConversationSide,
    draft: ConversationDraft,
    from: Language,
    to: Language,
  ) {
    if (version != requestVersion) return
    _output.value = result
    val recorder = history ?: return
    if (_input.value !is MainInput.Text || draft.composing || draft.text.isBlank() || result.translated.isBlank()) return
    if (!draft.historyEligible) return
    recorder.schedule(HistoryTranslation(draft.id, from.code, to.code, draft.text, result.translated), draft.revision) {
      version == requestVersion && _activeInputSide.value == side && draft == this.draft(side)
    }
  }

  private suspend fun runImageTranslation(
    image: MainInput.Image,
    selection: MainSelection.Ready,
    version: Long,
  ) {
    val (from, to) = textLanguages(selection, _activeInputSide.value)
    val catalog = languageStateManager.catalog.value
    val issue = directionIssue(from, to) ?: if (catalog.availabilityFor(from)?.ocrFiles != true) {
      withContext(Dispatchers.IO) {
        val bytes = catalog.planDownload(from.code, Feature.CORE)?.totalSize?.toLong() ?: 0L
        if (catalog.availableOcrEngines(from.code).isEmpty() || bytes == 0L) {
          TextIssue(TextIssueKind.UnsupportedImage, from, to)
        } else {
          TextIssue(TextIssueKind.MissingImageAssets, from, to, from, bytes)
        }
      }
    } else null
    if (version != requestVersion) return
    if (issue != null) {
      _textIssue.value = issue
      _input.value = image.copy(display = image.original, words = null)
      _output.value = null
      return
    }
    _textIssue.value = null
    val run = ImageRun()
    activeImageRun.value = run
    try {
      translateImage(image, from, to, run, version)
    } finally {
      activeImageRun.compareAndSet(run, null)
    }
  }

  private suspend fun translateImage(
    image: MainInput.Image,
    fromLang: Language,
    toLang: Language,
    run: ImageRun,
    version: Long,
  ) {
    _input.value = image.copy(words = null)
    val readingOrder = if (fromLang.code == "ja") _ocrReadingOrder.value else null
    val cached =
      ocrCache?.takeIf { entry ->
          entry.imageRef === image.original &&
          entry.readingOrder == readingOrder &&
          entry.sourceScript == fromLang.script
      }
    val result =
      if (cached != null) {
        Log.d("OCR", "reusing OCR result for source=${fromLang.code} (script=${fromLang.script})")
        translationCoordinator.retranslateImageWithOverlay(cached.plan, fromLang, toLang, ocrImage = cached.ocrImage)
      } else {
        val source = OverlaySource.Fixed(fromLang, readingOrder)
        translationCoordinator.translateImageWithOverlay(
          source,
          toLang,
          image.original,
          onMissingDetectedLanguage = { detected ->
            if (version == requestVersion) detection.value = LanguageDetection(detected, 0)
          },
          onDetectedRegions = { boxes, w, h ->
            run.regions.value = DetectedRegions(w, h, boxes)
          },
        )
      }
    if (result == null || version != requestVersion) return
    _input.value =
      image.copy(
        display = result.correctedBitmap,
        text = result.extractedText,
        words = result.wordSelection(toLang),
      )
    _output.value = TranslatedText(result.translatedText, null)
    ocrCache =
      OcrCacheEntry(
        plan = result.metadata,
        imageRef = image.original,
        sourceScript = fromLang.script,
        readingOrder = readingOrder,
        ocrImage = result.ocrImage,
      )
  }

  private fun selectionRules(availability: LanguageAvailabilityState = languageStateManager.languageState.value) =
    MainSelectionRules(
      availability,
      settingsManager.settings.value.let { if (isMainSession) it else it.copy(lastMainPair = null) },
      languageMetadataManager.metadata.value,
      languageStateManager::canTranslate,
    )
}
