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

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageMenuItem
import dev.davidv.translator.LanguageMetadata
import dev.davidv.translator.R
import dev.davidv.translator.Script
import dev.davidv.translator.languageMenuItems
import dev.davidv.translator.localizedName
import dev.davidv.translator.singleScript
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.TranslatorTheme
import java.util.Locale

@Composable
internal fun rememberLanguageMenuItems(
  languages: List<Language>,
  metadata: Map<Language, LanguageMetadata> = emptyMap(),
): List<LanguageMenuItem> {
  val locale = Locale.getDefault()
  return remember(languages, metadata, locale) { languageMenuItems(languages, metadata, locale) }
}

@Composable
fun LanguageSelector(
  selectedLanguage: Language,
  availableLanguages: List<Language>,
  languageMetadata: Map<Language, LanguageMetadata>,
  onLanguageSelected: (Language) -> Unit,
  modifier: Modifier = Modifier,
  textColor: androidx.compose.ui.graphics.Color? = null,
  marquee: Boolean = true,
  centered: Boolean = true,
  textStyle: TextStyle = MaterialTheme.typography.bodyMedium,
) {
  var expanded by remember { mutableStateOf(false) }
  val interactionSource = remember { MutableInteractionSource() }

  val locale = Locale.getDefault()
  val displayText = remember(selectedLanguage, locale) { selectedLanguage.localizedName(locale) }

  Box(
    modifier = modifier,
    contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart,
  ) {
    Text(
      modifier =
        Modifier
          .then(if (marquee) Modifier.basicMarquee() else Modifier)
          .clip(RoundedCornerShape(10.dp))
          .clickable(
            enabled = availableLanguages.isNotEmpty(),
            interactionSource = interactionSource,
            indication = null,
          ) {
            expanded = true
          }
          .then(if (centered) Modifier.fillMaxWidth() else Modifier)
          .padding(vertical = AppLayout.dimens.languageSelectorVerticalPadding, horizontal = 4.dp),
      text = displayText,
      textAlign = if (centered) TextAlign.Center else TextAlign.Start,
      maxLines = 1,
      overflow = if (marquee) androidx.compose.ui.text.style.TextOverflow.Clip else androidx.compose.ui.text.style.TextOverflow.Ellipsis,
      style = textStyle,
      color = textColor ?: MaterialTheme.colorScheme.onSurface,
    )

    DropdownMenu(
      expanded = expanded && availableLanguages.isNotEmpty(),
      onDismissRequest = { expanded = false },
    ) {
      rememberLanguageMenuItems(availableLanguages, languageMetadata).forEach { (language, name, isFavorite) ->
        DropdownMenuItem(
          text = {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(name)
              if (isFavorite) {
                Icon(
                  painter = painterResource(id = R.drawable.star_filled),
                  contentDescription = null,
                  tint = Color.Unspecified,
                  modifier = Modifier.width(10.dp),
                )
              }
            }
          },
          onClick = {
            onLanguageSelected(language)
            expanded = false
          },
        )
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

@Preview(showBackground = true)
@Composable
fun LanguageSelectorAzerbaijaniPreview() {
  TranslatorTheme {
    Surface(
      color = MaterialTheme.colorScheme.surface,
    ) {
      LanguageSelector(
        selectedLanguage = previewLanguage("az", "Azerbaijani"),
        availableLanguages =
          listOf(
            previewLanguage("en", "English"),
            previewLanguage("es", "Spanish"),
            previewLanguage("fr", "French"),
            previewLanguage("az", "Azerbaijani"),
            previewLanguage("de", "German"),
          ),
        languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
        onLanguageSelected = { },
      )
    }
  }
}

@Preview(showBackground = true)
@Composable
fun LanguageSelectorSpanishPreview() {
  TranslatorTheme {
    Surface(
      color = MaterialTheme.colorScheme.surface,
    ) {
      LanguageSelector(
        selectedLanguage = previewLanguage("es", "Spanish"),
        availableLanguages =
          listOf(
            previewLanguage("en", "English"),
            previewLanguage("es", "Spanish"),
            previewLanguage("fr", "French"),
            previewLanguage("az", "Azerbaijani"),
            previewLanguage("de", "German"),
          ),
        languageMetadata = mapOf(previewLanguage("es", "Spanish") to LanguageMetadata(favorite = true)),
        onLanguageSelected = { },
      )
    }
  }
}
