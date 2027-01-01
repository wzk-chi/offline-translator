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
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun bytesLabel(size: Long): String =
  if (size >= 1_000_000_000L) "%.2f GB".format(size / 1e9) else "%.1f MB".format(size / 1e6)

@Composable
private fun ModelInfo(store: VoxModelStore) {
  val uriHandler = LocalUriHandler.current
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(R.string.hy_vox) + " · " + bytesLabel(VoxModel.bytes), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.hy_vox_desc), style = MaterialTheme.typography.bodyMedium)
    if (store.needsImport) {
      Text(stringResource(R.string.hy_get_vox), style = MaterialTheme.typography.bodySmall)
      TextButton(onClick = { uriHandler.openUri(VoxModel.page) }) {
        Text(stringResource(R.string.hy_official))
      }
    }
  }
}

@Composable
private fun confirmTransfer(manager: DownloadManager): (DownloadRequest.Model) -> Unit {
  val network = LocalContext.current.getSystemService(ConnectivityManager::class.java)
  var waiting by remember { mutableStateOf<DownloadRequest.Model?>(null) }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    val request = manager.pendingModel.value
    if (request != null && !request.remove) {
      if (uri == null) manager.abandonModel() else manager.enqueue(request.copy(importUri = uri))
    }
  }
  fun start(request: DownloadRequest.Model) {
    if (!request.remove && manager.modelStore.needsImport) {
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
    if (request.extras.isNotEmpty() && network?.isActiveNetworkMetered == true) {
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
    else -> R.string.hy_installing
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
        if (!running) {
          TextButton(onClick = { transfer(pending) }) { Text(stringResource(R.string.hy_resume)) }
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
  val state by manager.state.collectAsState()
  val transfer = confirmTransfer(manager)
  val store = remember(catalog.baseDir) { manager.modelStore }
  var dialog by rememberSaveable(catalog.baseDir) { mutableStateOf("") }
  if (pending != null) {
    ModelProgress(manager, state[DownloadId.Model], pending ?: return)
    return
  }
  val installed = remember(store, catalog, pending) { store.installed }
  val active = catalog.availability.hasLanguages
  Column(Modifier.fillMaxWidth()) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(stringResource(R.string.hy_model), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.hy_vox) + " · " + bytesLabel(VoxModel.bytes))
      }
      if (!active && VoxModel.supported) {
        TextButton(onClick = { dialog = "install" }) {
          Text(stringResource(if (store.needsImport) R.string.hy_import else R.string.hy_start))
        }
      }
      if (installed) {
        TextButton(onClick = { dialog = "remove" }) { Text(stringResource(R.string.hy_remove)) }
      }
    }
    if (!VoxModel.supported) Text(stringResource(R.string.hy_unsupported))
    OldModelCleanup(store)
  }
  if (dialog.isEmpty()) return
  val action = when (dialog) {
    "remove" -> R.string.hy_remove
    else -> if (store.needsImport) R.string.hy_import else R.string.hy_start
  }
  AlertDialog(
    onDismissRequest = { dialog = "" },
    title = { Text(stringResource(action)) },
    text = {
      when (dialog) {
        "remove" -> Text(stringResource(R.string.hy_remove_confirm))
        else -> Column(Modifier.verticalScroll(rememberScrollState())) { ModelInfo(store) }
      }
    },
    confirmButton = {
      TextButton(onClick = {
        transfer(DownloadRequest.Model(remove = dialog == "remove"))
        dialog = ""
      }) { Text(stringResource(action)) }
    },
    dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(R.string.common_cancel)) } },
  )
}

@Composable
private fun OldModelCleanup(store: VoxModelStore) {
  val scope = rememberCoroutineScope()
  var confirm by remember(store) { mutableStateOf(false) }
  var failed by remember(store) { mutableStateOf(false) }
  var size by remember(store) { mutableStateOf<Long?>(null) }
  LaunchedEffect(store) { size = withContext(Dispatchers.IO) { store.oldModelBytes() } }
  val bytes = size ?: return
  TextButton(onClick = { confirm = true }) {
    Text(stringResource(R.string.hy_cleanup) + " · " + bytesLabel(bytes))
  }
  if (failed) Text(stringResource(R.string.hy_remove_failed), color = MaterialTheme.colorScheme.error)
  if (confirm) {
    AlertDialog(
      onDismissRequest = { confirm = false },
      title = { Text(stringResource(R.string.hy_cleanup)) },
      text = { Text(stringResource(R.string.hy_cleanup_confirm)) },
      confirmButton = {
        TextButton(onClick = {
          confirm = false
          size = null
          scope.launch {
            size = withContext(Dispatchers.IO) { store.removeOldModels() }
            failed = size != null
          }
        }) { Text(stringResource(R.string.hy_cleanup)) }
      },
      dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel)) } },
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
  val store = remember(catalog.baseDir) { downloadManager.modelStore }
  var choosingLanguages by rememberSaveable { mutableStateOf(false) }
  val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
  val rows by produceState<List<LanguageAssetRow>>(emptyList(), catalog, locale) {
    value = withContext(Dispatchers.Default) {
      buildAssetIndex(catalog, locale, includeTextOnly = true).rows
    }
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
  val codes = selected.orEmpty().filter { it in byCode }
  BackHandler(enabled = choosingLanguages && pending == null) { choosingLanguages = false }
  Column(modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
    val request = pending
    when {
      request != null -> ModelProgress(downloadManager, downloads[DownloadId.Model], request)
      catalog.availability.hasLanguages -> {
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.common_done)) }
      }
      !VoxModel.supported -> Text(stringResource(R.string.hy_unsupported))
      !choosingLanguages -> {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
          Text(stringResource(R.string.hy_model), style = MaterialTheme.typography.headlineSmall)
          ModelInfo(store)
          OldModelCleanup(store)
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
        Text(stringResource(R.string.hy_selected, codes.size, total?.let(::bytesLabel) ?: "…"), style = MaterialTheme.typography.bodyMedium)
        Button(
          enabled = codes.size >= 2 && total != null,
          modifier = Modifier.fillMaxWidth(),
          onClick = { transfer(DownloadRequest.Model(MainLanguagePair(codes[0], codes[1]), extras)) },
        ) {
          Text(stringResource(when {
            codes.size < 2 -> R.string.hy_minimum
            store.needsImport -> R.string.hy_import
            else -> R.string.hy_start
          }))
        }
      }
    }
  }
}
