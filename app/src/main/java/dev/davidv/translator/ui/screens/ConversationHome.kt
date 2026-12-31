package dev.davidv.translator.ui.screens

import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.MainSelection
import dev.davidv.translator.R
import dev.davidv.translator.TranslationHistoryEntry
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.ConversationDraft
import dev.davidv.translator.ui.ConversationSide
import dev.davidv.translator.ui.SpeechTarget
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.components.AppCard
import dev.davidv.translator.ui.components.ClearInput
import dev.davidv.translator.ui.components.StyledTextField
import dev.davidv.translator.ui.DictationState
import dev.davidv.translator.ui.components.KeepScreenOn
import dev.davidv.translator.ui.components.StopListeningWhenGone
import dev.davidv.translator.ui.components.holdToTalk
import dev.davidv.translator.ui.components.rememberMicrophoneAccess
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.LayoutDensity
import java.util.Locale
import kotlinx.coroutines.delay

class ConversationHome(
  val viewModel: TranslatorViewModel,
  val selection: MainSelection.Ready,
  val side: ConversationSide,
  val lowerText: String,
  val showingHistory: Boolean,
  val canReverse: Boolean,
  val onHistoryChange: (Boolean) -> Unit,
)

@Composable
internal fun ConversationTopBar(
  showingHistory: Boolean,
  onHistoryChange: (Boolean) -> Unit,
  onSettings: () -> Unit,
  showTitle: Boolean = true,
  showPageSwitch: Boolean = true,
  flipped: Boolean = false,
  onFlip: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  var expanded by remember { mutableStateOf(false) }
  Row(
    modifier = modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (showTitle) {
      Text(
        text = stringResource(if (showingHistory) R.string.home_history else R.string.home_translation),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.weight(1f),
      )
    } else {
      Spacer(modifier = Modifier.weight(1f))
    }
    if (!showingHistory && onFlip != null) {
      IconButton(onClick = onFlip) {
        Icon(
          painterResource(R.drawable.rotate_right),
          contentDescription = stringResource(if (flipped) R.string.home_reset_card else R.string.home_flip_card),
          tint = if (flipped) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
      }
    }
    if (showPageSwitch) {
      Box {
        IconButton(onClick = { expanded = true }) {
          Icon(painterResource(R.drawable.list), contentDescription = stringResource(R.string.home_switch_page))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
          for (history in listOf(false, true)) {
            DropdownMenuItem(
              text = { Text(stringResource(if (history) R.string.home_history else R.string.home_translation)) },
              trailingIcon = {
                if (showingHistory == history) Icon(painterResource(R.drawable.check), contentDescription = null)
              },
              onClick = {
                expanded = false
                onHistoryChange(history)
              },
            )
          }
        }
      }
    }
    IconButton(onClick = onSettings) {
      Icon(painterResource(R.drawable.settings), contentDescription = stringResource(R.string.home_settings))
    }
  }
}

internal class ConversationVoice(
  val state: DictationState,
  val activeSide: ConversationSide?,
  val finish: (ConversationSide) -> Unit,
  val start: (ConversationSide) -> Unit,
)

@Composable
internal fun rememberConversationVoice(viewModel: TranslatorViewModel): ConversationVoice {
  val context = LocalContext.current
  val controller = viewModel.dictation
  val activeSide by controller.conversationSide.collectAsState()
  val state by controller.state.collectAsState()
  val hasAccess = rememberMicrophoneAccess()
  var pendingDraft by remember { mutableStateOf<Pair<ConversationSide, ConversationDraft>?>(null) }
  var approvedDraft by remember { mutableStateOf<Pair<ConversationSide, ConversationDraft>?>(null) }
  var missingLanguage by rememberSaveable { mutableStateOf<String?>(null) }
  StopListeningWhenGone(controller::finish)
  if (activeSide != null) KeepScreenOn(true)
  missingLanguage?.let { name ->
    AlertDialog(
      onDismissRequest = { missingLanguage = null },
      title = { Text(stringResource(R.string.feature_asr)) },
      text = { Text(stringResource(R.string.dictation_language_not_installed, name)) },
      confirmButton = {
        TextButton(onClick = {
          missingLanguage = null
          viewModel.requestLanguageManager()
        }) { Text(stringResource(R.string.settings_languages)) }
      },
      dismissButton = {
        TextButton(onClick = { missingLanguage = null }) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
  pendingDraft?.let { draft ->
    AlertDialog(
      onDismissRequest = { pendingDraft = null },
      title = { Text(stringResource(R.string.home_replace_draft)) },
      text = { Text(stringResource(R.string.voice_replace_unsaved)) },
      confirmButton = {
        TextButton(onClick = {
          pendingDraft = null
          approvedDraft = draft
          Toast.makeText(context, R.string.dictation_hold_again, Toast.LENGTH_SHORT).show()
        }) { Text(stringResource(R.string.home_replace_draft_confirm)) }
      },
      dismissButton = {
        TextButton(onClick = { pendingDraft = null }) { Text(stringResource(android.R.string.cancel)) }
      },
    )
  }
  val finish: (ConversationSide) -> Unit = { side ->
    if (controller.conversationSide.value == side) controller.finish()
  }
  return ConversationVoice(state, activeSide, finish) { side ->
    val pair = viewModel.translation.selection.value as? MainSelection.Ready
    if (pair != null && controller.state.value == DictationState.Idle) {
      val language = if (side == ConversationSide.UPPER) pair.target else pair.source
      val manager = viewModel.languageStateManager
      when {
        manager.languageState.value.availabilityFor(language)?.asrFiles == true -> {
          if (hasAccess()) {
            val draft = viewModel.translation.unsavedDraft(side)?.let { side to it }
            if (draft != null && draft != approvedDraft) {
              pendingDraft = draft
            } else {
              approvedDraft = null
              viewModel.startConversationDictation(side)
            }
          }
        }
        manager.catalog.value.hasSpeechModel(language.code) -> missingLanguage = language.localizedName()
        else -> Toast.makeText(context, context.getString(R.string.dictation_unsupported, language.localizedName()), Toast.LENGTH_LONG).show()
      }
    }
  }
}

@Composable
internal fun ConversationMicRow(
  side: ConversationSide,
  language: Language,
  voice: ConversationVoice,
  enabled: Boolean = true,
  compact: Boolean = false,
  leadingSources: (@Composable () -> Unit)? = null,
  sourceMenu: (@Composable () -> Unit)? = null,
) {
  val active = voice.activeSide == side
  val available = voice.state != DictationState.Finishing && (active || (enabled && voice.activeSide == null))
  val start = { voice.start(side) }
  val finish = { voice.finish(side) }
  val colors = MaterialTheme.colorScheme
  Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    if (leadingSources != null) Box(Modifier.align(Alignment.CenterStart)) { leadingSources() }
    if (sourceMenu != null) Box(Modifier.align(Alignment.CenterEnd)) { sourceMenu() }
    Surface(
      onClick = if (active) finish else start,
      enabled = available,
      modifier = Modifier.size(if (compact || AppLayout.density == LayoutDensity.Compact) 44.dp else 52.dp)
        .holdToTalk(available, start, finish),
      shape = CircleShape,
      color = when {
        active -> colors.primary
        available -> colors.primaryContainer
        else -> colors.surfaceVariant
      },
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          painterResource(R.drawable.mic),
          contentDescription = if (active) stringResource(R.string.a11y_voice_input_stop)
            else stringResource(R.string.home_voice_in_language, language.localizedName()),
          modifier = Modifier.size(24.dp),
        )
      }
    }
  }
}

@Composable
internal fun ConversationHistory(
  viewModel: TranslatorViewModel,
  modifier: Modifier = Modifier,
) {
  val entries by viewModel.historyEntries.collectAsState()
  val catalog by viewModel.languageStateManager.catalog.collectAsState()
  val currentSpeech by viewModel.speech.speech.collectAsState()
  var favoritesOnly by rememberSaveable { mutableStateOf(false) }
  val listState = rememberLazyListState()
  val locale = Locale.getDefault()
  val languages = remember(catalog, locale) { HistoryLanguages(catalog, locale) }
  val newest = entries.firstOrNull()
  var lastSeen by remember { mutableStateOf(newest?.let { it.id to it.updatedAt }) }
  LaunchedEffect(newest?.id, newest?.updatedAt) {
    val latest = newest?.let { it.id to it.updatedAt }
    // Don't cancel a drag or fling when a pending translation is saved.
    if (latest != null && lastSeen != latest && !listState.isScrollInProgress) {
      favoritesOnly = false
      listState.scrollToItem(0)
    }
    lastSeen = latest
  }
  val shown = remember(entries, favoritesOnly) {
    if (favoritesOnly) entries.filter { it.favorite } else entries
  }
  Column(modifier = modifier) {
    FilterChip(
      selected = favoritesOnly,
      onClick = { favoritesOnly = !favoritesOnly },
      label = { Text(stringResource(R.string.home_history_favorites)) },
      modifier = Modifier.align(Alignment.End),
    )
    if (shown.isEmpty()) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(if (favoritesOnly) R.string.home_history_no_favorites else R.string.home_history_empty))
      }
    } else {
      LazyColumn(
        state = listState,
        reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        modifier = Modifier.fillMaxSize(),
      ) {
        items(shown, key = { it.id }) { entry ->
          HistoryCard(
            entry = entry,
            languages = languages,
            playing = currentSpeech.target,
            onSpeak = { language, text, target ->
              if (currentSpeech.target == target) viewModel.speech.stop() else viewModel.speech.speak(text, language, target)
            },
            onFavorite = { viewModel.toggleHistoryFavorite(entry.id) },
          )
        }
      }
    }
  }
}

