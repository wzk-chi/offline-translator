package dev.davidv.translator.ui.screens

import android.net.ConnectivityManager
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
private fun ModelInfo(needsImport: Boolean) {
  val uriHandler = LocalUriHandler.current
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(R.string.vox_name) + " · " + bytesLabel(VoxModel.bytes), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.vox_description), style = MaterialTheme.typography.bodyMedium)
    if (needsImport) {
      Text(stringResource(R.string.vox_instructions), style = MaterialTheme.typography.bodySmall)
      TextButton(onClick = { uriHandler.openUri(VoxModel.downloadUrl) }) {
        Text(stringResource(R.string.vox_download_model))
      }
    }
  }
}

@Composable
private fun confirmTransfer(manager: DownloadManager, needsImport: Boolean): (DownloadRequest.Model) -> Unit {
  val network = LocalContext.current.getSystemService(ConnectivityManager::class.java)
  var waiting by remember { mutableStateOf<DownloadRequest.Model?>(null) }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val request = manager.pendingModel.value
    if (request != null && !request.remove) {
      if (uri == null) manager.abandonModel() else manager.enqueue(request.copy(importUri = uri))
    }
  }
  fun start(request: DownloadRequest.Model) {
    if (!request.remove && needsImport) {
      manager.awaitModelFile(request)
      picker.launch(arrayOf("*/*"))
    } else {
      manager.enqueue(request)
    }
  }
  waiting?.let { request ->
    AlertDialog(
      onDismissRequest = { waiting = null },
      title = { Text(stringResource(R.string.vox_metered)) },
      text = { Text(stringResource(R.string.vox_data)) },
      confirmButton = {
        TextButton(onClick = { waiting = null; start(request) }) { Text(stringResource(R.string.vox_download)) }
      },
      dismissButton = {
        TextButton(onClick = { waiting = null }) { Text(stringResource(R.string.vox_later)) }
      },
    )
  }
  return { request ->
    if (request.extras.isNotEmpty() && network?.isActiveNetworkMetered == true) {
      waiting = request
    } else start(request)
  }
}

