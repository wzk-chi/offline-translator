package dev.davidv.translator

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class TranslationHistoryEntry(
  val id: String,
  val fromCode: String,
  val toCode: String,
  val sourceText: String,
  val targetText: String,
  val createdAt: Long,
  val updatedAt: Long,
  val favorite: Boolean = false,
)

data class HistoryTranslation(
  val draftId: String,
  val fromCode: String,
  val toCode: String,
  val sourceText: String,
  val targetText: String,
  // Capture completion time before the recorder delays/coalesces disk writes.
  val translatedAt: Long = System.currentTimeMillis(),
)

class TranslationHistoryStore(context: Context) {
  private val storage =
    PreferenceDataStoreFactory.create {
      File(context.applicationContext.noBackupFilesDir, "translation_history.preferences_pb")
    }
  private val historyKey = stringPreferencesKey("translations_v1")
  private val json = Json { ignoreUnknownKeys = true }
  val entries: Flow<List<TranslationHistoryEntry>> =
    storage.data.map { decode(it[historyKey]) }.flowOn(Dispatchers.Default)

  suspend fun save(result: HistoryTranslation, previousId: String?): String = withContext(Dispatchers.Default) {
    var savedId: String? = null
    storage.edit { preferences ->
      val entries = decode(preferences[historyKey])
      val previous = previousId?.let { id -> entries.find { it.id == id } }
      if (previous != null && previous.sourceText == result.sourceText && previous.targetText == result.targetText) {
        savedId = previous.id
        return@edit
      }
      val existing = previous?.takeUnless { it.favorite }
      val now = result.translatedAt
      val entry =
        TranslationHistoryEntry(
          id = existing?.id ?: UUID.randomUUID().toString(),
          fromCode = result.fromCode,
          toCode = result.toCode,
          sourceText = result.sourceText,
          targetText = result.targetText,
          createdAt = existing?.createdAt ?: now,
          updatedAt = now,
        )
      val updated = entries.withNewest(entry)
      preferences[historyKey] = json.encodeToString(updated)
      savedId = entry.id
    }
    checkNotNull(savedId)
  }

  suspend fun toggleFavorite(id: String): Unit = withContext(Dispatchers.Default) {
    storage.edit { preferences ->
      val entries = decode(preferences[historyKey])
      val updated = entries.toggleFavoriteById(id)
      if (updated !== entries) preferences[historyKey] = json.encodeToString(updated)
    }
    Unit
  }

  private fun decode(value: String?): List<TranslationHistoryEntry> =
    value?.let { json.decodeFromString<List<TranslationHistoryEntry>>(it) }.orEmpty()
}

// Keep favorites in chronological order without counting them against the ordinary entry limit.
private const val HISTORY_LIMIT = 200

internal fun List<TranslationHistoryEntry>.withNewest(entry: TranslationHistoryEntry): List<TranslationHistoryEntry> =
  buildList {
    add(entry)
    var remaining = if (entry.favorite) HISTORY_LIMIT else HISTORY_LIMIT - 1
    for (item in this@withNewest) {
      if (item.id == entry.id) continue
      if (item.favorite || remaining > 0) {
        add(item)
        if (!item.favorite) remaining--
      }
    }
  }

internal fun List<TranslationHistoryEntry>.toggleFavoriteById(id: String): List<TranslationHistoryEntry> {
  val index = indexOfFirst { it.id == id }
  if (index < 0) return this
  val updated = toMutableList()
  val entry = updated[index]
  updated[index] = entry.copy(favorite = !entry.favorite)
  if (entry.favorite) {
    var ordinary = 0
    updated.removeAll { !it.favorite && ++ordinary > HISTORY_LIMIT }
  }
  return updated
}