// Share display names across recycled cards. Voice availability is already in the catalog snapshot.
private class HistoryLanguages(val catalog: LanguageCatalog, private val locale: Locale) {
  private val names = mutableMapOf<String, String>()

  fun name(code: String): String = names.getOrPut(code) {
    catalog.languageByCode(code)?.localizedName(locale) ?: code
  }
}

@Composable
private fun HistoryCard(
  entry: TranslationHistoryEntry,
  languages: HistoryLanguages,
  playing: SpeechTarget?,
  onSpeak: (Language, String, SpeechTarget.History) -> Unit,
  onFavorite: () -> Unit,
) {
  val catalog = languages.catalog
  val from = catalog.languageByCode(entry.fromCode)
  val to = catalog.languageByCode(entry.toCode)
  val target = SpeechTarget.History(entry.id, translation = true)
  val source = SpeechTarget.History(entry.id, translation = false)
  val canSpeakSource = catalog.availabilityFor(from)?.ttsFiles == true
  val canSpeakTarget = catalog.availabilityFor(to)?.ttsFiles == true
  AppCard(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(horizontal = 8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          stringResource(R.string.home_history_pair, languages.name(entry.fromCode), languages.name(entry.toCode)),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.weight(1f).padding(start = 10.dp),
        )
        IconButton(onClick = onFavorite) {
          Icon(
            painterResource(if (entry.favorite) R.drawable.star_filled else R.drawable.star),
            contentDescription = stringResource(if (entry.favorite) R.string.a11y_favorite_remove else R.string.a11y_favorite_add),
          )
        }
      }
      HistoryTextRow(entry.targetText, true, canSpeakTarget, playing == target) {
        if (to != null) onSpeak(to, entry.targetText, target)
      }
      HistoryTextRow(entry.sourceText, false, canSpeakSource, playing == source) {
        if (from != null) onSpeak(from, entry.sourceText, source)
      }
    }
  }
}

