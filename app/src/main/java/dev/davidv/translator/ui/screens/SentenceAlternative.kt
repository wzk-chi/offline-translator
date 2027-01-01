package dev.davidv.translator.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.davidv.translator.R
import dev.davidv.translator.TranslatedText

@Composable
internal fun SentenceAlternative(
  original: TranslatedText,
  load: suspend () -> TranslatedText?,
  onApply: (TranslatedText) -> Unit,
  onDismiss: () -> Unit,
) {
  var pending by remember(original) { mutableStateOf(true) }
  var candidate by remember(original) { mutableStateOf<TranslatedText?>(null) }
  LaunchedEffect(original) {
    candidate = load()
    pending = false
  }
  val alternative = candidate?.takeIf { it.translated.trim() != original.translated.trim() }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.hy_alternative)) },
    text = {
      when {
        pending -> LinearProgressIndicator()
        candidate == null -> Text(stringResource(R.string.text_failed))
        alternative == null -> Text(stringResource(R.string.hy_no_alternative))
        else -> Text(alternative.translated, modifier = Modifier.verticalScroll(rememberScrollState()))
      }
    },
    confirmButton = {
      if (alternative != null) TextButton(onClick = { onApply(alternative) }) { Text(stringResource(R.string.hy_use)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
  )
}
