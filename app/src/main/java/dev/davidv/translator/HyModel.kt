package dev.davidv.translator

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

enum class HyModel(
  val key: String,
  val label: Int,
  val description: Int,
  val bytes: Long,
) {
  Compact("compact", R.string.hy_compact, R.string.hy_compact_desc, 600535168L),
  Light("light", R.string.hy_light, R.string.hy_light_desc, 951023200L),
  Balanced("balanced", R.string.hy_balanced, R.string.hy_balanced_desc, 1348432160L),
  Quality("quality", R.string.hy_quality, R.string.hy_quality_desc, 1908528448L),
}

internal class HyModelStore(private val context: Context, private val base: File) {
  private val dir = File(base, "hy-mt3")
  private fun HyModel.file() = File(dir, "$key.gguf")
  private val manifest by lazy {
    context.assets.open("hy_models.json").bufferedReader().use { org.json.JSONObject(it.readText()) }
  }
  private val HyModel.entry get() = manifest.getJSONObject(key)
  private val HyModel.sha256 get() = entry.getString("sha256")
  private fun HyModel.part() = File(dir, "$sha256.part")

  fun active(): HyModel? {
    val key = runCatching { File(dir, "active").readText() }.getOrNull()
    return HyModel.entries.firstOrNull { it.key == key && it.file().length() == it.bytes }
  }

  fun remaining(model: HyModel): Long =
    if (model.file().length() == model.bytes) 0L else model.bytes - model.part().length().coerceIn(0L, model.bytes)

  suspend fun install(model: HyModel, progress: (Long) -> Unit) {
    check(Process.is64Bit()) { context.getString(R.string.hy_unsupported) }
    check(model.entry.getLong("sizeBytes") == model.bytes)
    if (active() == model) return
    dir.mkdirs()
    val part = model.part()
    // A process may have stopped after renaming a verified file but before activation.
    if (!part.exists() && model.file().length() == model.bytes) model.file().renameTo(part)
    if (part.length() > model.bytes) part.delete()
    if (part.length() < model.bytes) transfer(model, part, progress)
    progress(part.length())
    check(part.length() == model.bytes) { context.getString(R.string.hy_incomplete) }
    val digest = MessageDigest.getInstance("SHA-256")
    part.inputStream().use { input ->
      val buf = ByteArray(256 * 1024)
      while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buf)
        if (n < 0) break
        digest.update(buf, 0, n)
      }
    }
    if (digest.digest().joinToString("") { "%02x".format(it) } != model.sha256) {
      part.delete()
      error(context.getString(R.string.hy_corrupt))
    }
    currentCoroutineContext().ensureActive()
    val manager = checkNotNull(context.getSystemService(ActivityManager::class.java))
    val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
    uniffi.bindings.releaseHyModel(manager.isLowRamDevice || info.lowMemory || info.totalMem < 5_000_000_000L)
    currentCoroutineContext().ensureActive()
    check(part.renameTo(model.file())) { context.getString(R.string.hy_incomplete) }
    if (!uniffi.bindings.activateHyModel(base.absolutePath, model.key)) {
      model.file().renameTo(part)
      error(context.getString(R.string.hy_load_failed))
    }
    HyModel.entries.filterNot { it == model }.forEach { it.file().delete(); it.part().delete() }
    // Only reclaim known, unshared legacy files after successful activation.
    runCatching { cleanLegacyFiles() }
  }

  private fun cleanLegacyFiles() {
    val marker = File(base, ".translation-v8")
    if (marker.exists()) return
    var complete = true
    context.assets.open("legacy_translation_files.txt").bufferedReader().useLines { paths ->
      paths.filter { it.startsWith("bin/") }.forEach { path ->
        val file = File(base, path)
        if (file.isFile && !file.delete()) complete = false
      }
    }
    if (complete) marker.createNewFile()
  }

  fun uninstall() {
    check(uniffi.bindings.activateHyModel(base.absolutePath, "")) { context.getString(R.string.hy_remove_failed) }
    HyModel.entries.forEach { it.file().delete(); it.part().delete() }
  }

  private suspend fun transfer(model: HyModel, part: File, progress: (Long) -> Unit) {
    val offset = part.length()
    val connection = URL(model.entry.getString("url")).openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = 15_000
      connection.readTimeout = 30_000
      connection.setRequestProperty("Accept-Encoding", "identity")
      if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
      val append = when (val code = connection.responseCode) {
        200 -> false
        206 -> {
          check(connection.getHeaderField("Content-Range") == "bytes $offset-${model.bytes - 1}/${model.bytes}")
          true
        }
        else -> error(context.getString(R.string.hy_http_error, code))
      }
      var written = if (append) offset else 0L
      progress(written)
      connection.inputStream.use { input ->
        FileOutputStream(part, append).use { output ->
          val buf = ByteArray(128 * 1024)
          var last = 0L
          while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            written += n
            check(written <= model.bytes) { context.getString(R.string.hy_corrupt) }
            output.write(buf, 0, n)
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - last >= 150) {
              progress(written)
              last = now
            }
          }
        }
      }
      progress(written)
    } finally {
      connection.disconnect()
    }
  }
}

internal fun LanguageCatalog.languageExtras(language: Language, features: Set<Feature>): List<DownloadRequest> =
  buildList {
    if (features.isEmpty()) return@buildList
    add(DownloadRequest.Core(language))
    val installed = availabilityFor(language)
    if (Feature.DICTIONARY in features && installed?.dictionaryFiles != true && dictionaryInfoFor(language) != null) {
      add(DownloadRequest.Dictionary(language))
    }
    if (Feature.ASR in features && installed?.asrFiles != true && hasSpeechModel(language.code)) add(DownloadRequest.Asr(language))
    if (Feature.TTS in features && installed?.ttsFiles != true) {
      defaultTtsPackIdForLanguage(language.code)?.let { add(DownloadRequest.Tts(language, it)) }
    }
  }
