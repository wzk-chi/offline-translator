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
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.FileEvent
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.LaunchMode
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.SpokenLanguage
import dev.davidv.translator.TranslationCoordinator
import dev.davidv.translator.TranslationHistoryEntry
import dev.davidv.translator.TranslationHistoryStore
import dev.davidv.translator.TranslatorMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import java.io.IOException

class TranslatorViewModel(
  appContext: Context,
  translationCoordinator: TranslationCoordinator,
  val settingsManager: SettingsManager,
  filePathManager: FilePathManager,
  catalogRepository: CatalogRepository,
  val languageMetadataManager: LanguageMetadataManager,
  initialText: String,
  initialLaunchMode: LaunchMode,
  private val historyStore: TranslationHistoryStore? = null,
) : ViewModel() {
  val languageStateManager = LanguageStateManager(viewModelScope, catalogRepository)
  val hasConversationHome = historyStore != null

  private val eventSink = UiEvents(viewModelScope)
  val uiEvents: SharedFlow<UiEvent> = eventSink.flow

  val translation =
    TranslationSession(
      scope = viewModelScope,
      appContext = appContext,
      translationCoordinator = translationCoordinator,
      settingsManager = settingsManager,
      languageStateManager = languageStateManager,
      languageMetadataManager = languageMetadataManager,
      uiEvents = eventSink,
      initialText = initialText,
      historyStore = historyStore,
    )

  val dictionary = DictionarySession(languageStateManager.catalog, eventSink)

  val documents =
    DocumentSession(
      scope = viewModelScope,
      appContext = appContext,
      filePathManager = filePathManager,
      onStarted = translation::showDocument,
      onCancelled = translation::leaveDocument,
    )

  val speech =
    SpeechController(
      scope = viewModelScope,
      appContext = appContext,
      translationCoordinator = translationCoordinator,
      uiEvents = eventSink,
      selection = translation.selection,
      catalog = languageStateManager.catalog,
    )

  val dictation =
    DictationController(
      scope = viewModelScope,
      appContext = appContext,
      catalog = languageStateManager.catalog,
      uiEvents = eventSink,
      onText = translation::showDictated,
      onConversationText = translation::acceptConversationSpeech,
    )

  private val _currentLaunchMode = MutableStateFlow(initialLaunchMode)
  val currentLaunchMode: StateFlow<LaunchMode> = _currentLaunchMode.asStateFlow()

  private val _modalVisible = MutableStateFlow(true)
  val modalVisible: StateFlow<Boolean> = _modalVisible.asStateFlow()

  private val _pendingSharedImage = Channel<Uri>(Channel.CONFLATED)
  val pendingSharedImage: Flow<Uri> = _pendingSharedImage.receiveAsFlow()

  // Null distinguishes the initial read from an empty history. Recording never needs a subscriber.
  val historyEntries: StateFlow<List<TranslationHistoryEntry>?> =
    (historyStore?.entries ?: flowOf(emptyList<TranslationHistoryEntry>()))
      .retryWhen { cause, _ ->
        if (cause !is IOException) return@retryWhen false
        delay(2000)
        true
      }.catch { cause ->
        if (cause !is SerializationException) throw cause
        Log.w("TranslationHistory", "Could not read translation history")
        emit(emptyList())
      }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), null)

  private var initialShareDelivered = false

  // Deep link from the system TTS settings ("install voice data"). Conflated so a
  // request raised before the UI is listening is still delivered, exactly once.
  private val _languageManagerRequests = Channel<Unit>(Channel.CONFLATED)
  val languageManagerRequests: Flow<Unit> = _languageManagerRequests.receiveAsFlow()

  init {
    if (historyStore != null) {
      viewModelScope.launch {
        // Draft edits and side changes can bypass handleMessage. An invalidated
        // speech result can no longer be applied, so stop recording as well.
        translation.requestVersions.collect { dictation.cancelStaleConversation(it) }
      }
    }
    viewModelScope.launch {
      languageStateManager.fileEvents.collect { event ->
        when (event) {
          is FileEvent.Error -> {
            eventSink.send(UiEvent.ShowToast(event.message))
            Log.w("TranslatorViewModel", "Error event: ${event.message}")
          }
        }
      }
    }
  }

  fun handleMessage(message: TranslatorMessage) {
    if (message !is TranslatorMessage.TextInput) {
      Log.d("HandleMessage", message.javaClass.simpleName)
    }

    if (replacesDictation(message)) dictation.cancel()

    when (message) {
      is TranslatorMessage.PairMessage -> translation.handle(message)
      TranslatorMessage.ClearInput -> translation.clearInput()
      TranslatorMessage.ShareTranslatedImage -> translation.shareImage()
      is TranslatorMessage.SetDocumentPath ->
        documents.offer(message.path, message.displayName, message.sizeBytes, message.deleteAfterLoad)
      is TranslatorMessage.DictionaryLookup -> dictionary.lookup(message.str, message.language)
      TranslatorMessage.PopDictionary -> dictionary.pop()
      TranslatorMessage.ClearDictionaryStack -> dictionary.clear()
      is TranslatorMessage.ChangeLaunchMode -> {
        _currentLaunchMode.value = message.newLaunchMode
        _modalVisible.value = message.newLaunchMode == LaunchMode.Normal
        Log.d("ChangeLaunchMode", "Changed launch mode to: ${message.newLaunchMode}")
      }
    }
  }

  fun startDictation(
    spoken: SpokenLanguage,
    typed: String,
  ) {
    speech.stop()
    dictation.start(spoken, typed)
  }

  fun speak(
    text: String,
    language: Language,
    target: SpeechTarget,
  ) {
    // The microphone would transcribe the voice.
    dictation.finish()
    speech.speak(text, language, target)
  }

  // Whatever changes the input or the language being spoken would be overwritten by the next
  // words, which are appended to the text dictation started from.
  private fun replacesDictation(message: TranslatorMessage): Boolean =
    when (message) {
      is TranslatorMessage.TextInput,
      is TranslatorMessage.EditAsText,
      is TranslatorMessage.FromLang,
      is TranslatorMessage.ToLang,
      is TranslatorMessage.AddTab,
      is TranslatorMessage.RemoveTab,
      is TranslatorMessage.SetImageUri,
      is TranslatorMessage.SetDocumentPath,
      TranslatorMessage.SwapLanguages,
      TranslatorMessage.ClearInput,
      -> true
      else -> false
    }

  fun setSharedImageUri(uri: Uri) {
    _pendingSharedImage.trySend(uri)
  }

  data class SharedTextRequest(val text: String, val mode: LaunchMode?)
  private val _pendingSharedText = MutableStateFlow<SharedTextRequest?>(null)
  val pendingSharedText: StateFlow<SharedTextRequest?> = _pendingSharedText.asStateFlow()

  fun receiveSharedText(text: String, mode: LaunchMode? = null) {
    if (translation.needsShareConfirmation()) {
      _pendingSharedText.value = SharedTextRequest(text, mode)
      return
    }
    _pendingSharedText.value = null
    acceptSharedText(SharedTextRequest(text, mode))
  }

  fun resolveSharedText(accept: Boolean) {
    val request = _pendingSharedText.value ?: return
    _pendingSharedText.value = null
    if (accept) acceptSharedText(request)
  }

  private fun acceptSharedText(request: SharedTextRequest) {
    dictation.cancel()
    if (request.mode != null) {
      _currentLaunchMode.value = request.mode
      _modalVisible.value = true
    }
    translation.receiveSharedText(request.text)
  }

  fun deliverInitialShare(image: Uri?, document: Uri?) {
    if (initialShareDelivered) return
    initialShareDelivered = true
    image?.let(::setSharedImageUri)
    document?.let(documents::importShared)
  }

  fun startConversationDictation(side: ConversationSide) {
    if (dictation.state.value != DictationState.Idle) return
    val request = translation.beginConversationSpeech(side) ?: return
    val language = languageStateManager.languageByCode(request.fromCode) ?: return
    if (languageStateManager.languageState.value.availabilityFor(language)?.asrFiles != true) return
    speech.stop()
    dictation.start(SpokenLanguage.Known(language), typed = "", conversation = request)
  }

  fun toggleHistoryFavorite(id: String) {
    val store = historyStore ?: return
    viewModelScope.launch {
      try {
        store.toggleFavorite(id)
      } catch (e: IOException) {
        Log.w("TranslationHistory", "Could not update favorite")
      } catch (e: SerializationException) {
        Log.w("TranslationHistory", "Could not read translation history")
      }
    }
  }

  fun requestLanguageManager() {
    _languageManagerRequests.trySend(Unit)
  }

  fun setModalVisible(visible: Boolean) {
    _modalVisible.value = visible
  }

  override fun onCleared() {
    super.onCleared()
    dictation.cancel()
    speech.release()
    translation.release()
  }
}

class TranslatorViewModelFactory(
  private val appContext: Context,
  private val translationCoordinator: TranslationCoordinator,
  private val settingsManager: SettingsManager,
  private val filePathManager: FilePathManager,
  private val catalogRepository: CatalogRepository,
  private val languageMetadataManager: LanguageMetadataManager,
  private val initialText: String,
  private val initialLaunchMode: LaunchMode,
  private val historyStore: TranslationHistoryStore? = null,
) : ViewModelProvider.Factory {
  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: Class<T>): T =
    TranslatorViewModel(
      appContext = appContext,
      translationCoordinator = translationCoordinator,
      settingsManager = settingsManager,
      filePathManager = filePathManager,
      catalogRepository = catalogRepository,
      languageMetadataManager = languageMetadataManager,
      initialText = initialText,
      initialLaunchMode = initialLaunchMode,
      historyStore = historyStore,
    ) as T
}
