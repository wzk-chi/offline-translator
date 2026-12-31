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

package dev.davidv.translator

import java.text.Collator
import java.util.Locale

data class Language(
  val code: String,
  val displayName: String,
  val shortDisplayName: String,
  val script: Script,
  val writingSystem: WritingSystem,
  val dictionaryCode: String,
) {
  val isEnglish: Boolean get() = code == "en"

  override fun equals(other: Any?): Boolean = other is Language && code == other.code

  override fun hashCode(): Int = code.hashCode()

  override fun toString(): String = "Language($code)"
}

private fun Language.cldrTag(): String =
  when (code) {
    "zh" -> "zh-Hans"
    "zh_hant" -> "zh-Hant"
    else -> code
  }

fun Language.localizedName(locale: Locale = Locale.getDefault()): String = displayNameIn(locale)

// Name of the language in the language itself.
fun Language.nativeName(): String = displayNameIn(null)

private fun Language.displayNameIn(displayLocale: Locale?): String {
  val tag = cldrTag()
  val language = Locale.forLanguageTag(tag)
  val locale = displayLocale ?: language
  val raw = language.getDisplayName(locale)
  // CLDR echoes an unknown subtag and lowercases names in some locales.
  val name = if (raw.isBlank() || raw.equals(tag, ignoreCase = true)) displayName else raw
  return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
}

fun languageNameComparator(locale: Locale = Locale.getDefault()): Comparator<String> {
  val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
  return Comparator { a, b -> collator.compare(a, b) }
}

internal data class LanguageMenuItem(val language: Language, val name: String, val favorite: Boolean)

// Resolve each localized name once, outside the sort comparator.
internal fun languageMenuItems(
  languages: List<Language>,
  metadata: Map<Language, LanguageMetadata>,
  locale: Locale = Locale.getDefault(),
): List<LanguageMenuItem> =
  languages.map { LanguageMenuItem(it, it.localizedName(locale), metadata[it]?.favorite == true) }
    .sortedWith(compareByDescending<LanguageMenuItem> { it.favorite }.thenBy(languageNameComparator(locale)) { it.name })