@Composable
private fun ModelProgress(
  manager: DownloadManager,
  pending: DownloadRequest.Model,
  transfer: (DownloadRequest.Model) -> Unit,
) {
  val downloads by manager.state.collectAsState()
  val status = downloads[DownloadId.Model]
  val running = status is DownloadStatus.Running || status == DownloadStatus.Queued
  val verifying = status is DownloadStatus.Running && status.done == status.total
  val title = when {
    pending.remove -> R.string.vox_removing
    verifying -> R.string.vox_verifying
    else -> R.string.vox_installing
  }
  Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    if (status is DownloadStatus.Failed) {
      Text(status.reason, color = MaterialTheme.colorScheme.error)
    } else {
      Text(stringResource(if (running) title else R.string.vox_paused))
    }
    if (status is DownloadStatus.Running && !verifying) {
      LinearProgressIndicator(progress = { status.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
      Text(bytesLabel(status.done) + " / " + bytesLabel(status.total), style = MaterialTheme.typography.bodySmall)
    }
    if (!verifying && !(running && pending.remove)) {
      Row {
        if (!running) {
          TextButton(onClick = { transfer(pending) }) { Text(stringResource(R.string.vox_resume)) }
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
  val pending by manager.pendingModel.collectAsState()
  val installed = catalog.availability.hasLanguages
  val needsImport = !installed && !BuildConfig.BUNDLED_VOX
  val transfer = confirmTransfer(manager, needsImport)
  val action = when {
    installed -> R.string.vox_remove
    needsImport -> R.string.vox_import
    else -> R.string.vox_start
  }
  var showDialog by rememberSaveable(catalog.baseDir, installed) { mutableStateOf(false) }
  pending?.let {
    ModelProgress(manager, it, transfer)
    return
  }
  Column(Modifier.fillMaxWidth()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(stringResource(R.string.vox_model), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.vox_name) + " · " + bytesLabel(VoxModel.bytes))
      }
      if (installed || VoxModel.supported) {
        TextButton(onClick = { showDialog = true }) { Text(stringResource(action)) }
      }
    }
    if (!VoxModel.supported) Text(stringResource(R.string.vox_unsupported))
  }
  if (!showDialog) return
  AlertDialog(
    onDismissRequest = { showDialog = false },
    title = { Text(stringResource(action)) },
    text = {
      if (installed) {
        Text(stringResource(R.string.vox_remove_confirm))
      } else {
        Column(Modifier.verticalScroll(rememberScrollState())) { ModelInfo(needsImport) }
      }
    },
    confirmButton = {
      TextButton(onClick = {
        transfer(DownloadRequest.Model(remove = installed))
        showDialog = false
      }) { Text(stringResource(action)) }
    },
    dismissButton = { TextButton(onClick = { showDialog = false }) { Text(stringResource(R.string.common_cancel)) } },
  )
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
  val pending by downloadManager.pendingModel.collectAsState()
  val needsImport = !catalog.availability.hasLanguages && !BuildConfig.BUNDLED_VOX
  val transfer = confirmTransfer(downloadManager, needsImport)
  var choosingLanguages by rememberSaveable { mutableStateOf(false) }
  val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
  val rows by produceState<List<LanguageAssetRow>>(emptyList(), catalog, locale, choosingLanguages) {
    if (choosingLanguages) value = buildAssetRows(catalog, locale, forSetup = true)
  }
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
  val codes = remember(selected, byCode) { selected.orEmpty().filter { it in byCode } }
  BackHandler(enabled = choosingLanguages && pending == null) { choosingLanguages = false }
  Column(modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
    val request = pending
    when {
      request != null -> ModelProgress(downloadManager, request, transfer)
      catalog.availability.hasLanguages -> {
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.common_done)) }
      }
      !VoxModel.supported -> Text(stringResource(R.string.vox_unsupported))
      !choosingLanguages -> {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          Text(stringResource(R.string.vox_model), style = MaterialTheme.typography.headlineSmall)
          ModelInfo(needsImport)
        }
        Button(onClick = { choosingLanguages = true }, modifier = Modifier.fillMaxWidth()) {
          Text(stringResource(R.string.vox_languages))
        }
      }
      else -> {
        Row(verticalAlignment = Alignment.CenterVertically) {
          TextButton(onClick = { choosingLanguages = false }) { Text(stringResource(R.string.vox_back)) }
          Text(stringResource(R.string.vox_languages), style = MaterialTheme.typography.titleLarge)
        }
        LanguageFilterField(query) { query = it }
        val visible = remember(rows, query, metadata) {
          val filter = query.trim().lowercase()
          rows.filter { filter in it.searchText }.sortedByDescending { metadata[it.language]?.favorite == true }
        }
        if (rows.isEmpty()) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) {
          items(visible, key = { it.language.code }) { row ->
            val language = row.language
            val code = language.code
            val checked = code in codes
            val options = row.options
            val favorite = metadata[language]?.favorite == true
            val toggle = { selected = if (checked) codes - code else codes + code }
            Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
              IconButton(enabled = options.isNotEmpty(), onClick = { expanded = if (expanded == code) "" else code }) {
                if (options.isNotEmpty()) Icon(painterResource(if (expanded == code) R.drawable.expandless else R.drawable.expandmore),
                  stringResource(if (expanded == code) R.string.a11y_collapse else R.string.a11y_expand))
              }
              Column(Modifier.weight(1f)) {
                Text(row.name)
                if (options.keys.all { "$code:$it" in disabled }) Text(stringResource(R.string.vox_text_only), style = MaterialTheme.typography.bodySmall)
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
        val extras = remember(catalog, byCode, codes, disabled) {
          codes.flatMap { code ->
            val row = byCode.getValue(code)
            row.downloads(catalog, row.options.keys.filterNotTo(mutableSetOf()) { "$code:$it" in disabled })
          }
        }
        val total by produceState<Long?>(null, catalog, extras) {
          value = null
          value = withContext(Dispatchers.IO) {
            downloadManager.missingBytes(extras, catalog)
          }
        }
        if (codes.size >= 2) {
          TextButton(onClick = { selected = listOf(codes[1], codes[0]) + codes.drop(2) }) {
            Text(byCode.getValue(codes[0]).name + "  ⇄  " + byCode.getValue(codes[1]).name)
          }
        }
        Text(stringResource(R.string.vox_selected, codes.size, total?.let(::bytesLabel) ?: "…"), style = MaterialTheme.typography.bodyMedium)
        Button(
          enabled = codes.size >= 2 && total != null,
          modifier = Modifier.fillMaxWidth(),
          onClick = { transfer(DownloadRequest.Model(MainLanguagePair(codes[0], codes[1]), extras)) },
        ) {
          Text(stringResource(when {
            codes.size < 2 -> R.string.vox_minimum
            needsImport -> R.string.vox_import
            else -> R.string.vox_start
          }))
        }
      }
    }
  }
}
