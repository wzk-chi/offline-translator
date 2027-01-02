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

package dev.davidv.translator

import android.content.Context
import android.util.Log
import dev.davidv.translator.adblock.AdblockManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "DownloadManager"

class DownloadManager(
  private val context: Context,
  private val scope: CoroutineScope,
  private val catalogRepository: CatalogRepository,
  private val filePathManager: FilePathManager,
  private val settingsManager: SettingsManager,
  private val adblockManager: AdblockManager,
) {
  private val installer = PackInstaller(catalogRepository)

  // Guards runs and every state write. A run may only touch its id while it is still the Job
  // registered there, so a cancelled or superseded run can neither publish nor remove a newer one.
  private val lock = Any()
  private val runs = mutableMapOf<DownloadId, Job>()
  private val published = MutableStateFlow<Map<DownloadId, DownloadStatus>>(emptyMap())
  val state: StateFlow<Map<DownloadId, DownloadStatus>> = published.asStateFlow()

  private val failures = MutableSharedFlow<String>()
  val errors: SharedFlow<String> = failures.asSharedFlow()

  // Voices of one language share engine files, so their packs install one at a time; the
  // waiting ones stay Queued.
  private val ttsLanguageLocks = ConcurrentHashMap<String, Mutex>()

  // Languages share speech models, and every model shares the voice detector.
  private val asrLock = Mutex()

  private val modelLock = Mutex()
  private val setupPrefs = context.getSharedPreferences("vox_setup", Context.MODE_PRIVATE)
  private val pending = MutableStateFlow(restorePending())
  internal val pendingModel: StateFlow<DownloadRequest.Model?> = pending.asStateFlow()

  private fun restorePending(): DownloadRequest.Model? {
    if (!setupPrefs.getBoolean("pending", false)) return null
    val catalog = catalogRepository.catalog.value
    val source = setupPrefs.getString("source", null)
    val target = setupPrefs.getString("target", null)
    val pair = if (source != null && target != null) MainLanguagePair(source, target) else null
    val extras = setupPrefs.getStringSet("features", emptySet()).orEmpty().mapNotNull { item ->
      val fields = item.split(':', limit = 3)
      val lang = fields.getOrNull(1)?.let(catalog::languageByCode) ?: return@mapNotNull null
      when (fields.first()) {
        "core" -> DownloadRequest.Core(lang)
        "dictionary" -> DownloadRequest.Dictionary(lang)
        "asr" -> DownloadRequest.Asr(lang)
        "tts" -> fields.getOrNull(2)?.let { DownloadRequest.Tts(lang, it) }
        else -> null
      }
    }
    return DownloadRequest.Model(pair, extras)
  }

  private fun savePending(request: DownloadRequest.Model?) {
    // Only restore installations. The document permission is temporary.
    val editor = setupPrefs.edit().clear()
    if (request == null || request.remove) {
      editor.apply()
      pending.value = request
      return
    }
    val features = request.extras.mapNotNullTo(mutableSetOf()) { extra ->
      when (extra) {
        is DownloadRequest.Core -> "core:${extra.language.code}"
        is DownloadRequest.Dictionary -> "dictionary:${extra.language.code}"
        is DownloadRequest.Asr -> "asr:${extra.language.code}"
        is DownloadRequest.Tts -> "tts:${extra.language.code}:${extra.packId}"
        else -> null
      }
    }
    editor.putBoolean("pending", true)
      .putString("source", request.pair?.sourceCode).putString("target", request.pair?.targetCode)
      .putStringSet("features", features).apply()
    pending.value = request
  }

  internal fun abandonModel() {
    synchronized(lock) {
      cancel(DownloadId.Model)
      savePending(null)
    }
  }

  internal fun awaitModelFile(request: DownloadRequest.Model) {
    synchronized(lock) { savePending(request.copy(importUri = null)) }
  }

  fun enqueue(request: DownloadRequest) = enqueueAll(listOf(request))

  internal fun enqueueAll(requests: List<DownloadRequest>) {
    if (requests.isEmpty()) return
    synchronized(lock) {
      val queued = mutableMapOf<DownloadId, DownloadStatus>()
      fun queue(request: DownloadRequest) {
        val id = request.id
        if (id in runs) return
        if (request is DownloadRequest.Model) savePending(request)
        runs[id] = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) { execute(request) }
        queued[id] = DownloadStatus.Queued
      }

      for (request in requests) {
        // Single-feature downloads need the same shared assets as a full language.
        when (request) {
          is DownloadRequest.Asr -> queue(DownloadRequest.Core(request.language))
          is DownloadRequest.Dictionary -> queue(DownloadRequest.Core(request.language))
          is DownloadRequest.Tts -> queue(DownloadRequest.Core(request.language))
          else -> Unit
        }
        queue(request)
      }
      if (queued.isEmpty()) return
      published.value += queued
      for (id in queued.keys) runs.getValue(id).start()
    }
  }

  fun cancel(id: DownloadId) {
    synchronized(lock) {
      runs.remove(id)?.cancel()
      published.value -= id
    }
    Log.i(TAG, "Cancelled $id")
  }

  private suspend fun execute(request: DownloadRequest) {
    val run = currentCoroutineContext().job
    try {
      when (request) {
        is DownloadRequest.Tts ->
          ttsLanguageLocks.getOrPut(request.language.code) { Mutex() }.withLock { install(request, run) }
        is DownloadRequest.Asr -> asrLock.withLock { install(request, run) }
        is DownloadRequest.Model -> modelLock.withLock { installModel(request, run) }
        DownloadRequest.Catalog -> fetchCatalog(run)
        else -> install(request, run)
      }
      Log.i(TAG, "Completed ${request.id}")
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Failed ${request.id}", e)
      fail(request.id, run, failureMessage(request, e))
    } finally {
      synchronized(lock) {
        if (runs[request.id] === run) {
          runs.remove(request.id)
          published.value -= request.id
        }
      }
    }
  }

  internal fun missingBytes(requests: List<DownloadRequest>, catalog: LanguageCatalog): Long =
    requests.asSequence().flatMap { planFor(it, catalog)?.tasks.orEmpty() }
      .distinctBy { it.installPath }.sumOf { it.sizeBytes.toLong() }

  private suspend fun installModel(request: DownloadRequest.Model, run: Job) {
    val baseDir = filePathManager.currentBaseDir()
    val store = VoxModelStore(context, baseDir)
    if (request.remove) {
      store.uninstall()
    } else {
      val catalog = catalogRepository.catalog.value
      if (!catalog.availability.hasLanguages) {
        val needed = VoxModel.bytes + missingBytes(request.extras, catalog)
        val space = baseDir.usableSpace
        check(space >= needed) { context.getString(R.string.vox_space, (needed - space) / 1_000_000L + 1) }
        store.install(request.importUri) { done -> publish(request.id, run, DownloadStatus.Running(done, VoxModel.bytes)) }
      }
      request.pair?.let { pair -> settingsManager.update { it.copy(lastMainPair = pair) } }
    }
    catalogRepository.refresh()
    synchronized(lock) {
      if (runs[request.id] !== run) return
      enqueueAll(request.extras)
      savePending(null)
    }
  }

  private suspend fun install(
    request: DownloadRequest,
    run: Job,
  ) {
    val plan = planFor(request, catalogRepository.catalog.value) ?: error("Catalog has nothing to download for $request")
    val download = request.languageDownload()
    if (plan.tasks.isEmpty() && (download != null || request is DownloadRequest.Core)) {
      run.ensureActive()
      if (download != null) catalogRepository.reuseInstalled(download)
      return
    }
    publish(request.id, run, DownloadStatus.Running(0, plan.totalSize.toLong()))
    installer.installPlan(plan, download) { bytes -> addProgress(request.id, run, bytes) }
    when (request) {
      is DownloadRequest.Support ->
        when (request.kind) {
          SupportKind.ADBLOCK -> adblockManager.reload()
        }
      else -> Unit
    }
  }

  private fun planFor(
    request: DownloadRequest,
    catalog: LanguageCatalog,
  ): DownloadPlan? =
    when (request) {
      is DownloadRequest.Core -> catalog.planDownload(request.language.code, Feature.CORE)
      is DownloadRequest.Dictionary -> catalog.planDownload(request.language.code, Feature.DICTIONARY)
      is DownloadRequest.Tts -> catalog.planDownload(request.language.code, Feature.TTS, request.packId)
      is DownloadRequest.Asr -> catalog.planDownload(request.language.code, Feature.ASR)
      is DownloadRequest.OcrUpgrade -> catalog.planOcrEngineUpgrades(request.languages.map { it.code }, request.engine)
      is DownloadRequest.Model -> error("Model installation is handled separately")
      is DownloadRequest.TtsUpgrade -> catalog.planTtsUpgrades(request.languages.map { it.code })
      is DownloadRequest.Support -> catalog.planSupportDownloadByKind(request.kind.wire)
      DownloadRequest.Repair -> catalog.planRepair()
      DownloadRequest.Catalog -> error("The catalog index is fetched, not planned")
    }

  private suspend fun fetchCatalog(run: Job) {
    publish(DownloadId.Catalog, run, DownloadStatus.Running(0, 0))
    val url = settingsManager.settings.value.catalogIndexUrl
    if (url.isBlank()) {
      catalogRepository.refresh()
      return
    }
    installer.downloadFile(url, filePathManager.getCatalogFile())
    Log.i(TAG, "Downloaded catalog from $url")
    catalogRepository.reloadIndex()
  }

  private fun failureMessage(
    request: DownloadRequest,
    error: Exception,
  ): String =
    when (request) {
      is DownloadRequest.Core -> context.getString(R.string.download_failed_core, request.language.displayName)
      is DownloadRequest.Dictionary -> context.getString(R.string.download_failed_dictionary, request.language.displayName)
      is DownloadRequest.Tts -> context.getString(R.string.download_failed_tts, request.language.displayName)
      is DownloadRequest.Asr -> context.getString(R.string.download_failed_asr, request.language.displayName)
      is DownloadRequest.OcrUpgrade -> context.getString(R.string.download_failed_ocr_batch)
      is DownloadRequest.Model -> error.message ?: context.getString(R.string.vox_incomplete)
      is DownloadRequest.TtsUpgrade -> context.getString(R.string.download_failed_tts_batch)
      is DownloadRequest.Support ->
        when (request.kind) {
          SupportKind.ADBLOCK -> context.getString(R.string.download_failed_adblock)
        }
      DownloadRequest.Repair -> context.getString(R.string.download_failed_repair)
      DownloadRequest.Catalog ->
        context.getString(R.string.download_catalog_failed, error.message ?: context.getString(R.string.download_unknown_error))
    }

  private fun publish(
    id: DownloadId,
    run: Job,
    status: DownloadStatus,
  ) {
    synchronized(lock) {
      if (runs[id] !== run) return
      published.value += id to status
    }
  }

  private fun addProgress(
    id: DownloadId,
    run: Job,
    bytes: Long,
  ) {
    synchronized(lock) {
      if (runs[id] !== run) return
      val running = published.value.getValue(id) as DownloadStatus.Running
      published.value += id to running.copy(done = running.done + bytes)
    }
  }

  private suspend fun fail(
    id: DownloadId,
    run: Job,
    message: String,
  ) {
    synchronized(lock) {
      if (runs[id] !== run) return
      runs.remove(id)
      published.value += id to DownloadStatus.Failed(message)
    }
    failures.emit(message)
  }
}
