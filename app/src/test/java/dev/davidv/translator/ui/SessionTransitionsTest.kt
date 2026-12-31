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

package dev.davidv.translator.ui

import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.LangAvailability
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageAvailabilityEntry
import dev.davidv.translator.LanguageAvailabilityState
import dev.davidv.translator.Script
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.WordWithTaggedEntries
import dev.davidv.translator.prioritize
import dev.davidv.translator.singleScript
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionTransitionsTest {
  private fun lang(code: String) = Language(code, code, code, Script.LATIN, singleScript(Script.LATIN), code)

  private fun word(text: String): WordWithTaggedEntries = WordWithTaggedEntries(text, 0, emptyList(), null, emptyList(), emptyList())

  private val es = lang("es")
  private val fr = lang("fr")

  @Test
  fun switchingRolesKeepsVisibleTextAndDoesNotRecordAnUneditedTranslation() {
    val old = ConversationDraft(text = "stale", composing = true)
    val visible = old.asVisibleInput("Hello")
    assertEquals("Hello", visible.text)
    assertEquals(false, visible.composing)
    assertEquals(false, visible.historyEligible)
    assertEquals("", old.asVisibleInput("").text)
    assertEquals(old.id, old.asVisibleInput("stale").id)
  }

  @Test
  fun languageControlsFollowActiveInputSide() {
    val source = TranslatorMessage.FromLang(es)
    val target = TranslatorMessage.ToLang(fr)
    assertEquals(source, source.forInputSide(ConversationSide.LOWER))
    assertEquals(target, target.forInputSide(ConversationSide.LOWER))
    assertEquals(TranslatorMessage.ToLang(es), source.forInputSide(ConversationSide.UPPER))
    assertEquals(TranslatorMessage.FromLang(fr), target.forInputSide(ConversationSide.UPPER))
    val swap = TranslatorMessage.SwapLanguages
    assertEquals(swap, swap.forInputSide(ConversationSide.UPPER))
  }

  @Test
  fun `a lookup opens the dictionary and a follow-up stacks on it`() {
    val opened = DictionaryState.Closed.pushed(es, word("casa"))
    val followed = opened.pushed(fr, word("maison"))
    assertEquals(DictionaryState.Open(es, word("casa"), emptyList()), opened)
    assertEquals(DictionaryState.Open(fr, word("maison"), listOf(word("casa"))), followed)
    assertEquals(listOf(word("casa"), word("maison")), followed.stack)
  }

  @Test
  fun `popping returns to the previous word and keeps the language`() {
    val state = DictionaryState.Closed.pushed(es, word("casa")).pushed(fr, word("maison"))
    assertEquals(DictionaryState.Open(fr, word("casa"), emptyList()), state.popped())
  }

  @Test
  fun `popping the last word closes the dictionary`() {
    assertEquals(DictionaryState.Closed, DictionaryState.Closed.pushed(es, word("casa")).popped())
    assertEquals(DictionaryState.Closed, DictionaryState.Closed.popped())
  }

  @Test
  fun `playback reports only move a live utterance forward`() {
    val loading = SpeechState.Loading(SpeechTarget.INPUT)
    val playing = SpeechState.Playing(SpeechTarget.INPUT)
    assertEquals(playing, loading.afterPlaybackReport(playing = true))
    assertEquals(SpeechState.Idle, playing.afterPlaybackReport(playing = false))
    // The replaced utterance's stop lands after the new one started loading.
    assertEquals(loading, loading.afterPlaybackReport(playing = false))
    assertEquals(SpeechState.Idle, SpeechState.Idle.afterPlaybackReport(playing = true))
  }

  @Test
  fun `a fresh detection replaces the prior one`() {
    assertEquals(LanguageDetection(fr, 4), refreshedDetection("abcd", fr))
  }

  @Test
  fun `an inconclusive detection clears the prior result for any replacement length`() {
    assertEquals(null, refreshedDetection("abcde", null))
    assertEquals(null, refreshedDetection("abcd", null))
    assertEquals(null, refreshedDetection("abc", null))
  }

  @Test
  fun `blank text drops the detection`() {
    assertEquals(null, refreshedDetection(" ", fr))
  }

  @Test
  fun `same language is reported without asking the engine`() {
    val issue = textDirectionIssue(es, es, LanguageAvailabilityState()) { _, _ -> error("unexpected lookup") }
    assertEquals(TextIssue(TextIssueKind.SameLanguage, es, es), issue)
  }

  @Test
  fun `installed model without the source direction is unsupported`() {
    val state = LanguageAvailabilityState(
      availableLanguages = listOf(
        LanguageAvailabilityEntry(es, LangAvailability(true, false, false, false)),
        LanguageAvailabilityEntry(fr, LangAvailability(true, true, false, false)),
      ),
    )
    assertEquals(
      TextIssue(TextIssueKind.Unsupported, es, fr),
      textDirectionIssue(es, fr, state) { _, _ -> false },
    )
    assertEquals(null, textDirectionIssue(fr, es, state) { _, _ -> true })
  }

  @Test
  fun `missing model can be downloaded`() {
    val state = LanguageAvailabilityState(
      availableLanguages = listOf(
        LanguageAvailabilityEntry(es, LangAvailability(false, false, false, false)),
        LanguageAvailabilityEntry(fr, LangAvailability(true, true, false, false)),
      ),
    )
    assertEquals(
      TextIssue(TextIssueKind.MissingModel, es, fr, es),
      textDirectionIssue(es, fr, state) { _, _ -> false },
    )
    assertEquals(
      TextIssue(TextIssueKind.Unsupported, es, fr),
      textDirectionIssue(es, fr, state) { _, _ -> false }?.withDownloadAvailability(false),
    )
  }

  @Test
  fun `new shares replace previews but protect edited input without a history result`() {
    val preview = ConversationDraft(text = "hello", historyEligible = false)
    val edited = preview.copy(historyEligible = true)
    assertEquals(false, preview.needsReplacementConfirmation(saved = false))
    assertEquals(true, edited.needsReplacementConfirmation(saved = false))
    assertEquals(false, edited.needsReplacementConfirmation(saved = true))
  }

  @Test
  fun `a correction cannot overwrite the earlier draft in the same language`() {
    val cache = DraftCache()
    val side = ConversationSide.LOWER
    val first = ConversationDraft(text = "first")
    val second = ConversationDraft(text = "second")
    cache.save(side, "es", first)
    cache.save(side, "es", second)
    cache.save(side, "es", ConversationDraft())
    assertEquals(null, cache.restore(ConversationSide.UPPER, "es"))
    assertEquals(first, cache.restore(side, "es"))
    assertEquals(second, cache.restore(side, "es"))
    assertEquals(null, cache.restore(side, "es"))
  }

  @Test
  fun languageDownloadShowsActiveTransferBeforeQueueOrFailure() {
    val failed = DownloadStatus.Failed("offline")
    val queued = DownloadStatus.Queued
    val running = DownloadStatus.Running(3, 10)
    assertEquals(running, failed.prioritize(queued).prioritize(running))
    assertEquals(running, running.prioritize(queued).prioritize(failed))
    assertEquals(running, running.prioritize(DownloadStatus.Running(7, 10)))
    assertEquals(queued, failed.prioritize(queued))
    assertEquals(failed, failed.prioritize(null))
  }

  @Test
  fun `dictionary and voice updates do not change the translation models`() {
    fun state(files: LangAvailability) = LanguageAvailabilityState(
      availableLanguages = listOf(LanguageAvailabilityEntry(es, files)),
    )
    val files = LangAvailability(true, true, false, false)
    assertEquals(
      state(files).translationFiles(es),
      state(files.copy(dictionaryFiles = true, ttsFiles = true)).translationFiles(es),
    )
  }

  @Test
  fun `translated document names carry the pair and a safe base name`() {
    assertEquals("my_report.es-fr.pdf", translatedDocumentFileName("my report!.pdf", es, fr))
    assertEquals("document.es-fr.txt", translatedDocumentFileName("???", es, fr))
  }
}