@Composable
private fun HistoryTextRow(
  text: String,
  translation: Boolean,
  voiceAvailable: Boolean,
  playing: Boolean,
  onSpeak: () -> Unit,
) {
  val context = LocalContext.current
  val copyLabel = stringResource(if (translation) R.string.a11y_copy_translation else R.string.home_copy_original)
  var copyCount by remember(text) { mutableIntStateOf(0) }
  if (copyCount != 0) {
    LaunchedEffect(copyCount) {
      delay(1000)
      copyCount = 0
    }
  }
  Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = onSpeak, enabled = voiceAvailable) {
      Icon(
        painterResource(if (playing) R.drawable.stop else R.drawable.volume_up),
        contentDescription =
          stringResource(
            when {
              playing -> R.string.a11y_stop_audio
              translation -> R.string.a11y_speak_translation
              else -> R.string.a11y_speak_input
            },
          ),
      )
    }
    Text(
      text = text,
      style = if (translation) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f).padding(vertical = 6.dp),
    )
    IconButton(onClick = {
      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      clipboard.setPrimaryClip(ClipData.newPlainText(copyLabel, text))
      copyCount += 1
    }) {
      Icon(
        painterResource(if (copyCount == 0) R.drawable.copy else R.drawable.check),
        contentDescription = if (copyCount == 0) copyLabel else stringResource(R.string.home_copied),
      )
    }
  }
}

@Composable
internal fun HistoryComposer(
  home: ConversationHome,
  voice: ConversationVoice,
  language: Language,
  sourceMenu: @Composable () -> Unit,
) {
  val session = home.viewModel.translation
  AppCard(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val fieldModifier = Modifier.weight(1f).heightIn(min = 56.dp, max = 112.dp)
          .verticalScroll(rememberScrollState()).padding(8.dp)
        if (voice.activeSide == ConversationSide.LOWER && voice.state == DictationState.Listening) {
          Text(speechPrompt(language.code), modifier = fieldModifier, style = MaterialTheme.typography.bodyLarge)
        } else StyledTextField(
          text = home.lowerText,
          onValueChange = {},
          onPaste = { text ->
            if (session.activateConversationSide(ConversationSide.LOWER)) {
              session.editConversationText(ConversationSide.LOWER, text, pasted = true)
            }
          },
          onDraftChange = { text, composing ->
            if (session.activateConversationSide(ConversationSide.LOWER)) {
              session.editConversationText(ConversationSide.LOWER, text, composing)
            }
          },
          onDictionaryLookup = {},
          placeholder = stringResource(R.string.main_input_placeholder),
          modifier = fieldModifier,
        )
        ClearInput(onMessage = { message ->
          if (session.activateConversationSide(ConversationSide.LOWER)) {
            home.viewModel.handleMessage(message)
          }
        })
      }
      ConversationMicRow(ConversationSide.LOWER, language, voice, sourceMenu = sourceMenu)
    }
  }
}

