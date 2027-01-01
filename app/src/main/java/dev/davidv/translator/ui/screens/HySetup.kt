package dev.davidv.translator.ui.screens

import android.net.ConnectivityManager
import android.os.Process
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.os.ConfigurationCompat
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.davidv.translator.*
import dev.davidv.translator.R
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun bytesLabel(size: Long): String =
  if (size >= 1_000_000_000L) "%.2f GB".format(size / 1e9) else "%.1f MB".format(size / 1e6)

@Composable
private fun ModelChoices(
  manager: DownloadManager,
  selected: HyModel,
  installed: Set<HyModel>,
  current: HyModel? = null,
  choose: (HyModel) -> Unit,
) {
  val uriHandler = LocalUriHandler.current
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    HyModel.entries.filter { it.supported }.forEach { tier ->
      val checked = tier == selected
      Surface(
        shape = MaterialTheme.shapes.large,
        color = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().clickable { choose(tier) },
      ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
          RadioButton(selected = checked, onClick = null)
          Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(stringResource(tier.label), style = MaterialTheme.typography.titleMedium)
            if (tier in installed) {
              Text(stringResource(if (tier == current) R.string.hy_active else R.string.hy_installed),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(stringResource(tier.description), style = MaterialTheme.typography.bodySmall)
          }
          Text(bytesLabel(tier.bytes), style = MaterialTheme.typography.labelMedium)
        }
      }
      if (checked && tier == HyModel.Vox && tier !in installed && !manager.modelStore.bundledVox) {
        Text(stringResource(R.string.hy_get_vox), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { uriHandler.openUri(manager.modelStore.voxPage) }) {
          Text(stringResource(R.string.hy_official))
        }
      }
    }
  }
}

@Composable
private fun installedModels(manager: DownloadManager, catalog: LanguageCatalog): Set<HyModel> {
  val pending by manager.pendingModel.collectAsState()
  val installed by produceState(emptySet<HyModel>(), catalog, pending) {
    value = withContext(Dispatchers.IO) {
      val store = manager.modelStore
      HyModel.entries.filter(store::installed).toSet()
    }
  }
  return installed
}

@Composable
private fun confirmTransfer(manager: DownloadManager): (DownloadRequest.Model) -> Unit {
  val network = LocalContext.current.getSystemService(ConnectivityManager::class.java)
  var waiting by remember { mutableStateOf<DownloadRequest.Model?>(null) }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val request = manager.pendingModel.value
    if (request != null && request.tier == HyModel.Vox && !request.remove) {
      if (uri == null) manager.abandonModel() else manager.enqueue(request.copy(importUri = uri))
    }
  }
  fun start(request: DownloadRequest.Model) {
    if (request.tier == HyModel.Vox && !request.remove && !manager.modelStore.installed(request.tier) && !manager.modelStore.bundledVox) {
      manager.awaitModelFile(request)
      picker.launch(arrayOf("*/*"))
    } else {
      manager.enqueue(request)
    }
  }
  waiting?.let { request ->
    AlertDialog(
      onDismissRequest = { waiting = null },
      title = { Text(stringResource(R.string.hy_metered)) },
      text = { Text(stringResource(R.string.hy_data)) },
      confirmButton = {
        TextButton(onClick = { waiting = null; start(request) }) { Text(stringResource(R.string.hy_download)) }
      },
      dismissButton = {
        TextButton(onClick = { waiting = null }) { Text(stringResource(R.string.hy_later)) }
      },
    )
  }
  return { request ->
    val download = request.tier != HyModel.Vox && !manager.modelStore.installed(request.tier)
    if (!request.remove && (download || request.extras.isNotEmpty()) && network?.isActiveNetworkMetered == true) {
      waiting = request
    } else start(request)
  }
}

