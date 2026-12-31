package dev.davidv.translator.ui

import android.util.Log
import dev.davidv.translator.HistoryTranslation
import dev.davidv.translator.TranslationHistoryStore
import dev.davidv.translator.TranslatorMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.SerializationException

enum class ConversationSide { LOWER, UPPER }

// Camera and image controls name the actual input and output, while the home
// selection always stores lower and upper languages in that order.
internal fun TranslatorMessage.forInputSide(side: ConversationSide): TranslatorMessage =
  if (side == ConversationSide.LOWER) this else when (this) {
    is TranslatorMessage.FromLang -> TranslatorMessage.ToLang(language)
    is TranslatorMessage.ToLang -> TranslatorMessage.FromLang(language)
    else -> this
  }

internal data class ConversationDraft(
  val text: String = "",
  val id: String = UUID.randomUUID().toString(),
  val revision: Long = 0,
  val composing: Boolean = false,
  val historyEligible: Boolean = true,
)

// A tap promotes exactly the visible translation, never an older draft for that language.
// A promoted result becomes eligible for history only after a real edit.
internal fun ConversationDraft.asVisibleInput(visible: String): ConversationDraft =
  if (text == visible) copy(composing = false) else ConversationDraft(text = visible, historyEligible = false)

// A correction can bring a second draft into a language that already has one.
internal class DraftCache {
  private val drafts = mutableMapOf<Pair<ConversationSide, String>, ArrayDeque<ConversationDraft>>()

  fun save(side: ConversationSide, code: String, draft: ConversationDraft) {
    if (draft.text.isBlank()) return
    val queue = drafts.getOrPut(side to code) { ArrayDeque() }
    queue.removeAll { it.id == draft.id }
    queue.addLast(draft.copy(composing = false))
  }

  fun restore(side: ConversationSide, code: String): ConversationDraft? =
    drafts[side to code]?.removeFirstOrNull()
}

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

  private data class Write(val translation: HistoryTranslation, val revision: Long)

  private val writes = Channel<Write>(Channel.UNLIMITED)
  private val saved = linkedMapOf<String, Long>()
  fun isSaved(draft: ConversationDraft): Boolean = saved[draft.id] == draft.revision
  private val previousIds = mutableMapOf<RecordKey, String>()
  private var pending: Write? = null
  private var timer: Job? = null

  init {
    scope.launch {
      for ((result, revision) in writes) {
        val key = RecordKey(result.draftId, result.fromCode, result.toCode)
        try {
          previousIds[key] = store.save(result, previousIds[key])
          saved[result.draftId] = revision
          if (saved.size > 400) saved.remove(saved.keys.first())
          if (previousIds.size > 400) previousIds.remove(previousIds.keys.first())
        } catch (e: IOException) {
          Log.w("TranslationHistory", "Could not save translation history")
        } catch (e: SerializationException) {
          Log.w("TranslationHistory", "Could not read translation history")
        }
      }
    }
  }

  fun schedule(result: HistoryTranslation, revision: Long, isCurrent: () -> Boolean) {
    cancel()
    pending = Write(result, revision)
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