// The speaker may not understand the device UI language.
internal fun speechPrompt(code: String): String =
  when (code) {
    "af" -> "Praat asseblief. Laat los om te voltooi."
    "ar" -> "تفضل بالكلام. ارفع إصبعك للإنهاء."
    "az" -> "Danışın. Bitirmək üçün buraxın."
    "be" -> "Гаварыце. Адпусціце, каб скончыць."
    "bg" -> "Говорете. Отпуснете, за да приключите."
    "bn" -> "বলুন। শেষ করতে ছেড়ে দিন।"
    "bs" -> "Govorite. Pustite za kraj."
    "cs" -> "Mluvte. Uvolněním tlačítka ukončíte nahrávání."
    "da" -> "Tal nu. Slip for at afslutte."
    "de" -> "Bitte sprechen. Zum Beenden loslassen."
    "el" -> "Μιλήστε. Αφήστε το κουμπί για να τελειώσετε."
    "es" -> "Hable. Suelte para terminar."
    "et" -> "Rääkige. Lõpetamiseks vabastage nupp."
    "fa" -> "صحبت کنید. برای پایان رها کنید."
    "fi" -> "Puhu. Lopeta vapauttamalla painike."
    "fr" -> "Parlez. Relâchez pour terminer."
    "gu" -> "બોલો. પૂરું કરવા માટે છોડી દો."
    "he" -> "נא לדבר. לסיום יש לשחרר את הלחיצה."
    "hi" -> "बोलिए। समाप्त करने के लिए छोड़ें।"
    "hr" -> "Govorite. Otpustite za kraj."
    "hu" -> "Beszéljen. A befejezéshez engedje el."
    "id" -> "Silakan bicara. Lepaskan untuk selesai."
    "is" -> "Talaðu. Slepptu til að ljúka."
    "it" -> "Parla. Rilascia per terminare."
    "ja" -> "お話しください。指を離すと終了します。"
    "ka" -> "ისაუბრეთ. დასასრულებლად აუშვით თითი."
    "kn" -> "ಮಾತನಾಡಿ. ಮುಗಿಸಲು ಬಿಡಿ."
    "ko" -> "말씀하세요. 손을 떼면 종료됩니다."
    "lt" -> "Kalbėkite. Norėdami baigti, atleiskite."
    "lv" -> "Runājiet. Lai beigtu, atlaidiet pogu."
    "ml" -> "സംസാരിക്കുക. അവസാനിപ്പിക്കാൻ വിടുക."
    "mr" -> "बोला. संपवण्यासाठी सोडा."
    "ms" -> "Sila bercakap. Lepaskan untuk tamat."
    "nb", "no" -> "Snakk nå. Slipp for å avslutte."
    "nl" -> "Spreek nu. Laat los om te stoppen."
    "nn" -> "Snakk no. Slepp for å avslutte."
    "pl" -> "Mów. Puść, aby zakończyć."
    "pt" -> "Fale. Solte para terminar."
    "ro" -> "Vorbiți. Eliberați butonul pentru a încheia."
    "ru" -> "Говорите. Отпустите, чтобы закончить."
    "sk" -> "Hovorte. Uvoľnením tlačidla skončíte."
    "sl" -> "Govorite. Spustite za konec."
    "sq" -> "Flisni. Lëshojeni për të përfunduar."
    "sr" -> "Говорите. Пустите за крај."
    "sv" -> "Tala nu. Släpp för att avsluta."
    "ta" -> "பேசுங்கள். முடிக்க விரலை விடுங்கள்."
    "te" -> "మాట్లాడండి. ముగించడానికి వదలండి."
    "th" -> "กรุณาพูด ปล่อยเพื่อจบ"
    "tr" -> "Konuşun. Bitirmek için bırakın."
    "uk" -> "Говоріть. Відпустіть, щоб завершити."
    "ur" -> "بولیں۔ ختم کرنے کے لیے چھوڑ دیں۔"
    "vi" -> "Hãy nói. Thả tay để kết thúc."
    "zh" -> "请说话，松开结束。"
    "zh_hant" -> "請說話，鬆開結束。"
    else -> "Please speak. Release to finish."
  }
