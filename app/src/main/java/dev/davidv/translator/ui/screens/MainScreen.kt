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

package dev.davidv.translator.ui.screens

import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import dev.davidv.translator.AppSettings
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.InputSplit
import dev.davidv.translator.LangAvailability
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityEntry
import dev.davidv.translator.HyModel
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.LanguageMetadata
import dev.davidv.translator.LaunchMode
import dev.davidv.translator.R
import dev.davidv.translator.ReadingOrder
import dev.davidv.translator.Script
import dev.davidv.translator.TranslatedText
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.localizedName
import dev.davidv.translator.nativeName
import dev.davidv.translator.singleScript
import dev.davidv.translator.ui.DictionaryState
import dev.davidv.translator.ui.ConversationSide
import dev.davidv.translator.ui.forInputSide
import dev.davidv.translator.ui.DictationState
import dev.davidv.translator.ui.SpeechState
import dev.davidv.translator.ui.SpeechTarget
import dev.davidv.translator.ui.TextIssue
import dev.davidv.translator.ui.TextIssueKind
import dev.davidv.translator.ui.components.ActionPillButton
import dev.davidv.translator.ui.components.AlternativesDrawer
import dev.davidv.translator.ui.components.AlternativesTarget
import dev.davidv.translator.ui.components.ClearInput
import dev.davidv.translator.ui.components.DetectedLanguageSection
import dev.davidv.translator.ui.components.DetectedRegions
import dev.davidv.translator.ui.components.DictionaryBottomSheet
import dev.davidv.translator.ui.components.ImageDisplaySection
import dev.davidv.translator.ui.components.ImageWordSelection
import dev.davidv.translator.ui.components.InputSection
import dev.davidv.translator.ui.components.InputSourceMenu
import dev.davidv.translator.ui.components.JapaneseOcrModeToggle
import dev.davidv.translator.ui.components.LanguageEvent
import dev.davidv.translator.ui.components.LanguageSelectionRow
import dev.davidv.translator.ui.components.OutputTapMode
import dev.davidv.translator.ui.components.ShareImage
import dev.davidv.translator.ui.components.SplitHandle
import dev.davidv.translator.ui.components.StyledTextFieldFocusController
import dev.davidv.translator.ui.components.TargetTabsHeader
import dev.davidv.translator.ui.components.TextIssueContent
import dev.davidv.translator.ui.components.ToolIconButton
import dev.davidv.translator.ui.components.TranslationField
import dev.davidv.translator.ui.components.VoiceInput
import dev.davidv.translator.ui.components.ZoomableImageViewer
import dev.davidv.translator.ui.components.rememberImageSourceActions
import dev.davidv.translator.ui.components.wordAt
import dev.davidv.translator.ui.components.wordRangeAt
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.LayoutDensity
import dev.davidv.translator.ui.theme.LocalAppSurfaces
import dev.davidv.translator.ui.theme.LocalLayoutDensity
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.flow.Flow
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainScreen(
  // Navigation
  onSettings: () -> Unit,
  onLiveCamera: () -> Unit,
  // Current state (read-only)
  input: String,
  inputTransliteration: String?,
  output: TranslatedText?,
  from: Language,
  inputLanguage: Language = from,
  to: Language,
  targetTabs: List<Language> = listOf(to),
  detectedLanguage: Language?,
  displayImage: Bitmap?,
  originalImage: Bitmap?,
  imageWordSelection: ImageWordSelection?,
  detectedRegions: DetectedRegions?,
  ocrReadingOrder: ReadingOrder?,
  isImageProcessing: Boolean,
  dictionary: DictionaryState,
  speech: SpeechState = SpeechState.Idle,
  // Action requests
  onMessage: (TranslatorMessage) -> Unit,
  onSteerPreview: suspend (String) -> String? = { null },
  onSentencePreview: suspend () -> TranslatedText? = { null },
  onApplySentence: (TranslatedText, TranslatedText) -> Unit = { _, _ -> },
  canSwapLanguages: Boolean = true,
  onStopAudio: () -> Unit = {},
  // System integration
  languageState: LanguageAvailabilityState,
  languageMetadata: Map<Language, LanguageMetadata>,
  downloads: Map<DownloadId, DownloadStatus>,
  onDownload: (DownloadRequest) -> Unit,
  onCancelDownload: (DownloadId) -> Unit,
  settings: AppSettings,
  availableSourceTtsVoices: List<uniffi.translator_core.InstalledTtsPack> = emptyList(),
  selectedSourceTtsVoiceName: String? = null,
  sourceTtsPlaybackSpeed: Float = 1.0f,
  availableTtsVoices: List<uniffi.translator_core.InstalledTtsPack> = emptyList(),
  selectedTtsVoiceName: String? = null,
  targetTtsPlaybackSpeed: Float = 1.0f,
  onTtsPlaybackSpeedChange: (Float) -> Unit = {},
  onInputSplitChange: (InputSplit) -> Unit = {},
  onSourceTtsPlaybackSpeedChange: (Float) -> Unit = {},
  onSourceTtsVoiceSelected: (String, String) -> Unit = { _, _ -> },
  onTtsVoiceSelected: (String, String) -> Unit = { _, _ -> },
  onSpeakInput: (String, Language) -> Unit = { _, _ -> },
  onSpeakOutput: (String, Language) -> Unit = { _, _ -> },
  voiceInput: VoiceInput = VoiceInput.NONE,
  launchMode: LaunchMode,
  pendingSharedImage: Flow<android.net.Uri>? = null,
  textIssue: TextIssue? = null,
  onRetryText: () -> Unit = {},
  home: ConversationHome? = null,
) {
  var showFullScreenImage by remember { mutableStateOf(false) }
  var alternativesTarget by remember(home?.side, to.code) { mutableStateOf<AlternativesTarget?>(null) }
  var outputTapMode by remember(home?.side, to.code) { mutableStateOf(OutputTapMode.None) }
  var inputDictMode by remember(home?.side, from.code) { mutableStateOf(false) }
  var previewSentence by remember(home?.side, from.code, to.code, output) { mutableStateOf(false) }
  val hasAnyAlternatives = output?.alternatives?.isNotEmpty() == true
  val hasSourceDictionary = languageState.availabilityFor(inputLanguage)?.dictionaryFiles == true
  val hasTargetDictionary = languageState.availabilityFor(to)?.dictionaryFiles == true
  val canInputDict = hasSourceDictionary && input.isNotBlank()
  // A mode whose toggle is no longer offered would strand as an invisible tap
  // handler, so drop it when its backing data goes away.
  LaunchedEffect(hasAnyAlternatives) {
    if (!hasAnyAlternatives && outputTapMode == OutputTapMode.Alternatives) {
      outputTapMode = OutputTapMode.None
      alternativesTarget = null
    }
  }
  LaunchedEffect(hasTargetDictionary, output == null) {
    if ((!hasTargetDictionary || output == null) && outputTapMode == OutputTapMode.Dictionary) {
      outputTapMode = OutputTapMode.None
    }
  }
  LaunchedEffect(canInputDict) {
    if (!canInputDict) inputDictMode = false
  }
  // Flip the main image between the translation and the original (resets on a new image).
  var showOriginal by remember(displayImage) { mutableStateOf(false) }
  val lowerFocus = remember { StyledTextFieldFocusController() }
  val upperFocus = remember { StyledTextFieldFocusController() }
  val inputFocusController = if (home?.side == ConversationSide.UPPER) upperFocus else lowerFocus
  var focusSide by remember { mutableStateOf<ConversationSide?>(null) }
  var flipped by rememberSaveable { mutableStateOf(false) }
  val baseFrom = home?.selection?.source ?: from
  val baseTo = home?.selection?.target ?: to
  val lowerVoiceLanguage = baseFrom
  val context = LocalContext.current
  val voice = home?.let { rememberConversationVoice(it.viewModel) }
  val showingHistory = home?.showingHistory == true

  LaunchedEffect(focusSide, home?.side) {
    if (focusSide != null && focusSide == home?.side && !showingHistory) {
      withFrameNanos { }
      inputFocusController.focus()
      focusSide = null
    }
  }
  val editOtherSide = home?.let { state ->
    {
      val side = if (state.side == ConversationSide.UPPER) ConversationSide.LOWER else ConversationSide.UPPER
      if (state.viewModel.translation.activateConversationSide(side)) {
        if (speech.target == SpeechTarget.INPUT || speech.target == SpeechTarget.OUTPUT) onStopAudio()
        focusSide = side
      } else {
        Toast.makeText(context, R.string.home_reverse_unavailable, Toast.LENGTH_SHORT).show()
      }
    }
  }
  val inputMessage = home?.let { state ->
    { message: TranslatorMessage ->
      when (message) {
        is TranslatorMessage.TextInput ->
          state.viewModel.translation.editConversationText(state.side, message.text, pasted = message.pasted)
        else -> onMessage(message)
      }
    }
  } ?: onMessage
  val sourceActions =
    rememberImageSourceActions(
      onMessage = { message ->
        if (message is TranslatorMessage.SetImageUri || message is TranslatorMessage.SetDocumentPath) home?.onHistoryChange?.invoke(false)
        onMessage(message)
      },
      from = from,
      to = to,
      pendingSharedImage = pendingSharedImage,
      onSharedImage = { home?.onHistoryChange?.invoke(false) },
    )
  val openCamera = {
    home?.onHistoryChange?.invoke(false)
    onLiveCamera()
  }
  val textPopup = launchMode != LaunchMode.Normal && displayImage == null
  val textFactor = if (textPopup) settings.fontFactor.coerceAtMost(1.25f) else settings.fontFactor
  val extraTopPadding = if (launchMode == LaunchMode.Normal || textPopup) 0.dp else 8.dp
  val showOnlyOutputInReadonlyModal =
    launchMode == LaunchMode.ReadonlyModal && settings.onlyShowOutputOnReadonlyModal
  val mainScreenDescription = stringResource(R.string.a11y_main_screen)
  val keyboardOpen = home != null && displayImage == null && WindowInsets.isImeVisible
  val layoutDensity = if (keyboardOpen || textPopup) LayoutDensity.Compact else AppLayout.density
  val dimens = layoutDensity.dimens
  val directionalMessage: (TranslatorMessage) -> Unit = { message ->
    onMessage(message.forInputSide(home?.side ?: ConversationSide.LOWER))
  }
  val pickerLanguages = remember(languageState, settings.downloadedLanguagesOnly) {
    languageState.forPicker(settings.downloadedLanguagesOnly)
  }
  val languageRow: @Composable () -> Unit = {
    Box(modifier = Modifier.testTag("export-section:Language selection")) {
      LanguageSelectionRow(
        from = if (displayImage != null) from else baseFrom,
        to = if (displayImage != null) to else baseTo,
        canSwap = canSwapLanguages,
        languageState = pickerLanguages,
        languageMetadata = languageMetadata,
        onMessage = if (displayImage != null) directionalMessage else onMessage,
        drawable =
          if (launchMode == LaunchMode.Normal) {
            Pair("Settings", R.drawable.settings)
          } else {
            Pair("Expand", R.drawable.open_in_full)
          },
        onSettings =
          when {
            home != null -> null
            launchMode == LaunchMode.Normal -> onSettings
            else -> ({ onMessage(TranslatorMessage.ChangeLaunchMode(LaunchMode.Normal)) })
          },
        bottomBar = home != null || textPopup,
      )
    }
  }
  val sourceMenu: @Composable () -> Unit = {
    InputSourceMenu(
      input = if (showingHistory) home?.lowerText ?: input else input,
      from = if (showingHistory) baseFrom else from,
      voiceInput = voiceInput,
      actions = sourceActions,
      onCameraClick = openCamera,
      screenTranslateEnabled = settings.experimentalScreenTranslate,
      includeVoice = false,
    )
  }

  // Leaving a still image must invalidate its in-flight translation just like the clear button.
  BackHandler(enabled = displayImage != null && !showFullScreenImage && launchMode == LaunchMode.Normal) {
    onMessage(TranslatorMessage.ClearInput)
  }

  // Handle back button when dictionary is open
  BackHandler(enabled = dictionary is DictionaryState.Open) {
    onMessage(TranslatorMessage.ClearDictionaryStack)
  }
  BackHandler(enabled = showingHistory && dictionary !is DictionaryState.Open) {
    home?.onHistoryChange?.invoke(false)
  }

  Scaffold(
    modifier = Modifier.semantics { contentDescription = mainScreenDescription },
    containerColor = LocalAppSurfaces.current.screen,
    floatingActionButton = {
      when (launchMode) {
        LaunchMode.Normal -> {
        }

        LaunchMode.ReadonlyModal -> {
        }

        is LaunchMode.ReadWriteModal -> {
          if (output != null) {
            FloatingActionButton(
              onClick = {
                launchMode.reply(output.translated)
              },
              shape = FloatingActionButtonDefaults.smallShape,
              modifier = Modifier.size(30.dp),
            ) {
              Icon(
                painterResource(id = R.drawable.check),
                contentDescription = stringResource(R.string.a11y_replace_text),
                modifier = Modifier.size(20.dp),
              )
            }
          }
        }
      }
    },
  ) { paddingValues ->
    Box(
      modifier =
        Modifier
          .fillMaxSize()
          .navigationBarsPadding()
          .then(if (home != null) Modifier.imePadding() else Modifier)
          .padding(top = paddingValues.calculateTopPadding() + extraTopPadding, bottom = dimens.screenBottomPadding),
    ) {
      Column(
        modifier =
          Modifier
            .fillMaxSize()
            .padding(horizontal = if (textPopup) 8.dp else AppLayout.dimens.screenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(dimens.sectionSpacing),
      ) {
        if (home != null) {
          ConversationTopBar(
            showingHistory, home.onHistoryChange, onSettings,
            flipped = flipped,
            onFlip = if (displayImage != null) null else {
              {
                if (!flipped) {
                  if (focusSide == ConversationSide.UPPER) focusSide = null
                  upperFocus.finishEditing()
                  if (home.side == ConversationSide.UPPER) {
                    inputDictMode = false
                  } else {
                    outputTapMode = OutputTapMode.None
                    alternativesTarget = null
                  }
                }
                flipped = !flipped
              }
            },
          )
        } else {
          CompositionLocalProvider(LocalLayoutDensity provides layoutDensity) { languageRow() }
        }

        if (showingHistory && home != null && voice != null) {
          ConversationHistory(home.viewModel, modifier = Modifier.weight(1f))
          if (textIssue != null) {
            Box(Modifier.fillMaxWidth().heightIn(max = 128.dp)) {
              TextIssueContent(
                textIssue, pickerLanguages, downloads, directionalMessage,
                onDownload, onCancelDownload, onRetryText,
              )
            }
          }
          HistoryComposer(home, voice, lowerVoiceLanguage, sourceMenu)
        } else {
          BoxWithConstraints(
            modifier =
              Modifier
                .fillMaxWidth()
                .weight(1f),
          ) {
            val parentHeight = maxHeight
            val parentHeightPx = with(LocalDensity.current) { parentHeight.toPx() }
            // Only ever read from measure/drag lambdas: reading it during composition
            // would recompose both cards (and the interop EditText) on every drag frame.
            // Only the full screen remembers the split: popups are a fraction of the screen
            // tall, so a proportion picked for one doesn't carry over to the other.
            val splitFraction =
              rememberSaveable {
                mutableFloatStateOf(
                  when (launchMode) {
                    LaunchMode.Normal -> settings.mainInputSplit.fraction
                    else -> InputSplit.DEFAULT.fraction
                  },
                )
              }

            Column(
              modifier = Modifier.fillMaxWidth(),
            ) {
              // The detected-language prompt is an input modifier, so it lives at
              // the bottom of the input card; in image mode (no input card) it
              // sits directly under the image instead. A popup's input card is too
              // short to share with it, so popups draw it outside their bounds
              // (TranslatorApp) and none is drawn here.
              val detectedLanguageSection: (@Composable () -> Unit)? =
                if (launchMode == LaunchMode.Normal) {
                  {
                    Box(modifier = Modifier.testTag("export-section:Detected language")) {
                      DetectedLanguageSection(
                        detectedLanguage = detectedLanguage,
                        from = from,
                        languageState = languageState,
                        onMessage = directionalMessage,
                        downloads = downloads,
                        onEvent = { event ->
                          when (event) {
                            is LanguageEvent.Download -> onDownload(DownloadRequest.Core(event.language))
                            is LanguageEvent.Cancel -> onCancelDownload(DownloadId.Core(event.language))
                            else -> Log.e("MainScreen", "Got unexpected event: $event")
                          }
                        },
                      )
                    }
                  }
                } else {
                  null
                }

              if (displayImage != null) {
                Box(modifier = Modifier.fillMaxWidth()) {
                  ImageDisplaySection(
                    displayImage = displayImage,
                    originalImage = originalImage,
                    showOriginal = showOriginal,
                    isProcessing = isImageProcessing,
                    detectedRegions = detectedRegions,
                    wordSelection = imageWordSelection,
                    maxHeight = parentHeight * 0.85f,
                    onDictionaryLookup = { word, language ->
                      onMessage(TranslatorMessage.DictionaryLookup(word, language))
                    },
                    onEditAsText = { text, language -> onMessage(TranslatorMessage.EditAsText(text, language)) },
                    modifier = Modifier.fillMaxWidth().testTag("export-section:Image"),
                  )
                  Row(
                    modifier =
                      Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    if (from.code == "ja") {
                      JapaneseOcrModeToggle(
                        readingOrder = ocrReadingOrder,
                        onMessage = onMessage,
                      )
                    }
                    if (originalImage != null) {
                      ActionPillButton(
                        iconRes = R.drawable.flip,
                        contentDescription =
                          if (showOriginal) {
                            stringResource(
                              R.string.a11y_show_translated_image,
                            )
                          } else {
                            stringResource(R.string.a11y_show_original_image)
                          },
                        showBackdrop = true,
                        onClick = { showOriginal = !showOriginal },
                      )
                    }
                    ShareImage(onMessage)
                    ClearInput(
                      onMessage = onMessage,
                      showBackdrop = true,
                    )
                  }
                }
                if (textIssue != null) {
                  TextIssueContent(
                    textIssue, pickerLanguages, downloads, directionalMessage,
                    onDownload, onCancelDownload, onRetryText,
                  )
                }
                detectedLanguageSection?.invoke()
              }

              val compact = layoutDensity == LayoutDensity.Compact || parentHeight < 285.dp
              val panelHeader: @Composable (Boolean, Boolean, Language) -> Unit = { upper, translated, language ->
                if (!(upper && flipped) && settings.multiTargetEnabled && (if (home != null) upper else translated)) {
                  TargetTabsHeader(
                    tabs = targetTabs,
                    active = baseTo,
                    candidates = remember(pickerLanguages, targetTabs) {
                      pickerLanguages.allLanguages().filter { language ->
                        language !in targetTabs &&
                          (language.isEnglish || languageState.availabilityFor(language)?.hasFromEnglish == true)
                      }
                    },
                    showAdd = true,
                    onSwitch = { onMessage(TranslatorMessage.ToLang(it)) },
                    onAdd = { onMessage(TranslatorMessage.AddTab(it)) },
                    onRemove = { onMessage(TranslatorMessage.RemoveTab(it)) },
                  )
                } else {
                  Text(
                    stringResource(
                      if (translated) R.string.home_translated else R.string.home_original,
                      remember(language) { language.nativeName() },
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
              val prompt: (Boolean) -> String? = { upper ->
                val side = if (upper) ConversationSide.UPPER else ConversationSide.LOWER
                if (voice != null && voice.activeSide == side && voice.state == DictationState.Listening) {
                  speechPrompt(if (upper) baseTo.code else baseFrom.code)
                } else null
              }
              val cardFooter: @Composable (Boolean) -> Unit = { upper ->
                if (home != null && voice != null) {
                  val side = if (upper) ConversationSide.UPPER else ConversationSide.LOWER
                  val language = if (upper) baseTo else lowerVoiceLanguage
                  val sources = home.side == side && !(upper && flipped)
                  // Keep the same gesture handler when the keyboard changes the layout.
                  val leading: @Composable () -> Unit = {
                    Row {
                      ActionPillButton(R.drawable.camera, stringResource(R.string.a11y_source_camera), onClick = openCamera)
                      ActionPillButton(R.drawable.gallery, stringResource(R.string.a11y_source_photos), onClick = sourceActions.pickPhotos)
                    }
                  }
                  val trailing: @Composable () -> Unit = {
                    Row {
                      ActionPillButton(R.drawable.draft, stringResource(R.string.a11y_source_document), onClick = sourceActions.pickDocs)
                      if (settings.experimentalScreenTranslate) {
                        ActionPillButton(
                          R.drawable.videocam,
                          stringResource(R.string.a11y_translate_screen_live),
                          onClick = sourceActions.startScreen,
                        )
                      }
                    }
                  }
                  ConversationMicRow(
                    side, language, voice,
                    enabled = !upper || home.canReverse,
                    compact = compact,
                    leadingSources = if (sources && !compact) leading else null,
                    sourceMenu = when {
                      !sources -> null
                      compact -> sourceMenu
                      else -> trailing
                    },
                  )
                }
              }
              val inputPanel: @Composable (Modifier, Boolean) -> Unit = { paneModifier, upper ->
                val isOtherAudioActive = speech.target.let { it != null && it != SpeechTarget.INPUT }
                val canSpeakInput =
                  input.isNotBlank() && languageState.availabilityFor(inputLanguage)?.ttsFiles == true && (!isOtherAudioActive || home != null)
                InputSection(
                  input = input,
                  inputTransliteration = inputTransliteration,
                  from = if (upper) from else inputLanguage,
                  onMessage = inputMessage,
                  focusController = inputFocusController,
                  flippedHint = if (upper && flipped) holdMicHint(baseTo.code) else null,
                  fontFactor = textFactor,
                  showTransliteration = settings.showTransliterationOnInput,
                  canInputDict = canInputDict,
                  inputDictMode = inputDictMode,
                  onToggleInputDict = { inputDictMode = !inputDictMode },
                  canSpeakInput = canSpeakInput,
                  isInputAudioPlaying = speech == SpeechState.Playing(SpeechTarget.INPUT),
                  isInputAudioLoading = speech == SpeechState.Loading(SpeechTarget.INPUT),
                  sourceTtsPlaybackSpeed = sourceTtsPlaybackSpeed,
                  selectedSourceTtsVoiceName = selectedSourceTtsVoiceName,
                  availableSourceTtsVoices = availableSourceTtsVoices,
                  onSourceTtsPlaybackSpeedChange = onSourceTtsPlaybackSpeedChange,
                  onSourceTtsVoiceSelected = onSourceTtsVoiceSelected,
                  onSpeakInput = onSpeakInput,
                  onStopAudio = onStopAudio,
                  showSourceRow = launchMode == LaunchMode.Normal && home == null,
                  voiceInput = voiceInput,
                  sourceActions = sourceActions,
                  onCameraClick = openCamera,
                  screenTranslateEnabled = settings.experimentalScreenTranslate,
                  detectedSection = when {
                    upper -> null
                    flipped && textIssue != null &&
                      textIssue.kind != TextIssueKind.Translating && textIssue.kind != TextIssueKind.Detecting -> {
                      {
                        Box(Modifier.heightIn(max = 64.dp)) {
                          TextIssueContent(
                            textIssue, pickerLanguages, downloads, directionalMessage,
                            onDownload, onCancelDownload, onRetryText,
                          )
                        }
                      }
                    }
                    else -> detectedLanguageSection
                  },
                  modifier = paneModifier.testTag("export-section:Input"),
                  header = if (home != null) { { panelHeader(upper, false, inputLanguage) } } else null,
                  listeningPrompt = prompt(upper),
                  footer = if (home != null && (!keyboardOpen || parentHeight >= 210.dp)) { { cardFooter(upper) } } else null,
                  onDraftChange = home?.let { state ->
                    { text, composing -> state.viewModel.translation.editConversationText(state.side, text, composing) }
                  },
                )
              }
              val outputPanel: @Composable (Modifier, Boolean) -> Unit = { paneModifier, upper ->
                TranslationField(
                  text = output,
                  emptyContent =
                    if (textIssue != null) {
                      {
                        TextIssueContent(
                          textIssue, pickerLanguages, downloads, directionalMessage,
                          onDownload, onCancelDownload, onRetryText,
                        )
                      }
                    } else null,
                  modifier = paneModifier.testTag("export-section:Output"),
                  label = to.localizedName(),
                  header = if (home != null || settings.multiTargetEnabled) { { panelHeader(upper, true, to) } } else null,
                  listeningPrompt = prompt(upper),
                  footer = if (home != null && (!keyboardOpen || parentHeight >= 320.dp || (upper && flipped))) { { cardFooter(upper) } } else null,
                  extraTools = if (home == null) null else {
                    {
                      ToolIconButton(
                        iconRes = R.drawable.cancel,
                        contentDescription = stringResource(R.string.a11y_clear_input),
                        onClick = { onMessage(TranslatorMessage.ClearInput) },
                      )
                    }
                  },
                  flippedHint = if (upper && flipped) holdMicHint(baseTo.code) else null,
                  onTapToEdit = if (upper && flipped) null else editOtherSide,
                  textStyle =
                    MaterialTheme.typography.bodyLarge.copy(
                      fontSize = (MaterialTheme.typography.bodyLarge.fontSize * textFactor),
                      lineHeight = (MaterialTheme.typography.bodyLarge.lineHeight * textFactor),
                    ),
                  onDictionaryLookup = {
                    onMessage(TranslatorMessage.DictionaryLookup(it, to))
                  },
                  onAlternatives =
                    if (output?.alternatives?.isNotEmpty() == true) {
                      { start, end ->
                        val wa =
                          output?.alternatives?.firstOrNull {
                            start < it.tgtEnd.toInt() && end > it.tgtBegin.toInt()
                          }
                        alternativesTarget =
                          wa?.let { AlternativesTarget(it.tgtBegin.toInt(), it.tgtEnd.toInt(), it.options) }
                      }
                    } else {
                      null
                    },
                  hasAlternatives =
                    if (output?.alternatives?.isNotEmpty() == true) {
                      { start, end ->
                        output?.alternatives?.any {
                          start < it.tgtEnd.toInt() && end > it.tgtBegin.toInt()
                        } == true
                      }
                    } else {
                      null
                    },
                  highlightRange =
                    alternativesTarget?.let { it.wordBegin until it.wordEnd },
                  tapMode = outputTapMode,
                  onToggleAlternativesMode = if (languageState.activeModel == HyModel.Vox) null else ({
                    if (hasAnyAlternatives) {
                      outputTapMode = if (outputTapMode == OutputTapMode.Alternatives) OutputTapMode.None else OutputTapMode.Alternatives
                    } else {
                      outputTapMode = OutputTapMode.None
                      previewSentence = true
                    }
                    alternativesTarget = null
                  }),
                  onToggleDictionaryMode = {
                    outputTapMode =
                      if (outputTapMode == OutputTapMode.Dictionary) {
                        OutputTapMode.None
                      } else {
                        OutputTapMode.Dictionary
                      }
                    alternativesTarget = null
                  },
                  dictionaryAvailable = hasTargetDictionary,
                  onDictionaryUnavailable = {
                    Toast
                      .makeText(context, context.getString(R.string.feature_unavailable_dictionary), Toast.LENGTH_SHORT)
                      .show()
                  },
                  speakerAvailable = languageState.availabilityFor(to)?.ttsFiles == true,
                  onSpeakerUnavailable = {
                    Toast
                      .makeText(context, context.getString(R.string.feature_unavailable_tts), Toast.LENGTH_SHORT)
                      .show()
                  },
                  onWordTap = { offset ->
                    when (outputTapMode) {
                      OutputTapMode.Alternatives -> {
                        val text = output?.translated
                        val wa =
                          output?.alternatives?.firstOrNull {
                            offset >= it.tgtBegin.toInt() && offset < it.tgtEnd.toInt()
                          }
                        alternativesTarget =
                          when {
                            wa != null ->
                              AlternativesTarget(wa.tgtBegin.toInt(), wa.tgtEnd.toInt(), wa.options)

                            text != null ->
                              wordRangeAt(text, offset)?.let {
                                AlternativesTarget(it.first, it.last + 1, emptyList())
                              }

                            else -> null
                          }
                      }

                      OutputTapMode.Dictionary -> {
                        val word = output?.translated?.let { wordAt(it, offset) }
                        if (!word.isNullOrBlank()) {
                          onMessage(TranslatorMessage.DictionaryLookup(word, to))
                        }
                      }

                      OutputTapMode.None -> {}
                    }
                  },
                  isAudioPlaying = speech == SpeechState.Playing(SpeechTarget.OUTPUT),
                  isAudioLoading = speech == SpeechState.Loading(SpeechTarget.OUTPUT),
                  speechPlaybackSpeed = targetTtsPlaybackSpeed,
                  selectedVoiceName = selectedTtsVoiceName,
                  availableVoices = availableTtsVoices,
                  onSpeak = {
                    if (speech.target == SpeechTarget.OUTPUT) {
                      onStopAudio()
                    } else {
                      output?.translated?.takeIf { it.isNotBlank() }?.let { translatedText ->
                        onSpeakOutput(translatedText, to)
                      }
                    }
                  },
                  onSpeechPlaybackSpeedChange = onTtsPlaybackSpeedChange,
                  onVoiceSelected = onTtsVoiceSelected,
                )
              }

              if (textPopup) {
                // Reserve readable bodies for both panes even with a tall IME in landscape.
                CompositionLocalProvider(LocalLayoutDensity provides LayoutDensity.Compact) {
                  val minimum = if (showOnlyOutputInReadonlyModal) 104.dp else 216.dp
                  Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                      .height(maxOf(parentHeight, minimum)),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                  ) {
                    if (!showOnlyOutputInReadonlyModal) inputPanel(Modifier.fillMaxWidth().weight(1f), false)
                    outputPanel(Modifier.fillMaxWidth().weight(1f), false)
                  }
                }
              } else if (home != null && displayImage == null) {
                val upperModifier =
                  Modifier.fillMaxWidth()
                    .layout { measurable, constraints ->
                      val upperFraction =
                        when {
                          !keyboardOpen && parentHeight >= 235.dp -> 1f - splitFraction.floatValue
                          home.side == ConversationSide.UPPER -> 0.61f
                          flipped && keyboardOpen -> 0.45f
                          else -> 0.39f
                        }
                      val height = (constraints.maxHeight * upperFraction).roundToInt()
                      val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                      layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    }.graphicsLayer { rotationZ = if (flipped) 180f else 0f }
                val lowerModifier = Modifier.fillMaxWidth().weight(1f)
                val panel: @Composable (Modifier, Boolean) -> Unit = { modifier, upper ->
                  CompositionLocalProvider(
                    dev.davidv.translator.ui.theme.LocalCardHorizontalDimens provides AppLayout.dimens,
                    LocalLayoutDensity provides layoutDensity,
                  ) {
                    if (upper == (home.side == ConversationSide.UPPER)) inputPanel(modifier, upper) else outputPanel(modifier, upper)
                  }
                }
                panel(upperModifier, true)
                if (compact || parentHeightPx <= 0f) {
                  Spacer(modifier = Modifier.height(dimens.sectionSpacing))
                } else {
                  SplitHandle(
                    onDrag = { delta -> splitFraction.floatValue = InputSplit(splitFraction.floatValue).dragged(-delta / parentHeightPx).fraction },
                    onDragStopped = { onInputSplitChange(InputSplit(splitFraction.floatValue)) },
                  )
                }
                panel(lowerModifier, false)
              } else {
                if (!showOnlyOutputInReadonlyModal && displayImage == null) {
                  inputPanel(
                    Modifier.fillMaxWidth().layout { measurable, constraints ->
                      val height = (constraints.maxHeight * splitFraction.floatValue).roundToInt()
                      val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                      layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                    false,
                  )
                  if (layoutDensity == LayoutDensity.Regular && parentHeightPx > 0f) {
                    SplitHandle(
                      onDrag = { delta -> splitFraction.floatValue = InputSplit(splitFraction.floatValue).dragged(delta / parentHeightPx).fraction },
                      onDragStopped = {
                        if (launchMode == LaunchMode.Normal) onInputSplitChange(InputSplit(splitFraction.floatValue))
                      },
                    )
                  } else {
                    Spacer(modifier = Modifier.height(dimens.sectionSpacing))
                  }
                }
                if (showOnlyOutputInReadonlyModal || displayImage == null) {
                  val modifier = if (displayImage == null) Modifier.weight(1f) else Modifier.height(parentHeight * 0.5f)
                  outputPanel(modifier.fillMaxWidth(), false)
                }
              }
            }
          }
        }
        if (home != null && !keyboardOpen) languageRow()
      }
    }
  }

  // Full screen image viewer
  if (showFullScreenImage && displayImage != null && originalImage != null) {
    ZoomableImageViewer(
      bitmap = displayImage,
      originalBitmap = originalImage,
      wordSelection = imageWordSelection,
      onDismiss = { showFullScreenImage = false },
      onShare = {
        onMessage(TranslatorMessage.ShareTranslatedImage)
      },
      onDictionaryLookup = { word, language ->
        onMessage(TranslatorMessage.DictionaryLookup(word, language))
      },
      onEditAsText = { text, language ->
        showFullScreenImage = false
        onMessage(TranslatorMessage.EditAsText(text, language))
      },
    )
  }

  if (previewSentence && output != null) {
    SentenceAlternative(
      original = output,
      load = onSentencePreview,
      onApply = { onApplySentence(output, it); previewSentence = false },
      onDismiss = { previewSentence = false },
    )
  }

  alternativesTarget?.let { target ->
    AlternativesDrawer(
      target = target,
      fullText = output?.translated.orEmpty(),
      steerPreview = onSteerPreview,
      onCommit = { prefix ->
        onMessage(TranslatorMessage.Steer(prefix))
        alternativesTarget = null
      },
      onDismiss = { alternativesTarget = null },
    )
  }

  if (dictionary is DictionaryState.Open) {
    DictionaryBottomSheet(
      dictionaryWord = dictionary.word,
      dictionaryStack = dictionary.stack,
      dictionaryLookupLanguage = dictionary.language,
      onDismiss = {
        onMessage(TranslatorMessage.ClearDictionaryStack)
      },
      onDictionaryLookup = { word ->
        onMessage(TranslatorMessage.DictionaryLookup(word, dictionary.language))
      },
      onBackPressed = {
        onMessage(TranslatorMessage.PopDictionary)
      },
    )
  }
}

@Composable
fun WideDialogTheme(content: @Composable () -> Unit) {
  TranslatorTheme {
    Box(
      modifier =
        Modifier
          .fillMaxSize()
          .background(Color.Transparent),
      contentAlignment = Alignment.Center,
    ) {
      Surface(
        modifier =
          Modifier
            .fillMaxWidth(0.9f)
            .height((LocalConfiguration.current.screenHeightDp * 0.5f).dp)
            .clip(RoundedCornerShape(16.dp)),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
      ) {
        content()
      }
    }
  }
}

private fun previewLanguage(
  code: String,
  name: String,
) = Language(
  code = code,
  displayName = name,
  shortDisplayName = name,
  script = Script.LATIN,
  writingSystem = singleScript(Script.LATIN),
  dictionaryCode = code,
)

private fun previewLanguageState(vararg languages: Pair<Language, LangAvailability>) =
  LanguageAvailabilityState(
    hasLanguages = true,
    availableLanguages = languages.map { (language, availability) -> LanguageAvailabilityEntry(language, availability) },
  )

@Preview(
  showBackground = true,
  uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun PopupMode() {
  WideDialogTheme {
    MainScreen(
      onSettings = { },
      onLiveCamera = { },
      input = "Example input",
      output = TranslatedText("Example output", null),
      from = previewLanguage("az", "Azerbaijani"),
      to = previewLanguage("es", "Spanish"),
      detectedLanguage = previewLanguage("fr", "French"),
      displayImage = null,
      originalImage = null,
      imageWordSelection = null,
      detectedRegions = null,
      ocrReadingOrder = ReadingOrder.LEFT_TO_RIGHT,
      isImageProcessing = false,
      launchMode = LaunchMode.ReadWriteModal {},
      onMessage = {},
      languageState =
        previewLanguageState(
          previewLanguage("en", "English") to LangAvailability(true, true, true, true),
          previewLanguage("es", "Spanish") to LangAvailability(true, true, true, true),
          previewLanguage("fr", "French") to LangAvailability(true, true, true, true),
        ),
      languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
      downloads = emptyMap(),
      onDownload = {},
      onCancelDownload = {},
      settings = AppSettings(),
      dictionary = DictionaryState.Closed,
      inputTransliteration = null,
    )
  }
}

@Preview(
  showBackground = true,
  uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun MainScreenPreview() {
  TranslatorTheme {
    MainScreen(
      onSettings = { },
      onLiveCamera = { },
      input = "Example input",
      output = TranslatedText("Example output", null),
      from = previewLanguage("en", "English"),
      to = previewLanguage("es", "Spanish"),
      detectedLanguage = previewLanguage("fr", "French"),
      displayImage = null,
      originalImage = null,
      imageWordSelection = null,
      detectedRegions = null,
      ocrReadingOrder = ReadingOrder.LEFT_TO_RIGHT,
      isImageProcessing = false,
      launchMode = LaunchMode.Normal,
      onMessage = {},
      languageState =
        previewLanguageState(
          previewLanguage("en", "English") to LangAvailability(true, true, true, true),
          previewLanguage("es", "Spanish") to LangAvailability(true, true, true, true),
          previewLanguage("fr", "French") to LangAvailability(true, true, true, true),
        ),
      languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
      downloads = emptyMap(),
      onDownload = {},
      onCancelDownload = {},
      settings = AppSettings(),
      dictionary = DictionaryState.Closed,
      inputTransliteration = null,
    )
  }
}

@Preview(
  showBackground = true,
  widthDp = 240,
  heightDp = 296,
)
@Composable
fun MainScreenCompactPreview() {
  TranslatorTheme {
    MainScreen(
      onSettings = { },
      onLiveCamera = { },
      input = "bonjour le monde comment ça va",
      output = TranslatedText("hello world how are you", null),
      from = previewLanguage("fr", "French"),
      to = previewLanguage("en", "English"),
      detectedLanguage = null,
      displayImage = null,
      originalImage = null,
      imageWordSelection = null,
      detectedRegions = null,
      ocrReadingOrder = ReadingOrder.LEFT_TO_RIGHT,
      isImageProcessing = false,
      launchMode = LaunchMode.Normal,
      onMessage = {},
      languageState =
        previewLanguageState(
          previewLanguage("en", "English") to LangAvailability(true, true, true, true),
          previewLanguage("fr", "French") to LangAvailability(true, true, true, true),
        ),
      languageMetadata = emptyMap(),
      downloads = emptyMap(),
      onDownload = {},
      onCancelDownload = {},
      settings = AppSettings(),
      dictionary = DictionaryState.Closed,
      inputTransliteration = null,
    )
  }
}

@Preview(
  showBackground = true,
  uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun PreviewTranslitText() {
  TranslatorTheme {
    MainScreen(
      onSettings = { },
      onLiveCamera = { },
      input = "東京",
      output =
        TranslatedText(
          "Tokyo",
          null,
        ),
      from = previewLanguage("ja", "Japanese"),
      to = previewLanguage("en", "English"),
      detectedLanguage = null,
      displayImage = null,
      originalImage = null,
      imageWordSelection = null,
      detectedRegions = null,
      ocrReadingOrder = ReadingOrder.LEFT_TO_RIGHT,
      isImageProcessing = false,
      launchMode = LaunchMode.Normal,
      onMessage = {},
      languageState =
        previewLanguageState(
          previewLanguage("en", "English") to LangAvailability(true, true, true, true),
          previewLanguage("es", "Spanish") to LangAvailability(true, true, true, true),
          previewLanguage("fr", "French") to LangAvailability(true, true, true, true),
        ),
      downloads = emptyMap(),
      onDownload = {},
      onCancelDownload = {},
      settings = AppSettings(showTransliterationOnInput = true),
      languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
      dictionary = DictionaryState.Closed,
      inputTransliteration = "tōkyō",
    )
  }
}

@Preview(
  showBackground = true,
  uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun PreviewVeryLongText() {
  val vlong = "very long text. ".repeat(100)
  TranslatorTheme {
    MainScreen(
      onSettings = { },
      onLiveCamera = { },
      input = vlong,
      output =
        TranslatedText(
          vlong,
          null,
        ),
      from = previewLanguage("en", "English"),
      to = previewLanguage("en", "English"),
      detectedLanguage = null,
      displayImage = null,
      originalImage = null,
      imageWordSelection = null,
      detectedRegions = null,
      ocrReadingOrder = ReadingOrder.LEFT_TO_RIGHT,
      isImageProcessing = false,
      launchMode = LaunchMode.Normal,
      onMessage = {},
      languageState =
        previewLanguageState(
          previewLanguage("en", "English") to LangAvailability(true, true, true, true),
          previewLanguage("es", "Spanish") to LangAvailability(true, true, true, true),
          previewLanguage("fr", "French") to LangAvailability(true, true, true, true),
        ),
      downloads = emptyMap(),
      onDownload = {},
      onCancelDownload = {},
      settings = AppSettings(showTransliterationOnInput = true),
      languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
      dictionary = DictionaryState.Closed,
      inputTransliteration = "translit",
    )
  }
}

@Preview(
  showBackground = true,
  uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun PreviewVeryLongTextImage() {
  val vlong = "very long text. ".repeat(100)
  val context = LocalContext.current
  val drawable = ContextCompat.getDrawable(context, R.drawable.example)
  val bitmap = drawable?.toBitmap()

  TranslatorTheme {
    MainScreen(
      onSettings = { },
      onLiveCamera = { },
      input = vlong,
      output =
        TranslatedText(
          vlong,
          null,
        ),
      from = previewLanguage("en", "English"),
      to = previewLanguage("en", "English"),
      detectedLanguage = null,
      displayImage = bitmap,
      originalImage = bitmap,
      imageWordSelection = null,
      detectedRegions = null,
      ocrReadingOrder = ReadingOrder.LEFT_TO_RIGHT,
      isImageProcessing = false,
      launchMode = LaunchMode.Normal,
      onMessage = {},
      languageState =
        previewLanguageState(
          previewLanguage("en", "English") to LangAvailability(true, true, true, true),
          previewLanguage("es", "Spanish") to LangAvailability(true, true, true, true),
          previewLanguage("fr", "French") to LangAvailability(true, true, true, true),
        ),
      downloads = emptyMap(),
      onDownload = {},
      onCancelDownload = {},
      settings = AppSettings(),
      languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
      dictionary = DictionaryState.Closed,
      inputTransliteration = null,
    )
  }
}
