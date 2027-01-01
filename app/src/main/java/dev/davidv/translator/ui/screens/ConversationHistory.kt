package dev.davidv.translator.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
import dev.davidv.translator.ui.theme.LocalAppSurfaces
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
  var favoritesOnly by rememberSaveable { mutableStateOf(false) }
  var selected by rememberSaveable { mutableIntStateOf(HISTORY_TODAY) }
  val clock = rememberHistoryClock()
  val dates by produceState<Set<Int>?>(null, entries, clock.zone) {
    value = withContext(Dispatchers.Default) {
      val calendar = java.util.GregorianCalendar(clock.zone)
      entries.mapTo(mutableSetOf<Int>()) { entry ->
        calendar.timeInMillis = entry.updatedAt
        historyDate(calendar.get(java.util.Calendar.YEAR), calendar.get(java.util.Calendar.MONTH),
          calendar.get(java.util.Calendar.DAY_OF_MONTH))
      }
    }
  }
  val recorded = dates ?: return
  val date = resolveHistoryDate(selected, clock.today, recorded)
  val displayed = if (date == clock.today) HISTORY_TODAY else date
  val locale = Locale.getDefault()
  val pairTemplate = stringResource(R.string.home_history_pair)
  val rows by key(date, clock.zone) {
    produceState<List<HistoryRow>?>(null, entries, catalog, locale, pairTemplate) {
      value = withContext(Dispatchers.Default) {
        historyRows(entries, catalog, date, clock.zone, locale, pairTemplate)
      }
    }
  }

  Column(modifier = modifier) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      HistoryDateMenu(displayed, clock.today, recorded) { selected = it }
      FilterChip(
        selected = favoritesOnly,
        onClick = { favoritesOnly = !favoritesOnly },
        label = { Text(stringResource(R.string.home_history_favorites)) },
      )
    }
    val ready = rows ?: return@Column
    val shown = remember(ready, favoritesOnly) { if (favoritesOnly) ready.filter { it.entry.favorite } else ready }
    if (shown.isEmpty()) {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val message = when {
          favoritesOnly -> R.string.home_history_no_favorites
          date == HISTORY_ALL -> R.string.home_history_empty
          else -> R.string.home_history_day_empty
        }
        Text(stringResource(message))
      }
    } else {
      key(date, favoritesOnly) { HistoryList(shown, viewModel) }
    }
  }
}

private data class HistoryRow(
  val entry: TranslationHistoryEntry,
  val pair: String,
  val time: String,
  val sourceVoice: Language?,
  val targetVoice: Language?,
)

private fun historyRows(
  entries: List<TranslationHistoryEntry>,
  catalog: LanguageCatalog,
  date: Int,
  zone: TimeZone,
  locale: Locale,
  pairTemplate: String,
): List<HistoryRow> {
  val range = if (date == HISTORY_ALL) null else historyDayRange(date, zone)
  val formatter = SimpleDateFormat(if (range == null) "yyyy-MM-dd HH:mm" else "HH:mm", locale).apply { timeZone = zone }
  val names = mutableMapOf<String, String>()
  val pairs = mutableMapOf<Pair<String, String>, String>()
  fun name(code: String) = names.getOrPut(code) { catalog.languageByCode(code)?.localizedName(locale) ?: code }
  fun voice(code: String) = catalog.languageByCode(code)?.takeIf { catalog.availabilityFor(it)?.ttsFiles == true }
  return entries.mapNotNull { entry ->
    if (range != null && entry.updatedAt !in range) return@mapNotNull null
    val pair = pairs.getOrPut(entry.fromCode to entry.toCode) {
      String.format(locale, pairTemplate, name(entry.fromCode), name(entry.toCode))
    }
    HistoryRow(entry, pair, formatter.format(Date(entry.updatedAt)), voice(entry.fromCode), voice(entry.toCode))
  }
}

@Composable
private fun HistoryList(rows: List<HistoryRow>, viewModel: TranslatorViewModel) {
  val state = rememberLazyListState()
  val speech by viewModel.speech.speech.collectAsState()
  val newest = rows.first().entry
  var lastSeen by remember { mutableStateOf(newest.id to newest.updatedAt) }
  LaunchedEffect(newest.id, newest.updatedAt) {
    val latest = newest.id to newest.updatedAt
    if (lastSeen != latest && !state.isScrollInProgress) state.scrollToItem(0)
    lastSeen = latest
  }
  LazyColumn(
    state = state,
    reverseLayout = true,
    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    modifier = Modifier.fillMaxSize(),
  ) {
    items(rows, key = { it.entry.id }) { row ->
      HistoryCard(row, speech.target, viewModel)
    }
  }
}

@Composable
private fun HistoryCard(row: HistoryRow, playing: SpeechTarget?, viewModel: TranslatorViewModel) {
  val entry = row.entry
  val target = SpeechTarget.History(entry.id, translation = true)
  val source = SpeechTarget.History(entry.id, translation = false)
  fun speak(language: Language?, text: String, id: SpeechTarget.History) {
    if (language == null) return
    if (viewModel.speech.speech.value.target == id) viewModel.speech.stop() else viewModel.speech.speak(text, language, id)
  }
  Column(
    Modifier.fillMaxWidth().background(LocalAppSurfaces.current.card, RoundedCornerShape(14.dp)).padding(horizontal = 8.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        row.pair,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).padding(start = 10.dp, end = 6.dp),
      )
      Text(row.time, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      HistoryAction(
        icon = if (entry.favorite) R.drawable.star_filled else R.drawable.star,
        label = stringResource(if (entry.favorite) R.string.a11y_favorite_remove else R.string.a11y_favorite_add),
        onClick = { viewModel.toggleHistoryFavorite(entry.id) },
      )
    }
    HistoryTextRow(entry.targetText, true, row.targetVoice != null, playing == target) {
      speak(row.targetVoice, entry.targetText, target)
    }
    HistoryTextRow(entry.sourceText, false, row.sourceVoice != null, playing == source) {
      speak(row.sourceVoice, entry.sourceText, source)
    }
  }
}

// Each card has five actions. Keep a full touch target without a separate surface per icon.
@Composable
private fun HistoryAction(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
  val color = MaterialTheme.colorScheme.onSurfaceVariant
  Icon(
    painterResource(icon),
    contentDescription = label,
    tint = if (enabled) color else color.copy(alpha = 0.38f),
    modifier = Modifier.size(48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(12.dp),
  )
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
    HistoryAction(
      icon = if (playing) R.drawable.stop else R.drawable.volume_up,
      label = stringResource(
        when {
          playing -> R.string.a11y_stop_audio
          translation -> R.string.a11y_speak_translation
          else -> R.string.a11y_speak_input
        },
      ),
      enabled = voiceAvailable,
      onClick = onSpeak,
    )
    Text(
      text = text,
      style = if (translation) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
      modifier = Modifier.weight(1f).padding(vertical = 6.dp),
    )
    HistoryAction(
      icon = if (copyCount == 0) R.drawable.copy else R.drawable.check,
      label = if (copyCount == 0) copyLabel else stringResource(R.string.home_copied),
    ) {
      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
      clipboard.setPrimaryClip(ClipData.newPlainText(copyLabel, text))
      copyCount += 1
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
