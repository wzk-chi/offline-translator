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

import android.content.Context
import android.text.Editable
import android.text.TextUtils
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.launch

class StyledTextFieldFocusController {
  internal var editText: TapWordEditText? = null

  internal fun finishEditing() {
    val target = editText ?: return
    val text = target.editableText
    if (text != null && BaseInputConnection.getComposingSpanStart(text) >= 0) {
      BaseInputConnection.removeComposingSpans(text)
      target.sendDraft()
    }
    if (target.hasFocus()) {
      val imm = target.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
      imm?.hideSoftInputFromWindow(target.windowToken, 0)
      target.clearFocus()
    }
  }

  fun focus() {
    val target = editText ?: return
    target.requestFocus()
    val end = target.text?.length ?: 0
    target.setSelection(end)
    val imm = target.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.showSoftInput(target, 0)
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StyledTextField(
  text: String,
  onValueChange: (String) -> Unit,
  onDictionaryLookup: (String) -> Unit,
  modifier: Modifier = Modifier,
  placeholder: String? = null,
  textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
  focusController: StyledTextFieldFocusController? = null,
  wordTapMode: Boolean = false,
  onWordTap: ((Int) -> Unit)? = null,
  onDraftChange: ((String, Boolean) -> Unit)? = null,
  onPaste: ((String) -> Unit)? = null,
  readOnly: Boolean = false,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val currentText by rememberUpdatedState(text)
  val currentOnValueChange by rememberUpdatedState(onValueChange)
  val currentOnDraftChange by rememberUpdatedState(onDraftChange)
  val currentOnPaste by rememberUpdatedState(onPaste)
  val actionModeCallback =
    remember(onDictionaryLookup) {
      DictionaryActionModeCallback(context, onDictionaryLookup)
    }
  val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
  val hintColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
  val fontSize = textStyle.fontSize.value
  if (readOnly) {
    // A flipped draft remains selectable, with no editor or input connection.
    AndroidView(
      modifier = modifier,
      factory = { DottedUnderlineTextView(it).apply { setTextIsSelectable(true) } },
      update = { view ->
        view.bindSelectableText(text, fontSize, textColor)
        view.wordTapListener = onWordTap
        view.wordTapMode = wordTapMode
        view.customSelectionActionModeCallback = actionModeCallback
        actionModeCallback.setTextView(view)
      },
    )
    return
  }
  val bringIntoViewRequester = remember { BringIntoViewRequester() }
  val scope = rememberCoroutineScope()

  Box(modifier = modifier.bringIntoViewRequester(bringIntoViewRequester)) {
    AndroidView(
      factory = { context ->
        TapWordEditText(context).apply {
          this.contentDescription = context.getString(R.string.a11y_primary_input)
          this.layoutParams =
            ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.WRAP_CONTENT,
            )
          this.gravity = Gravity.START
          this.setText(text)
          this.textSize = fontSize
          this.setTextColor(textColor)
          this.setHintTextColor(hintColor)
          this.hint = placeholder
          this.isEnabled = true
          this.isFocusable = true
          this.isFocusableInTouchMode = true
          this.setTextIsSelectable(true)
          this.customSelectionActionModeCallback = actionModeCallback
          this.customInsertionActionModeCallback = actionModeCallback
          this.wordTapListener = onWordTap
          this.wordTapMode = wordTapMode
          this.draftListener = onDraftChange?.let { { newText, composing -> currentOnDraftChange?.invoke(newText, composing) } }
          this.cursorRectListener = { rect ->
            scope.launch { bringIntoViewRequester.bringIntoView(rect.toComposeRect()) }
          }
          this.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
          this.background = null
          this.setPadding(0, 0, 0, 0)
          this.setOnTouchListener { v, event ->
            if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
              v.parent?.requestDisallowInterceptTouchEvent(true)
              if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
              ) {
                v.parent?.requestDisallowInterceptTouchEvent(false)
              }
            }
            false
          }
          focusController?.editText = this
          actionModeCallback.setTextView(this)
          this.addTextChangedListener(
            object : TextWatcher {
              override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int,
              ) {}

              override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int,
              ) {}

              override fun afterTextChanged(s: Editable?) {
                val paste = currentOnPaste
                if (pasting && paste != null) {
                  paste(s?.toString().orEmpty())
                  return
                }
                if (draftListener != null) {
                  sendDraft()
                  return
                }
                val newText = s?.toString() ?: ""
                if (newText != currentText) {
                  currentOnValueChange(newText)
                }
              }
            },
          )
        }
      },
      onRelease = { editText ->
        editText.draftListener = null
        if (focusController != null && focusController.editText === editText) focusController.editText = null
      },
      update = { editText ->
        if (!TextUtils.equals(editText.text, text)) {
          editText.setSessionText(text)
        }
        editText.textSize = fontSize
        if (editText.currentTextColor != textColor) editText.setTextColor(textColor)
        if (editText.currentHintTextColor != hintColor) editText.setHintTextColor(hintColor)
        if (!TextUtils.equals(editText.hint, placeholder)) editText.hint = placeholder
        editText.customSelectionActionModeCallback = actionModeCallback
        editText.customInsertionActionModeCallback = actionModeCallback
        editText.wordTapListener = onWordTap
        editText.draftListener = onDraftChange?.let { { newText, composing -> currentOnDraftChange?.invoke(newText, composing) } }
        // The setter owns isFocusableInTouchMode / cursor visibility, so leave
        // those to it rather than forcing them back on every recomposition.
        editText.wordTapMode = wordTapMode
        focusController?.editText = editText
        actionModeCallback.setTextView(editText)
      },
    )

    DisposableEffect(lifecycleOwner) {
      val observer =
        LifecycleEventObserver { _, event ->
          when (event) {
            Lifecycle.Event.ON_PAUSE -> {
              val currentFocus = (context as? android.app.Activity)?.currentFocus
              currentFocus?.clearFocus()
            }
            else -> {}
          }
        }
      lifecycleOwner.lifecycle.addObserver(observer)
      onDispose {
        lifecycleOwner.lifecycle.removeObserver(observer)
      }
    }
  }
}

@Preview(showBackground = true)
@Composable
fun StyledTextFieldWeightedPreview() {
  TranslatorTheme {
    Box(modifier = Modifier.fillMaxSize()) {
      StyledTextField(
        text = "very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text. very long text.",
        onValueChange = {},
        onDictionaryLookup = {},
        placeholder = "Enter text",
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}

@Preview(showBackground = true)
@Composable
fun ShortText() {
  TranslatorTheme {
    Box {
      StyledTextField(
        text = "very short text.",
        onValueChange = {},
        onDictionaryLookup = {},
        placeholder = "Enter text",
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}
