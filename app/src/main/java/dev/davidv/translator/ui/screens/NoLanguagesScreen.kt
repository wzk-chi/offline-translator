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

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import dev.davidv.translator.AppSettings
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.DownloadManager
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.R
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.adblock.AdblockManager
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoLanguagesScreen(
  settingsManager: SettingsManager,
  onDone: () -> Unit,
  onSettings: () -> Unit,
  languageStateManager: LanguageStateManager,
  languageMetadataManager: LanguageMetadataManager,
  downloadManager: DownloadManager,
) {
  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.nolang_title)) },
        actions = {
          IconButton(onClick = onSettings) {
            Icon(
              painterResource(id = R.drawable.settings),
              contentDescription = stringResource(R.string.a11y_settings),
            )
          }
        },
      )
    },
  ) { paddingValues ->
    LanguageSetupContent(
      onDone = onDone,
      settingsManager = settingsManager,
      languageStateManager = languageStateManager,
      languageMetadataManager = languageMetadataManager,
      downloadManager = downloadManager,
      modifier = Modifier.padding(paddingValues),
    )
  }
}

@Composable
private fun NoLanguagesScreenPreviewContent() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val appSettingsFlow = MutableStateFlow(AppSettings())
  val settingsManager = SettingsManager(context)
  val filePathManager = FilePathManager(context, appSettingsFlow)
  val catalogRepository = CatalogRepository.open(context, filePathManager)
  val downloadManager =
    DownloadManager(context, scope, catalogRepository, filePathManager, settingsManager, AdblockManager(filePathManager))
  val languagesFlow = MutableStateFlow<List<Language>>(emptyList())
  TranslatorTheme {
    NoLanguagesScreen(
      settingsManager = settingsManager,
      onDone = {},
      onSettings = {},
      downloadManager = downloadManager,
      languageStateManager = LanguageStateManager(scope, catalogRepository),
      languageMetadataManager = LanguageMetadataManager(context, languagesFlow),
    )
  }
}

@Preview(showBackground = true)
@Composable
fun NoLanguagesScreenPreview() {
  NoLanguagesScreenPreviewContent()
}

@Preview(showBackground = true, widthDp = 240, heightDp = 296)
@Composable
fun NoLanguagesScreenCompactPreview() {
  NoLanguagesScreenPreviewContent()
}
