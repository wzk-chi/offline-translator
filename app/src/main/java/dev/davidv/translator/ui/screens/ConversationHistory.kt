package dev.davidv.translator.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import dev.davidv.translator.R
import dev.davidv.translator.TranslationHistoryEntry
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.ConversationSide
import dev.davidv.translator.ui.DictationState
import dev.davidv.translator.ui.SpeechTarget
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.components.AppCard
import dev.davidv.translator.ui.components.ClearInput
import dev.davidv.translator.ui.components.StyledTextField
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun ConversationHistory(
  viewModel: TranslatorViewModel,
  modifier: Modifier = Modifier,
) {
  val entries = viewModel.historyEntries.collectAsState().value
  if (entries == null) {
    Box(modifier)
    return
  }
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