@Composable
private fun ModelProgress(manager: DownloadManager, status: DownloadStatus?, pending: DownloadRequest.Model) {
  val transfer = confirmTransfer(manager)
  val running = status is DownloadStatus.Running || status == DownloadStatus.Queued
  val verifying = status is DownloadStatus.Running && status.done == status.total
  val title = when {
    pending.remove -> R.string.hy_removing
    verifying -> R.string.hy_verifying
    pending.importUri != null -> R.string.hy_import
    else -> R.string.hy_downloading
  }
  Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    if (status is DownloadStatus.Failed) {
      Text(status.reason, color = MaterialTheme.colorScheme.error)
    } else {
      Text(stringResource(if (running) title else R.string.hy_paused))
    }
    if (status is DownloadStatus.Running && !verifying) {
      LinearProgressIndicator(progress = { status.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
      Text(bytesLabel(status.done) + " / " + bytesLabel(status.total), style = MaterialTheme.typography.bodySmall)
    }
    if (!verifying && !(running && pending.remove)) {
      Row {
        if (!running || pending.tier != HyModel.Vox) {
          TextButton(onClick = { if (running) manager.cancel(DownloadId.Model) else transfer(pending) }) {
            Text(stringResource(if (running) R.string.hy_pause else R.string.hy_resume))
          }
        }
        TextButton(onClick = { manager.abandonModel() }) {
          Text(stringResource(R.string.common_cancel))
        }
      }
    }
  }
}

@Composable
internal fun ModelManagement(manager: DownloadManager, catalog: LanguageCatalog) {
  val installed = installedModels(manager, catalog)
  var dialog by rememberSaveable { mutableStateOf("") }
  var selected by rememberSaveable { mutableStateOf(HyModel.Compact) }
  val pending by manager.pendingModel.collectAsState()
  val state by manager.state.collectAsState()
  val transfer = confirmTransfer(manager)
  val current = catalog.availability.activeModel
  if (pending != null) {
    ModelProgress(manager, state[DownloadId.Model], pending ?: return)
    return
  }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(stringResource(R.string.hy_model), style = MaterialTheme.typography.titleMedium)
      if (current != null) Text(stringResource(current.label) + " · " + bytesLabel(current.bytes))
    }
    TextButton(onClick = { selected = current ?: HyModel.Compact; dialog = "choose" }, enabled = Process.is64Bit()) {
      Text(stringResource(if (current == null) R.string.hy_choose else R.string.hy_change))
    }
  }
  if (dialog.isNotEmpty()) {
    val remove = dialog == "remove"
    AlertDialog(
      onDismissRequest = { dialog = "" },
      title = { Text(stringResource(if (remove) R.string.hy_remove else R.string.hy_choose)) },
      text = {
        if (remove) Text(stringResource(R.string.hy_remove_confirm, stringResource(selected.label))) else {
          Column(Modifier.verticalScroll(rememberScrollState())) {
            ModelChoices(manager, selected, installed, current) { selected = it }
            if (selected in installed) {
              TextButton(onClick = { dialog = "remove" }) {
                Text(stringResource(R.string.hy_remove) + " · " + stringResource(selected.label),
                  color = MaterialTheme.colorScheme.error)
              }
            } else {
              Text(stringResource(R.string.hy_keep, bytesLabel(selected.bytes)), modifier = Modifier.padding(top = 10.dp))
            }
          }
        }
      },
      confirmButton = {
        TextButton(
          enabled = remove || selected != current,
          onClick = {
            dialog = ""
            transfer(DownloadRequest.Model(selected, remove = remove))
          },
        ) {
          Text(stringResource(when {
            remove -> R.string.hy_remove
            selected in installed -> R.string.hy_switch
            selected == HyModel.Vox -> R.string.hy_import
            else -> R.string.hy_download
          }))
        }
      },
      dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(R.string.common_cancel)) } },
    )
  }
}

private fun LanguageAssetRow.options() = buildMap {
  if (asrVisible) put(Feature.ASR, R.string.feature_asr)
  if (ttsVisible) put(Feature.TTS, R.string.feature_tts)
  if (dictionaryVisible) put(Feature.DICTIONARY, R.string.feature_dictionary)
}

