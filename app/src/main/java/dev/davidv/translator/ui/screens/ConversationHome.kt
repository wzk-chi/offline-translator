package dev.davidv.translator.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import dev.davidv.translator.MainSelection
import dev.davidv.translator.R
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.ConversationDraft
import dev.davidv.translator.ui.ConversationSide
import dev.davidv.translator.ui.DictationState
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.components.KeepScreenOn
import dev.davidv.translator.ui.components.StopListeningWhenGone
import dev.davidv.translator.ui.components.holdToTalk
import dev.davidv.translator.ui.components.rememberMicrophoneAccess
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.LayoutDensity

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
