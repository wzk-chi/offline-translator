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
import dev.davidv.translator.FromLangChange
import dev.davidv.translator.HistoryTranslation
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.MainSelection
import dev.davidv.translator.MainSelectionRules
import dev.davidv.translator.OverlaySource
import dev.davidv.translator.PreparedImageOverlay
import dev.davidv.translator.R
import dev.davidv.translator.ReadingOrder
import dev.davidv.translator.Script
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.StoredSource
import dev.davidv.translator.TranslatedText
import dev.davidv.translator.TranslationCoordinator
import dev.davidv.translator.TranslationHistoryStore
import dev.davidv.translator.TranslationResult
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.nextReadingOrder
import dev.davidv.translator.ui.components.DetectedRegions
import dev.davidv.translator.ui.components.ImageWordSelection
import dev.davidv.translator.wordSelection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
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

// A text detection only stays valid while the input is at least as long as
// the text that produced it; deleting below that point drops the detection
// so a stale suggestion can't outlive the words it was based on.
internal data class LanguageDetection(
  val language: Language,
  val inputLength: Int,
)

internal fun refreshedDetection(
  prior: LanguageDetection?,
  text: String,
  detected: Language?,
): LanguageDetection? =
  when {
    text.isBlank() -> null
    detected != null -> LanguageDetection(detected, text.length)
    else -> prior?.takeIf { text.length >= it.inputLength }
  }

