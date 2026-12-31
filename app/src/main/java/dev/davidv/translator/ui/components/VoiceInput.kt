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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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

// Consume touch before the Material click handler. Its semantic click remains
// available to screen readers, which cannot hold a pointer on the button.
@Composable
internal fun Modifier.holdToTalk(
  enabled: Boolean,
  onStart: () -> Unit,
  onFinish: () -> Unit,
): Modifier {
  val start by rememberUpdatedState(onStart)
  val finish by rememberUpdatedState(onFinish)
  if (!enabled) return this
  return pointerInput(Unit) {
    awaitEachGesture {
      val down = awaitFirstDown(pass = PointerEventPass.Initial)
      down.consume()
      val release = finish
      start()
      try {
        // Stop on the original finger, even if another finger is still down.
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (change.isConsumed) break
          change.consume()
          if (!change.pressed) break
        }
      } finally {
        release()
      }
    }
  }
}

@Composable
internal fun rememberMicrophoneAccess(): () -> Boolean {
  val context = LocalContext.current
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    // A system dialog ends the original press. Never start from its callback.
    val message = if (granted) R.string.dictation_hold_again else R.string.dictation_needs_microphone
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
  }
  return {
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    if (!granted) permission.launch(Manifest.permission.RECORD_AUDIO)
    granted
  }
}

internal class VoiceInputButton(
  val state: DictationState,
  val onStart: () -> Unit,
  val onFinish: () -> Unit,
) {
  val listening get() = state == DictationState.Listening
  val enabled get() = state != DictationState.Finishing
}

@Composable
internal fun rememberVoiceInputButton(
  voiceInput: VoiceInput,
  input: String,
  from: Language,
): VoiceInputButton {
  val context = LocalContext.current
  val hasAccess = rememberMicrophoneAccess()
  StopListeningWhenGone(voiceInput.onFinish)
  KeepScreenOn(voiceInput.state == DictationState.Listening)
  return VoiceInputButton(
    state = voiceInput.state,
    onStart = {
      val spoken = voiceInput.spoken
      if (spoken == null) {
        Toast.makeText(context, context.getString(R.string.dictation_language_not_installed, from.localizedName()), Toast.LENGTH_LONG).show()
      } else if (hasAccess()) {
        voiceInput.onStart(spoken, input)
      }
    },
    onFinish = voiceInput.onFinish,
  )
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
