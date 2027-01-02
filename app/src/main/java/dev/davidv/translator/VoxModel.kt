package dev.davidv.translator

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal object VoxModel {
  const val bytes = 362850848L
  const val downloadUrl =
    "https://github.com/wzk-chi/offline-translator/releases/download/vox-model-q4-0/VoxNexus-MT-0.6B-Q4_0.gguf"
  const val sha256 = "8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97"
  val languages by lazy { uniffi.bindings.voxLanguageCodes().toSet() }
  val supported: Boolean = Build.VERSION.SDK_INT >= 28 && Process.is64Bit() &&
    Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"
}

internal class VoxModelStore(private val context: Context, private val base: File) {
  private val part = File(base, "vox/model.part.gguf")

  suspend fun install(importUri: Uri?, progress: (Long) -> Unit) {
    check(VoxModel.supported) { context.getString(R.string.vox_unsupported) }
    part.parentFile?.mkdirs()
    try {
      val stream = if (BuildConfig.BUNDLED_VOX) context.assets.open("vox.gguf")
        else context.contentResolver.openInputStream(checkNotNull(importUri))
      checkNotNull(stream).use { input ->
        part.outputStream().use { output -> copyVerified(input, output, progress) }
      }
      currentCoroutineContext().ensureActive()
      check(uniffi.bindings.installVoxModel(base.absolutePath)) { context.getString(R.string.vox_load_failed) }
    } finally {
      part.delete()
    }
  }

  private suspend fun copyVerified(input: InputStream, output: OutputStream, progress: (Long) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var done = 0L
    var last = 0L
    val coroutine = currentCoroutineContext()
    while (true) {
      coroutine.ensureActive()
      val n = input.read(buffer)
      if (n < 0) break
      done += n
      check(done <= VoxModel.bytes) { context.getString(R.string.vox_wrong_file) }
      digest.update(buffer, 0, n)
      output.write(buffer, 0, n)
      if (done - last >= 4 * 1024 * 1024) {
        progress(done)
        last = done
      }
    }
    check(done == VoxModel.bytes && digest.digest().joinToString("") { "%02x".format(it) } == VoxModel.sha256) {
      context.getString(R.string.vox_wrong_file)
    }
    progress(done)
  }

  fun uninstall() {
    check(uniffi.bindings.uninstallVoxModel(base.absolutePath)) { context.getString(R.string.vox_remove_failed) }
  }
}
