package dev.davidv.translator

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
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
)

class TranslationHistoryStore(context: Context) {
  private val storage =
    PreferenceDataStoreFactory.create {
      File(context.applicationContext.noBackupFilesDir, "translation_history.preferences_pb")
    }
  private val historyKey = stringPreferencesKey("translations_v1")
  private val json = Json { ignoreUnknownKeys = true }
  val entries: Flow<List<TranslationHistoryEntry>> = storage.data.map { decode(it[historyKey]) }

  suspend fun save(result: HistoryTranslation, previousId: String?): String {
    var savedId: String? = null
    storage.edit { preferences ->
      val entries = decode(preferences[historyKey])
      val previous = entries.find { it.id == previousId }
      if (previous != null && previous.sourceText == result.sourceText && previous.targetText == result.targetText) {
        savedId = previous.id
        return@edit
      }
      val existing = previous?.takeUnless { it.favorite }
      val now = System.currentTimeMillis()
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
      val updated = limitOrdinaryEntries(listOf(entry) + entries.filterNot { it.id == entry.id })
      preferences[historyKey] = json.encodeToString(updated)
      savedId = entry.id
    }
    return checkNotNull(savedId)
  }

  suspend fun toggleFavorite(id: String) {
    storage.edit { preferences ->
      val entries = decode(preferences[historyKey])
      val updated = entries.map { if (it.id == id) it.copy(favorite = !it.favorite) else it }
      preferences[historyKey] = json.encodeToString(limitOrdinaryEntries(updated))
    }
  }

  private fun decode(value: String?): List<TranslationHistoryEntry> =
    value?.let { json.decodeFromString<List<TranslationHistoryEntry>>(it) }.orEmpty()

  private fun limitOrdinaryEntries(entries: List<TranslationHistoryEntry>): List<TranslationHistoryEntry> {
    var ordinaryCount = 0
    return entries.filter { it.favorite || ordinaryCount++ < 200 }
  }
}
