package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationHistoryTest {
  private fun entry(id: Int, favorite: Boolean = false) =
    TranslationHistoryEntry(id.toString(), "en", "es", "hello", "hola", 1L, 1L, favorite)

  @Test
  fun editingAnExistingDraftMovesItToTheFrontOnlyOnce() {
    val history = listOf(entry(1), entry(2), entry(3))
    val changed = entry(2).copy(targetText = "buenas")
    assertEquals(listOf(changed, entry(1), entry(3)), history.withNewest(changed))
  }

  @Test
  fun favoritesSurvivePruningAndRejoinTheLimitWhenUnstarred() {
    val oldFavorite = entry(201, favorite = true)
    val history = (1..200).map { entry(it) } + oldFavorite
    val updated = history.withNewest(entry(0))
    assertEquals(201, updated.size)
    assertEquals(oldFavorite, updated.last())
    assertEquals(entry(199), updated[199])
    assertEquals(updated.dropLast(1), updated.toggleFavoriteById("201"))
    assertEquals(updated, updated.toggleFavoriteById("missing"))
    assertEquals(history, history.toggleFavoriteById("1").toggleFavoriteById("1"))
  }
}
