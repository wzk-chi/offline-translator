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

package dev.davidv.translator.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.davidv.translator.localizedName
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.SpokenLanguage
import dev.davidv.translator.ui.DictationState

class VoiceInput(
  val spoken: SpokenLanguage?,
  val state: DictationState,
  val onStart: (SpokenLanguage, String) -> Unit,
  val onFinish: () -> Unit,
) {
  companion object {
    val NONE = VoiceInput(spoken = null, DictationState.Idle, { _, _ -> }, {})
  }
}

class VoiceInputButton(
  val listening: Boolean,
  val onClick: () -> Unit,
)

@Composable
fun rememberVoiceInputButton(
  voiceInput: VoiceInput,
  input: String,
  from: Language,
): VoiceInputButton? {
  val context = LocalContext.current
  val listening = voiceInput.state != DictationState.Idle

  val requestMicrophone =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      if (granted) {
        // The model can be gone by the time the permission is granted.
        voiceInput.spoken?.let { voiceInput.onStart(it, input) }
      } else {
        Toast.makeText(context, context.getString(R.string.dictation_needs_microphone), Toast.LENGTH_LONG).show()
      }
    }

  StopListeningWhenGone(voiceInput.onFinish)
  KeepScreenOn(listening)

  if (listening) return VoiceInputButton(listening = true, onClick = voiceInput.onFinish)
  val spoken = voiceInput.spoken ?: return VoiceInputButton(listening = false) {
    Toast.makeText(context, context.getString(R.string.dictation_language_not_installed, from.localizedName()), Toast.LENGTH_LONG).show()
  }
  return VoiceInputButton(listening = false) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      voiceInput.onStart(spoken, input)
    } else {
      requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }
  }
}

@Composable
internal fun StopListeningWhenGone(onFinish: () -> Unit) {
  val currentOnFinish by rememberUpdatedState(onFinish)
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) { currentOnFinish() }
  DisposableEffect(Unit) {
    onDispose { currentOnFinish() }
  }
}

@Composable
internal fun KeepScreenOn(enabled: Boolean) {
  val view = LocalView.current
  DisposableEffect(view, enabled) {
    view.keepScreenOn = enabled
    onDispose { view.keepScreenOn = false }
  }
}
