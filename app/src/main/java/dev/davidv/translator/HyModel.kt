package dev.davidv.translator

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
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
  Vox("vox", R.string.hy_vox, R.string.hy_vox_desc, 362850848L),
  Light("light", R.string.hy_light, R.string.hy_light_desc, 951023200L),
  Balanced("balanced", R.string.hy_balanced, R.string.hy_balanced_desc, 1348432160L),
  Quality("quality", R.string.hy_quality, R.string.hy_quality_desc, 1908528448L);

  val supported: Boolean get() = this != Vox ||
    (Build.VERSION.SDK_INT >= 28 && Process.is64Bit() && Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a")

  fun supports(code: String): Boolean =
    if (this == Vox) uniffi.bindings.voxSupportsLanguage(code) else uniffi.bindings.hySupportsLanguage(code)

  fun file(base: File) = File(base, "hy-mt3/$key.gguf")

  companion object {
    fun active(base: File): HyModel? {
      val key = runCatching { File(base, "hy-mt3/active").readText() }.getOrNull()
      return entries.firstOrNull { it.key == key && it.file(base).length() == it.bytes }
    }
  }
}

internal class HyModelStore(private val context: Context, private val base: File) {
  private val dir = File(base, "hy-mt3")
  private val manifest by lazy {
    context.assets.open("hy_models.json").bufferedReader().use { org.json.JSONObject(it.readText()) }
  }
  private val HyModel.entry get() = manifest.getJSONObject(key)
  private val HyModel.sha256 get() = entry.getString("sha256")
  private fun HyModel.part() = File(dir, if (this == HyModel.Vox) "vox.part" else "$sha256.part")
  val voxPage: String get() = HyModel.Vox.entry.getString("page")
  val bundledVox: Boolean get() = runCatching {
    context.assets.open("vox.gguf").close()
    true
  }.getOrDefault(false)

  fun installed(model: HyModel) = model.file(base).length() == model.bytes

  fun remaining(model: HyModel): Long =
    if (installed(model)) 0L else model.bytes - model.part().length().coerceIn(0L, model.bytes)

  suspend fun install(model: HyModel, importUri: Uri?, progress: (Long) -> Unit) {
    check(Process.is64Bit() && model.supported) { context.getString(R.string.hy_unsupported) }
    check(model.entry.getLong("sizeBytes") == model.bytes)
    if (HyModel.active(base) == model) return
    dir.mkdirs()
    if (!installed(model)) {
      val part = model.part()
      if (model == HyModel.Vox) {
        if (bundledVox) {
          context.assets.open("vox.gguf").use { input ->
            part.outputStream().use { output -> input.copyTo(output, 256 * 1024) }
          }
        } else {
          importVox(checkNotNull(importUri) { context.getString(R.string.hy_import) }, part, progress)
        }
      } else {
        if (part.length() > model.bytes) part.delete()
        if (part.length() < model.bytes) transfer(model, part, progress)
      }
      progress(part.length())
      verify(model, part)
      currentCoroutineContext().ensureActive()
      check(part.renameTo(model.file(base))) { context.getString(R.string.hy_incomplete) }
    } else {
      progress(model.bytes)
    }
    currentCoroutineContext().ensureActive()
    val manager = checkNotNull(context.getSystemService(ActivityManager::class.java))
    val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
    uniffi.bindings.releaseHyModel(manager.isLowRamDevice || info.lowMemory || info.totalMem < 5_000_000_000L)
    check(uniffi.bindings.activateHyModel(base.absolutePath, model.key)) { context.getString(R.string.hy_load_failed) }
    runCatching { cleanLegacyFiles() }
  }

  private suspend fun importVox(uri: Uri, part: File, progress: (Long) -> Unit) {
    val size = HyModel.Vox.bytes
    try {
      checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
        part.outputStream().use { out ->
          var done = 0L
          var last = 0L
          val buffer = ByteArray(256 * 1024)
          while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            done += n
            check(done <= size) { context.getString(R.string.hy_wrong_file) }
            out.write(buffer, 0, n)
            if (done - last >= 4 * 1024 * 1024) {
              progress(done)
              last = done
            }
          }
          check(done == size) { context.getString(R.string.hy_wrong_file) }
        }
      }
    } finally {
      if (part.length() != size) part.delete()
    }
  }

  private suspend fun verify(model: HyModel, part: File) {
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
    val hash = digest.digest().joinToString("") { "%02x".format(it) }
    val matches = if (model == HyModel.Vox) {
      // The public HF tree pins the Git blob ID of the LFS pointer, not the gated file hash.
      val pointer = "version https://git-lfs.github.com/spec/v1\noid sha256:$hash\nsize ${model.bytes}\n"
      val blob = "blob ${pointer.length}\u0000$pointer".toByteArray()
      MessageDigest.getInstance("SHA-1").digest(blob).joinToString("") { "%02x".format(it) } ==
        model.entry.getString("lfsPointerOid")
    } else hash == model.sha256
    if (!matches) {
      part.delete()
      error(context.getString(if (model == HyModel.Vox) R.string.hy_wrong_file else R.string.hy_corrupt))
    }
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

  fun uninstall(model: HyModel) {
    if (HyModel.active(base) == model) {
      check(uniffi.bindings.activateHyModel(base.absolutePath, "")) { context.getString(R.string.hy_remove_failed) }
    }
    val file = model.file(base)
    check(!file.exists() || file.delete()) { context.getString(R.string.hy_remove_failed) }
    model.part().delete()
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