// The pair can't name one language twice, so text already in the target language leaves the
// previous source selected.
internal fun inputLanguage(
  selection: MainSelection.Ready,
  isAutoSource: Boolean,
  detected: Language?,
): Language = if (isAutoSource && detected == selection.target) selection.target else selection.source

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
  private val _selection = MutableStateFlow(selectionRules().initial())
  val selection: StateFlow<MainSelection> = _selection.asStateFlow()

  private val _isAutoSource =
    MutableStateFlow(settingsManager.settings.value.let { it.defaultSource == StoredSource.Auto && !it.disableCLD })
  val isAutoSource: StateFlow<Boolean> = _isAutoSource.asStateFlow()

  private val _input = MutableStateFlow<MainInput>(MainInput.Text(initialText))
  val input: StateFlow<MainInput> = _input.asStateFlow()

  private val _output = MutableStateFlow<TranslatedText?>(null)
  val output: StateFlow<TranslatedText?> = _output.asStateFlow()

  private val history = historyStore?.let { ConversationHistoryRecorder(scope, it) }
  private val _activeInputSide = MutableStateFlow(ConversationSide.LOWER)
  val activeInputSide: StateFlow<ConversationSide> = _activeInputSide.asStateFlow()
  private val _lowerText = MutableStateFlow(initialText)
  val lowerText: StateFlow<String> = _lowerText.asStateFlow()
  private val _upperText = MutableStateFlow("")
  val upperText: StateFlow<String> = _upperText.asStateFlow()
  private var lowerDraft = ConversationDraft(text = initialText, historyEligible = initialText.isBlank())
  private var upperDraft = ConversationDraft()
  private var draftSelection = _selection.value as? MainSelection.Ready
  private val savedDrafts = mutableMapOf<Pair<ConversationSide, String>, ConversationDraft>()
  private val successfulDrafts = mutableMapOf<ConversationSide, Pair<String, Long>>()
  private var requestVersion = 0L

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

  private val runs = TranslationRuns(scope)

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
  private val transliterationInputs =
    combine(_input, _upperText, _activeInputSide) { input, upper, side -> Triple(input, upper, side) }

  @OptIn(ExperimentalCoroutinesApi::class)
  val inputTransliterated: StateFlow<String?> =
    combine(transliterationInputs, _selection, settingsManager.settings, _isAutoSource, detection) {
        texts, selection, settings, isAuto, detectionState ->
      val (input, upper, side) = texts
      val text = if (side == ConversationSide.UPPER) upper else input.text
      val enabled = settings.showTransliterationOnInput && input is MainInput.Text
      if (!enabled || selection !is MainSelection.Ready || text.isBlank()) {
        null
      } else {
        val from =
          if (side == ConversationSide.UPPER) {
            textLanguages(selection, side).first
          } else {
            inputLanguage(selection, isAuto, detectionState?.language)
          }
        TransliterationRequest(text, from, settings.addSpacesForJapaneseTransliteration)
      }
    }.distinctUntilChanged()
      .mapLatest { request ->
        if (request == null) {
          null
        } else {
          withContext(Dispatchers.Default) { translationCoordinator.transliterate(request.text, request.from) }
        }
      }.stateIn(scope, SharingStarted.Eagerly, null)

  init {
    scope.launch {
      languageStateManager.languageState.collect { availability ->
        val previous = _selection.value
        val next = selectionRules(availability).reconciled(previous)
        if (next == previous) {
          if (next is MainSelection.Ready && !canUseSide(next, _activeInputSide.value)) {
            _activeInputSide.value = ConversationSide.LOWER
            _output.value = null
            retranslate(next)
          }
          return@collect
        }
        syncDraftLanguages(previous, next)
        _selection.value = next
        when (next) {
          // A language deletion can leave nothing to translate while a run is in flight.
          MainSelection.NoLanguages -> {
            invalidateRequest()
            runs.cancel()
            _activeInputSide.value = ConversationSide.LOWER
            _output.value = null
          }
          // A deleted language can take the pair the output was produced for with it.
          is MainSelection.Ready ->
            if (previous is MainSelection.Ready || history != null) {
              ensureInputSide(next)
              _output.value = null
              retranslate(next)
            }
        }
      }
    }

    // Owned by the runs so text typed before it finishes cancels it instead of being
    // overwritten by the initial text's late result.
    if (initialText.isNotBlank()) {
      scope.launch {
        val start = _selection.filterIsInstance<MainSelection.Ready>().first()
        if (_input.value == MainInput.Text(initialText)) {
          replaceRun { version -> translateInitialText(initialText, start, version) }
        }
      }
    }

    scope.launch {
      _selection
        .filterIsInstance<MainSelection.Ready>()
        .map { it.source to it.target }
        .distinctUntilChanged()
        .collect { (from, to) -> translationCoordinator.preloadModel(from, to) }
    }
  }

  fun handle(message: TranslatorMessage.PairMessage) {
    val selection = _selection.value as? MainSelection.Ready ?: return
    when (message) {
      is TranslatorMessage.TextInput -> setText(message.text, selection)
      is TranslatorMessage.EditAsText -> editAsText(message.text, message.language, selection)
      is TranslatorMessage.FromLang -> {
        _isAutoSource.value = false
        select(selectionRules().withSource(selection, message.language, message.change))
      }
      TranslatorMessage.EnableAutoSource -> {
        _isAutoSource.value = true
        select(selection)
      }
      is TranslatorMessage.ToLang ->
        select(selectionRules().normalized(selection.source, selection.targets.select(message.language)))
      is TranslatorMessage.AddTab ->
        select(selectionRules().normalized(selection.source, selection.targets.add(message.language)))
      is TranslatorMessage.RemoveTab -> removeTab(message.language, selection)
      TranslatorMessage.SwapLanguages ->
        selectionRules().swapped(selection)?.let { swapped ->
          _isAutoSource.value = false
          select(swapped)
        }
      is TranslatorMessage.SetImageUri -> {
        history?.flush()
        _activeInputSide.value = ConversationSide.LOWER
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
        if (_input.value is MainInput.Image && selection.source.code == "ja") {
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
    if (history != null) {
      ensureInputSide(selection)
      val side = _activeInputSide.value
      setDraft(side, ConversationDraft(text = text))
      if (side == ConversationSide.LOWER) _input.value = MainInput.Text(text)
      detection.value = LanguageDetection(language, text.length)
      retranslate(selection)
      return
    }
    val spoken = MainInput.Text(text)
    val heard = LanguageDetection(language, text.length)
    ocrCache = null
    _input.value = spoken
    if (detection.value?.language != language) {
      detection.value = heard
      replaceRun { version ->
        val pair = withAutoSource(currentPair("dictated text"))
        translate(spoken, pair, text, ConversationSide.LOWER, draft(ConversationSide.LOWER), version)
      }
      return
    }
    val version = requestVersion
    runs.update {
      detection.value = heard
      val pair = withAutoSource(currentPair("dictated text"))
      translate(spoken, pair, text, ConversationSide.LOWER, draft(ConversationSide.LOWER), version)
    }
  }

  fun setDefaultTarget(language: Language) {
    settingsManager.update { it.copy(defaultTargetLanguageCode = language.code) }
    when (val selection = _selection.value) {
      // Settings is reachable before any pair is installed; the saved default is what the
      // first selection starts from once one is.
      MainSelection.NoLanguages -> Unit
      is MainSelection.Ready ->
        select(selectionRules().normalized(selection.source, selection.targets.select(language)))
    }
  }

  fun clearInput() {
    if (history != null && _input.value is MainInput.Text) {
      editConversationText(_activeInputSide.value, "")
    } else if (history != null) {
      resetInput(MainInput.Text(lowerDraft.text))
      (_selection.value as? MainSelection.Ready)?.let(::retranslate)
    } else {
      resetInput(MainInput.Text(""))
    }
  }

  fun showDocument() {
    history?.flush()
    resetInput(MainInput.Document)
  }

  fun leaveDocument() {
    if (_input.value != MainInput.Document) return
    resetInput(MainInput.Text(if (history != null) lowerDraft.text else ""))
    if (history != null) (_selection.value as? MainSelection.Ready)?.let(::retranslate)
  }

  fun shareImage() {
    val image = _input.value as? MainInput.Image ?: return
    uiEvents.send(UiEvent.ShareImage(image.display))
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
    if (_activeInputSide.value == side && _input.value is MainInput.Text) return true
    history.flush()
    _activeInputSide.value = side
    if (_input.value !is MainInput.Text) {
      ocrCache = null
      _input.value = MainInput.Text(lowerDraft.text)
    }
    _output.value = null
    retranslate(selection)
    return true
  }

  fun enterHistory() {
    history?.flush()
    if (_activeInputSide.value == ConversationSide.UPPER) activateConversationSide(ConversationSide.LOWER)
  }

  fun editConversationText(side: ConversationSide, text: String, composing: Boolean = false) {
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
      if (text.isBlank()) detection.value = null
    }
    retranslate(selection)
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
    setDraft(request.side, ConversationDraft(text = text))
    _input.value = MainInput.Text(lowerDraft.text)
    ocrCache = null
    _output.value = null
    retranslate(selection)
  }

  fun hasUntranslatedDraft(side: ConversationSide): Boolean {
    val current = draft(side)
    return current.text.isNotBlank() && successfulDrafts[side] != (current.id to current.revision)
  }

  private fun draft(side: ConversationSide): ConversationDraft =
    if (side == ConversationSide.UPPER) upperDraft else lowerDraft

  private fun setDraft(side: ConversationSide, draft: ConversationDraft) {
    if (side == ConversationSide.UPPER) {
      upperDraft = draft
      _upperText.value = draft.text
    } else {
      lowerDraft = draft
      _lowerText.value = draft.text
    }
  }

  private fun textLanguages(selection: MainSelection.Ready, side: ConversationSide): Pair<Language, Language> =
    if (side == ConversationSide.UPPER) selection.target to selection.source else selection.source to selection.target

  private fun canUseSide(selection: MainSelection.Ready, side: ConversationSide): Boolean =
    side == ConversationSide.LOWER ||
      (!_isAutoSource.value || detection.value?.language?.code == selection.source.code) &&
      languageStateManager.canTranslate(selection.target, selection.source)

  private fun ensureInputSide(selection: MainSelection.Ready) {
    if (!canUseSide(selection, _activeInputSide.value)) _activeInputSide.value = ConversationSide.LOWER
  }

  private fun syncDraftLanguages(previous: MainSelection, next: MainSelection, preserveLower: Boolean = false) {
    if (history == null || next !is MainSelection.Ready) return
    val oldSelection = draftSelection ?: previous as? MainSelection.Ready
    draftSelection = next
    if (oldSelection == null) return
    for (side in ConversationSide.entries) {
      val old = textLanguages(oldSelection, side).first
      val new = textLanguages(next, side).first
      if (old.code == new.code || preserveLower && side == ConversationSide.LOWER) continue
      savedDrafts[side to old.code] = draft(side)
      setDraft(side, savedDrafts.remove(side to new.code) ?: ConversationDraft())
      if (side == ConversationSide.LOWER && _input.value is MainInput.Text) {
        _input.value = MainInput.Text(lowerDraft.text)
        detection.value = null
      }
    }
  }

  private fun setText(
    text: String,
    selection: MainSelection.Ready,
  ) {
    if (history != null) {
      if (activateConversationSide(ConversationSide.LOWER)) editConversationText(ConversationSide.LOWER, text)
      return
    }
    val current = _input.value
    if (current is MainInput.Text && current.text == text) return
    val typed = MainInput.Text(text)
    ocrCache = null
    _input.value = typed
    if (text.isBlank()) {
      detection.value = null
      retranslate(selection)
      return
    }
    // The run before this one may have changed the source.
    val version = invalidateRequest()
    runs.update {
      val resolved = withDetectedSource(text, currentPair("typed text"), version)
      if (version == requestVersion) {
        translate(typed, resolved, text, ConversationSide.LOWER, draft(ConversationSide.LOWER), version)
      }
    }
  }

  private fun editAsText(
    text: String,
    language: Language,
    selection: MainSelection.Ready,
  ) {
    if (history != null) {
      val next = if (language == selection.source) selection else selectionRules().withSource(selection, language, FromLangChange.MovePreviousToTarget)
      if (next != selection) _isAutoSource.value = false
      syncDraftLanguages(selection, next)
      _selection.value = next
      setDraft(ConversationSide.LOWER, ConversationDraft(text = text, historyEligible = false))
      resetInput(MainInput.Text(text))
      retranslate(next)
      return
    }
    resetInput(MainInput.Text(text))
    if (language == selection.source) {
      select(selection)
      return
    }
    _isAutoSource.value = false
    select(selectionRules().withSource(selection, language, FromLangChange.MovePreviousToTarget))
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

  private fun select(next: MainSelection.Ready) {
    history?.flush()
    syncDraftLanguages(_selection.value, next)
    _selection.value = next
    ensureInputSide(next)
    _output.value = null
    retranslate(next)
  }

  private fun resetInput(next: MainInput) {
    invalidateRequest()
    runs.cancel()
    _activeInputSide.value = ConversationSide.LOWER
    ocrCache = null
    _input.value = next
    _output.value = null
    detection.value = null
  }

  private fun invalidateRequest(): Long {
    history?.cancel()
    requestVersion += 1
    return requestVersion
  }

  private fun replaceRun(block: suspend (Long) -> Unit) {
    val version = invalidateRequest()
    runs.replace { block(version) }
  }

  private fun currentPair(request: String): MainSelection.Ready {
    val selection = _selection.value
    check(selection is MainSelection.Ready) { "$request needs a language pair but none is selected" }
    return selection
  }

  private fun retranslate(selection: MainSelection.Ready) {
    val input = _input.value
    val side = _activeInputSide.value
    val current = draft(side)
    replaceRun { version ->
      val text = if (side == ConversationSide.UPPER) current.text else input.text
      val resolved =
        if (side == ConversationSide.LOWER) {
          withDetectedSource(text, selection, version)
        } else {
          selection
        }
      if (version == requestVersion) translate(input, resolved, text, side, current, version)
    }
  }

  private suspend fun withDetectedSource(
    text: String,
    selection: MainSelection.Ready,
    version: Long,
  ): MainSelection.Ready {
    if (settingsManager.settings.value.disableCLD) return selection
    val detected =
      if (text.isBlank()) {
        null
      } else {
        detectLanguage(text, selection)
      }
    if (version != requestVersion) return selection
    detection.value = refreshedDetection(detection.value, text, detected)
    return withAutoSource(selection)
  }

  // Under Auto the selected source is whatever was there before, so it says nothing about the text.
  private suspend fun detectLanguage(
    text: String,
    selection: MainSelection.Ready,
  ): Language? =
    translationCoordinator.detectLanguageRobust(
      text,
      hint = selection.source.takeUnless { _isAutoSource.value },
      languageStateManager.languageState.value.allLanguages(),
    )

  // A model fed a script it wasn't trained on copies its input to the output.
  private suspend fun isUnusableAutoSource(
    selection: MainSelection.Ready,
    text: String,
  ): Boolean =
    _isAutoSource.value &&
      detection.value?.language != selection.target &&
      !translationCoordinator.mayBeWrittenIn(selection.source, text)

  private fun withAutoSource(selection: MainSelection.Ready): MainSelection.Ready {
    val source = detection.value?.language?.takeIf { _isAutoSource.value && canBeSource(it) }
    if (source == null || source == selection.target) return selection
    return selectionRules().normalized(source, selection.targets).also { next ->
      syncDraftLanguages(selection, next, preserveLower = true)
      _selection.value = next
    }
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
        val from =
          if (side == ConversationSide.LOWER) {
            inputLanguage(selection, _isAutoSource.value, detection.value?.language)
          } else {
            textLanguages(selection, side).first
          }
        val to = textLanguages(selection, side).second
        if (side == ConversationSide.UPPER && !canUseSide(selection, side)) return
        if (isUnusableAutoSource(selection.copy(source = from, target = to), text)) {
          if (version == requestVersion) _output.value = null
          return
        }
        val result = translationCoordinator.translateText(from, to, text.trim())
        if (version != requestVersion) return
        when (result) {
          is TranslationResult.Success -> publishText(result.result, version, side, draft, from, to)
          is TranslationResult.Error -> {
            _output.value = null
            uiEvents.send(UiEvent.ShowToast(appContext.getString(R.string.translation_error, result.message)))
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
    successfulDrafts[side] = draft.id to draft.revision
    if (!draft.historyEligible) return
    recorder.schedule(HistoryTranslation(draft.id, from.code, to.code, draft.text, result.translated)) {
      version == requestVersion && _activeInputSide.value == side && draft == this.draft(side)
    }
  }

  private suspend fun translateInitialText(
    text: String,
    start: MainSelection.Ready,
    version: Long,
  ) {
    val detected =
      if (!settingsManager.settings.value.disableCLD) {
        detectLanguage(text, start)
      } else {
        null
      }
    if (version != requestVersion) return
    detection.value = detected?.let { LanguageDetection(it, text.length) }
    if (detected != null && !canBeSource(detected)) return
    val selection = detected?.let { selectionRules().normalized(it, start.targets) } ?: start
    syncDraftLanguages(start, selection, preserveLower = true)
    _selection.value = selection
    if (isUnusableAutoSource(selection, text)) return
    val translated = translationCoordinator.translateText(selection.source, selection.target, text)
    if (version == requestVersion) _output.value = (translated as? TranslationResult.Success)?.result
  }

  private suspend fun runImageTranslation(
    image: MainInput.Image,
    selection: MainSelection.Ready,
    version: Long,
  ) {
    val run = ImageRun()
    activeImageRun.value = run
    try {
      translateImage(image, selection, run, version)
    } finally {
      activeImageRun.compareAndSet(run, null)
    }
  }

  private suspend fun translateImage(
    image: MainInput.Image,
    selection: MainSelection.Ready,
    run: ImageRun,
    version: Long,
  ) {
    val fromLang = selection.source
    val toLang = selection.target
    _input.value = image.copy(words = null)
    val readingOrder = if (fromLang.code == "ja") _ocrReadingOrder.value else null
    val cached =
      ocrCache?.takeIf { entry ->
        !_isAutoSource.value &&
          entry.imageRef === image.original &&
          entry.readingOrder == readingOrder &&
          entry.sourceScript == fromLang.script
      }
    val result =
      if (cached != null) {
        Log.d("OCR", "reusing OCR result for source=${fromLang.code} (script=${fromLang.script})")
        translationCoordinator.retranslateImageWithOverlay(cached.plan, fromLang, toLang, ocrImage = cached.ocrImage)
      } else {
        val source =
          if (_isAutoSource.value && !settingsManager.settings.value.disableCLD) {
            OverlaySource.Auto(readingOrder)
          } else {
            OverlaySource.Fixed(fromLang, readingOrder)
          }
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

  private fun canBeSource(language: Language): Boolean = languageStateManager.languageState.value.canBeSource(language)

  private fun selectionRules(availability: LanguageAvailabilityState = languageStateManager.languageState.value) =
    MainSelectionRules(
      availability,
      settingsManager.settings.value,
      languageMetadataManager.metadata.value,
      languageStateManager::canTranslate,
    )
}
