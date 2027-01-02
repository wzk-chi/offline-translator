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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.TextIssue
import dev.davidv.translator.ui.TextIssueKind
import kotlinx.coroutines.delay

@Composable
fun TextIssueContent(
  issue: TextIssue,
  languages: LanguageAvailabilityState,
  downloads: Map<DownloadId, DownloadStatus>,
  onMessage: (TranslatorMessage) -> Unit,
  onDownload: (DownloadRequest) -> Unit,
  onCancelDownload: (DownloadId) -> Unit,
  onRetry: () -> Unit,
) {
  val kind = issue.kind
  var showProgress by remember(kind) { mutableStateOf(false) }
  LaunchedEffect(kind) {
    if (kind == TextIssueKind.Detecting || kind == TextIssueKind.Translating) {
      delay(350)
      showProgress = true
    }
  }
  if ((kind == TextIssueKind.Detecting || kind == TextIssueKind.Translating) && !showProgress) return
  Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
    val message = when (kind) {
      TextIssueKind.Detecting -> stringResource(R.string.text_detecting)
      TextIssueKind.Translating -> stringResource(R.string.text_translating)
      TextIssueKind.Uncertain -> stringResource(R.string.text_uncertain)
      TextIssueKind.NoTranslation -> stringResource(R.string.text_no_translation)
      TextIssueKind.SameLanguage -> stringResource(R.string.text_same_language, issue.to?.localizedName().orEmpty())
      TextIssueKind.MissingImageAssets -> stringResource(
        R.string.vox_image_install, issue.from?.localizedName().orEmpty(), "%.1f MB".format(issue.downloadBytes / 1e6),
      )
      TextIssueKind.UnsupportedImage -> stringResource(R.string.vox_image_unsupported, issue.from?.localizedName().orEmpty())
      TextIssueKind.MissingModel -> stringResource(R.string.text_missing_model, issue.missing?.localizedName().orEmpty())
      TextIssueKind.Unsupported -> when {
        issue.from?.let { !languages.canBeSource(it) } == true ->
          stringResource(R.string.direction_no_source, issue.from?.localizedName().orEmpty())
        issue.to?.let { !languages.canBeTarget(it) } == true ->
          stringResource(R.string.direction_no_target, issue.to?.localizedName().orEmpty())
        else -> stringResource(R.string.text_unsupported)
      }
      TextIssueKind.NoImageText -> stringResource(R.string.image_no_text)
      TextIssueKind.ImageFailed -> stringResource(R.string.image_translation_failed)
      TextIssueKind.OcrUnavailable -> stringResource(R.string.ocr_models_missing)
      TextIssueKind.Failed -> stringResource(R.string.text_failed)
    }
    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    when (kind) {
      TextIssueKind.Uncertain -> LanguageChoice(
        R.string.text_choose_source, languages.sourceLanguages(),
      ) { onMessage(TranslatorMessage.FromLang(it)) }
      TextIssueKind.SameLanguage, TextIssueKind.Unsupported -> {
        val sources = languages.sourceLanguages().filter { it != issue.to }
        val targets = languages.targetLanguages().filter { it != issue.from && it != issue.to }
        if (sources.isNotEmpty() && (targets.isEmpty() || issue.from?.let { !languages.canBeSource(it) } == true)) {
          LanguageChoice(R.string.text_choose_source, sources) { onMessage(TranslatorMessage.FromLang(it)) }
        } else if (targets.isNotEmpty()) {
          LanguageChoice(R.string.text_choose_target, targets) { onMessage(TranslatorMessage.ToLang(it)) }
        }
      }
      TextIssueKind.MissingModel, TextIssueKind.MissingImageAssets -> issue.missing?.let { language ->
        val id = DownloadId.Core(language)
        val status = downloads[id]
        val downloading = status is DownloadStatus.Queued || status is DownloadStatus.Running
        if (status is DownloadStatus.Running) {
          LinearProgressIndicator(progress = { status.fraction })
        }
        if (status is DownloadStatus.Failed) {
          Text(stringResource(R.string.text_download_failed), color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = {
          if (downloading) onCancelDownload(id) else onDownload(DownloadRequest.Core(language))
        }) {
          Text(stringResource(if (downloading) R.string.text_cancel_download else R.string.text_download))
        }
      }
      TextIssueKind.NoImageText, TextIssueKind.ImageFailed, TextIssueKind.OcrUnavailable,
      TextIssueKind.Failed -> TextButton(onClick = onRetry) { Text(stringResource(R.string.text_retry)) }
      else -> Unit
    }
  }
}

@Composable
private fun LanguageChoice(label: Int, languages: List<Language>, onChoose: (Language) -> Unit) {
  var expanded by remember { mutableStateOf(false) }
  Box {
    TextButton(onClick = { expanded = true }) { Text(stringResource(label)) }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      rememberLanguageMenuItems(languages).forEach { (language, name) ->
        DropdownMenuItem(text = { Text(name) }, onClick = {
          expanded = false
          onChoose(language)
        })
      }
    }
  }
}
