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

import uniffi.translator_core.InstalledTtsPack
import kotlin.math.roundToInt

data class VoiceOverride(
  val packId: String?,
  val voiceName: String,
)

private const val OVERRIDE_SEPARATOR = "|"

fun encodeVoiceOverride(
  packId: String,
  voiceName: String,
): String = "$packId$OVERRIDE_SEPARATOR$voiceName"

fun parseVoiceOverride(raw: String?): VoiceOverride? {
  if (raw.isNullOrBlank()) return null
  val sepIndex = raw.indexOf(OVERRIDE_SEPARATOR)
  return if (sepIndex < 0) {
    VoiceOverride(packId = null, voiceName = raw)
  } else {
    VoiceOverride(
      packId = raw.substring(0, sepIndex).takeIf(String::isNotBlank),
      voiceName = raw.substring(sepIndex + 1),
    )
  }
}

internal fun selectedVoiceName(packs: List<InstalledTtsPack>, rawOverride: String?): String? {
  val preferred = parseVoiceOverride(rawOverride)?.voiceName
  if (preferred != null && packs.any { pack -> pack.voices.any { it.name == preferred } }) return preferred
  return packs.firstOrNull()?.voices?.firstOrNull()?.name
}

internal fun AppSettings.playbackSpeedFor(code: String, voiceName: String?): Float =
  voiceName?.let { ttsPlaybackSpeedOverrides["$code:$it"] } ?: ttsPlaybackSpeed

internal fun AppSettings.withPlaybackSpeed(code: String, voiceName: String?, speed: Float): AppSettings {
  val value = (speed.coerceIn(0.5f, 2.0f) * 10f).roundToInt() / 10f
  if (voiceName == null) return copy(ttsPlaybackSpeed = value)
  return copy(ttsPlaybackSpeedOverrides = ttsPlaybackSpeedOverrides + ("$code:$voiceName" to value))
}

internal fun AppSettings.withVoice(code: String, packId: String, voiceName: String): AppSettings =
  copy(ttsVoiceOverrides = ttsVoiceOverrides + (code to encodeVoiceOverride(packId, voiceName)))