@Composable
internal fun LanguageSetupContent(
  settingsManager: SettingsManager,
  languageStateManager: LanguageStateManager,
  languageMetadataManager: LanguageMetadataManager,
  downloadManager: DownloadManager,
  onDone: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val catalog by languageStateManager.catalog.collectAsState()
  val metadata by languageMetadataManager.metadata.collectAsState()
  val transfer = confirmTransfer(downloadManager)
  val downloads by downloadManager.state.collectAsState()
  val pending by downloadManager.pendingModel.collectAsState()
  val installed = installedModels(downloadManager, catalog)
  var tier by rememberSaveable { mutableStateOf(HyModel.Compact) }
  var choosingLanguages by rememberSaveable { mutableStateOf(false) }
  val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
  val allRows by produceState<List<LanguageAssetRow>>(emptyList(), catalog, locale) {
    value = withContext(Dispatchers.Default) {
      buildAssetIndex(catalog, locale, includeTextOnly = true).rows
    }
  }
  val rows = remember(allRows, tier) { allRows.filter { tier.supports(it.language.code) } }
  val byCode = remember(rows) { rows.associateBy { it.language.code } }
  var selected by rememberSaveable { mutableStateOf<List<String>?>(null) }
  var disabled by rememberSaveable { mutableStateOf(emptyList<String>()) }
  var query by rememberSaveable { mutableStateOf("") }
  var expanded by rememberSaveable { mutableStateOf("") }
  LaunchedEffect(rows) {
    if (selected == null && rows.isNotEmpty()) {
      val pair = settingsManager.settings.value.lastMainPair
      val saved = listOfNotNull(pair?.sourceCode, pair?.targetCode).distinct().filter { it in byCode }
      val system = when (locale.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in listOf("TW", "HK", "MO")) "zh_hant" else "zh"
        "in" -> "id"
        "iw" -> "he"
        "ji" -> "yi"
        else -> locale.language
      }
      selected = saved.takeIf { it.size == 2 } ?: listOf(system).filter { it in byCode }
    }
  }
  val codes = selected.orEmpty().filter { it in byCode }
  BackHandler(enabled = choosingLanguages && pending == null) { choosingLanguages = false }
  Column(modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
    val request = pending
    when {
      request != null -> ModelProgress(downloadManager, downloads[DownloadId.Model], request)
      catalog.availability.hasLanguages -> {
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.common_done)) }
      }
      !Process.is64Bit() -> Text(stringResource(R.string.hy_unsupported))
      !choosingLanguages -> {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          Text(stringResource(R.string.hy_choose), style = MaterialTheme.typography.headlineSmall)
          Text(stringResource(R.string.hy_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
          ModelChoices(downloadManager, tier, installed) { tier = it }
        }
        Button(onClick = { choosingLanguages = true }, modifier = Modifier.fillMaxWidth()) {
          Text(stringResource(R.string.hy_languages))
        }
      }
      else -> {
        Row(verticalAlignment = Alignment.CenterVertically) {
          TextButton(onClick = { choosingLanguages = false }) { Text(stringResource(R.string.hy_back)) }
          Text(stringResource(R.string.hy_languages), style = MaterialTheme.typography.titleLarge)
        }
        LanguageFilterField(query) { query = it }
        val visible = remember(rows, query, metadata) {
          rows.filter { query.trim().lowercase() in it.searchText }.sortedByDescending { metadata[it.language]?.favorite == true }
        }
        if (rows.isEmpty()) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) {
          items(visible, key = { it.language.code }) { row ->
            val language = row.language
            val code = language.code
            val checked = code in codes
            val options = row.options()
            val favorite = metadata[language]?.favorite == true
            val toggle = { selected = if (checked) codes - code else codes + code }
            Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
              IconButton(enabled = options.isNotEmpty(), onClick = { expanded = if (expanded == code) "" else code }) {
                if (options.isNotEmpty()) Icon(painterResource(if (expanded == code) R.drawable.expandless else R.drawable.expandmore),
                  stringResource(if (expanded == code) R.string.a11y_collapse else R.string.a11y_expand))
              }
              Column(Modifier.weight(1f)) {
                Text(row.name)
                if (options.keys.all { "$code:$it" in disabled }) Text(stringResource(R.string.hy_text_only), style = MaterialTheme.typography.bodySmall)
              }
              FavoriteButton(favorite, language) {
                languageMetadataManager.updateLanguage(language, (metadata[language] ?: LanguageMetadata()).copy(favorite = !favorite))
              }
              Checkbox(checked, { toggle() })
            }
            if (expanded == code) options.forEach { (feature, label) ->
              val key = "$code:$feature"
              Row(Modifier.padding(start = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(key !in disabled, {
                  if (!checked) selected = codes + code
                  disabled = if (it) disabled - key else disabled + key
                })
                Text(stringResource(label))
              }
            }
          }
        }
        val extras = remember(catalog, codes, disabled) {
          codes.flatMap { code ->
            val row = byCode.getValue(code)
            catalog.languageExtras(row.language, row.options().keys.filterNot { "$code:$it" in disabled }.toSet())
          }
        }
        val total by produceState<Long?>(null, catalog, tier, extras) {
          value = null
          value = withContext(Dispatchers.IO) {
            val modelBytes = if (tier == HyModel.Vox) 0L else downloadManager.modelStore.remaining(tier)
            modelBytes + downloadManager.missingBytes(extras, catalog)
          }
        }
        if (codes.size >= 2) {
          TextButton(onClick = { selected = listOf(codes[1], codes[0]) + codes.drop(2) }) {
            Text(byCode.getValue(codes[0]).name + "  ⇄  " + byCode.getValue(codes[1]).name)
          }
        }
        Text(stringResource(R.string.hy_selected, codes.size, total?.let(::bytesLabel) ?: "…"), style = MaterialTheme.typography.bodyMedium)
        Button(
          enabled = codes.size >= 2 && total != null,
          modifier = Modifier.fillMaxWidth(),
          onClick = { transfer(DownloadRequest.Model(tier, MainLanguagePair(codes[0], codes[1]), extras)) },
        ) {
          Text(stringResource(when {
            codes.size < 2 -> R.string.hy_minimum
            tier == HyModel.Vox && tier !in installed -> R.string.hy_import
            else -> R.string.hy_start
          }))
        }
      }
    }
  }
}
