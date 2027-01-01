package dev.davidv.translator

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal object VoxModel {
  const val bytes = 362850848L
  const val page = "https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF"
  const val sha256 = "8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97"
  val supported: Boolean get() = Build.VERSION.SDK_INT >= 28 && Process.is64Bit() &&
    Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
}

internal class VoxModelStore(private val context: Context, private val base: File) {
  // Keep the previous storage location so upgrades can reuse an existing import.
  private val dir = File(base, "hy-mt3")
  private val file = File(dir, "vox.gguf")
  private val part = File(dir, "vox.part")
  val installed get() = file.length() == VoxModel.bytes
  val active get() = installed && runCatching { File(dir, "active").readText() == "vox" }.getOrDefault(false)
  val bundled by lazy {
    runCatching { context.assets.open("vox.gguf").close() }.isSuccess
  }
  val needsImport get() = !installed && !bundled

  suspend fun install(importUri: Uri?, progress: (Long) -> Unit) {
    check(VoxModel.supported) { context.getString(R.string.hy_unsupported) }
    if (active) return
    dir.mkdirs()
    if (!installed) {
      try {
        val stream = if (bundled) context.assets.open("vox.gguf")
          else context.contentResolver.openInputStream(checkNotNull(importUri))
        checkNotNull(stream).use { input ->
          part.outputStream().use { output -> verifyStream(input, output, progress) }
        }
        currentCoroutineContext().ensureActive()
        check(part.renameTo(file)) { context.getString(R.string.hy_incomplete) }
      } finally {
        part.delete()
      }
    } else {
      progress(VoxModel.bytes)
      file.inputStream().use { verifyStream(it, null, progress) }
    }
    currentCoroutineContext().ensureActive()
    val manager = checkNotNull(context.getSystemService(ActivityManager::class.java))
    val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
    uniffi.bindings.releaseVoxModel(manager.isLowRamDevice || info.lowMemory || info.totalMem < 5_000_000_000L)
    check(uniffi.bindings.setVoxActive(base.absolutePath, true)) { context.getString(R.string.hy_load_failed) }
    runCatching { cleanLegacyFiles() }
  }

  private suspend fun verifyStream(input: InputStream, output: java.io.OutputStream?, progress: (Long) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var done = 0L
    var last = 0L
    while (true) {
      currentCoroutineContext().ensureActive()
      val n = input.read(buffer)
      if (n < 0) break
      done += n
      check(done <= VoxModel.bytes) { context.getString(R.string.hy_wrong_file) }
      digest.update(buffer, 0, n)
      output?.write(buffer, 0, n)
      if (output != null && done - last >= 4 * 1024 * 1024) {
        progress(done)
        last = done
      }
    }
    check(done == VoxModel.bytes && digest.digest().joinToString("") { "%02x".format(it) } == VoxModel.sha256) {
      context.getString(R.string.hy_wrong_file)
    }
    progress(done)
  }

  // Only offer removal for files created by previous releases, including partial downloads.
  private fun oldFiles() = listOf(
    "compact.gguf", "e31af55485fc56411d18b6616388579bc3dc6f7b88be3c0f68d1ca6fbdf24c88.part",
    "light.gguf", "067d11ac85d0a3921211f946165038b99b53bd1540009020d31546beab21a3d4.part",
    "balanced.gguf", "bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942.part",
    "quality.gguf", "03e246991a57d31fe01ac203331e032eabd327ffd0098e570411b811f6119af8.part",
  ).map { File(dir, it) }.filter { it.isFile }

  fun oldModelBytes(): Long? = oldFiles().takeIf { it.isNotEmpty() }?.sumOf { it.length() }

  fun removeOldModels(): Long? {
    oldFiles().forEach { it.delete() }
    return oldModelBytes()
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
    check(uniffi.bindings.setVoxActive(base.absolutePath, false)) { context.getString(R.string.hy_remove_failed) }
    check(!file.exists() || file.delete()) { context.getString(R.string.hy_remove_failed) }
    part.delete()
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
