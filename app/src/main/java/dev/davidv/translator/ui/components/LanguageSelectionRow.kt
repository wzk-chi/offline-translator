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

package dev.davidv.translator.ui.components

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.davidv.translator.LangAvailability
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityEntry
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.LanguageMetadata
import dev.davidv.translator.R
import dev.davidv.translator.Script
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.singleScript
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.TranslatorTheme

@Composable
fun LanguageSelectionRow(
  from: Language,
  to: Language,
  canSwap: Boolean,
  languageState: LanguageAvailabilityState,
  languageMetadata: Map<Language, LanguageMetadata>,
  onMessage: (TranslatorMessage) -> Unit,
  onSettings: (() -> Unit)?,
  drawable: Pair<String, Int>,
  isAutoSource: Boolean = false,
  detectedInstalled: Language? = null,
  showAutoOption: Boolean = false,
  bottomBar: Boolean = false,
) {
  val dimens = AppLayout.dimens
  val titleStyle =
    MaterialTheme.typography.titleMedium.copy(
      fontWeight = FontWeight.SemiBold,
      fontSize = dimens.languageTitleFontSize,
    )

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val fromLanguages = languageState.sourceLanguages().filter { isAutoSource || it != from }
    val toLanguages = languageState.targetLanguages().filter { it != to }

    LanguageSelector(
      selectedLanguage = from,
      availableLanguages = fromLanguages,
      languageMetadata = languageMetadata,
      onLanguageSelected = { language ->
        onMessage(TranslatorMessage.FromLang(language))
      },
      modifier = if (bottomBar) Modifier.weight(1f) else Modifier.widthIn(max = dimens.languageSelectorMaxWidth),
      isAutoSource = isAutoSource,
      detectedInstalled = detectedInstalled,
      showAutoOption = showAutoOption,
      onAutoSelected = { onMessage(TranslatorMessage.EnableAutoSource) },
      centered = bottomBar,
      textStyle = titleStyle,
    )
    val context = LocalContext.current
    val source = if (isAutoSource) detectedInstalled else from
    val reason = when {
      source == null -> R.string.swap_choose_source
      source == to -> R.string.swap_same
      !canSwap -> R.string.home_reverse_unavailable
      else -> null
    }
    LanguageSwapButton(
      onClick = {
        if (reason == null) onMessage(TranslatorMessage.SwapLanguages)
        else Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
      },
      explanation = reason?.let { stringResource(it) },
    )

    LanguageSelector(
      selectedLanguage = to,
      availableLanguages = toLanguages,
      languageMetadata = languageMetadata,
      onLanguageSelected = { language ->
        onMessage(TranslatorMessage.ToLang(language))
      },
      modifier = if (bottomBar) Modifier.weight(1f) else Modifier.widthIn(max = dimens.languageSelectorMaxWidth),
      centered = bottomBar,
      textStyle = titleStyle,
    )

    if (!bottomBar) Spacer(modifier = Modifier.weight(1f))

    if (onSettings != null) {
      IconButton(onClick = onSettings, modifier = Modifier.size(dimens.languageRowButtonSize)) {
        Icon(
          painterResource(id = drawable.second),
          contentDescription = drawable.first,
        )
      }
    } else if (!bottomBar) {
      Spacer(modifier = Modifier.size(48.dp))
    }
  }
}

@Composable
fun LanguageSwapButton(
  onClick: () -> Unit,
  enabled: Boolean = true,
  explanation: String? = null,
) {
  IconButton(
    onClick = onClick,
    enabled = enabled,
    modifier = Modifier.size(AppLayout.dimens.languageRowButtonSize),
  ) {
    Icon(
      painterResource(id = R.drawable.compare),
      contentDescription = explanation ?: stringResource(R.string.a11y_reverse_translation_direction),
      tint = if (explanation == null && enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
      modifier = Modifier.size(20.dp),
    )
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

@Preview(showBackground = true)
@Composable
fun LanguageSelectionRowPreview() {
  TranslatorTheme {
    LanguageSelectionRow(
      from = previewLanguage("en", "English"),
      to = previewLanguage("es", "Spanish"),
      canSwap = true,
      languageState = previewAvailability(),
      languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
      onMessage = {},
      onSettings = {},
      drawable = Pair("Settings", R.drawable.settings),
    )
  }
}

private fun previewAvailability() =
  LanguageAvailabilityState(
    hasLanguages = true,
    availableLanguages =
      listOf(
        LanguageAvailabilityEntry(
          previewLanguage("en", "English"),
          LangAvailability(hasFromEnglish = true, hasToEnglish = true, ocrFiles = true, dictionaryFiles = false),
        ),
        LanguageAvailabilityEntry(
          previewLanguage("es", "Spanish"),
          LangAvailability(hasFromEnglish = true, hasToEnglish = true, ocrFiles = true, dictionaryFiles = false),
        ),
        LanguageAvailabilityEntry(
          previewLanguage("fr", "French"),
          LangAvailability(hasFromEnglish = true, hasToEnglish = true, ocrFiles = true, dictionaryFiles = false),
        ),
        LanguageAvailabilityEntry(
          previewLanguage("de", "German"),
          LangAvailability(hasFromEnglish = true, hasToEnglish = true, ocrFiles = true, dictionaryFiles = false),
        ),
      ),
  )

@Preview(
  showBackground = true,
  uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun LanguageSelectionRowDarkPreview() {
  TranslatorTheme {
    LanguageSelectionRow(
      from = previewLanguage("fr", "French"),
      to = previewLanguage("de", "German"),
      canSwap = true,
      languageState = previewAvailability(),
      languageMetadata = mapOf(previewLanguage("fr", "French") to LanguageMetadata(favorite = true)),
      onMessage = {},
      onSettings = {},
      drawable = Pair("Settings", R.drawable.settings),
    )
  }
}
