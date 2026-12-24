package dev.davidv.translator.ui

import android.util.Log
import dev.davidv.translator.HistoryTranslation
import dev.davidv.translator.TranslationHistoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.SerializationException

enum class ConversationSide { LOWER, UPPER }

internal data class ConversationDraft(
  val text: String = "",
  val id: String = UUID.randomUUID().toString(),
  val revision: Long = 0,
  val composing: Boolean = false,
  val historyEligible: Boolean = true,
)

data class ConversationSpeechRequest internal constructor(
  val side: ConversationSide,
  val fromCode: String,
  val toCode: String,
  internal val draftId: String,
  internal val revision: Long,
  internal val sessionVersion: Long,
)

internal class ConversationHistoryRecorder(
  private val scope: CoroutineScope,
  private val store: TranslationHistoryStore,
) {
  private data class RecordKey(val draftId: String, val fromCode: String, val toCode: String)

  private val writes = Channel<HistoryTranslation>(Channel.UNLIMITED)
  private val previousIds = mutableMapOf<RecordKey, String>()
  private var pending: HistoryTranslation? = null
  private var timer: Job? = null

  init {
    scope.launch {
      for (result in writes) {
        val key = RecordKey(result.draftId, result.fromCode, result.toCode)
        try {
          previousIds[key] = store.save(result, previousIds[key])
          if (previousIds.size > 400) previousIds.remove(previousIds.keys.first())
        } catch (e: IOException) {
          Log.w("TranslationHistory", "Could not save translation history")
        } catch (e: SerializationException) {
          Log.w("TranslationHistory", "Could not read translation history")
        }
      }
    }
  }

  fun schedule(result: HistoryTranslation, isCurrent: () -> Boolean) {
    cancel()
    pending = result
    timer =
      scope.launch {
        delay(900)
        if (isCurrent()) flush()
      }
  }

  fun flush() {
    pending?.let { writes.trySend(it) }
    cancel()
  }

  fun cancel() {
    timer?.cancel()
    timer = null
    pending = null
  }
}
