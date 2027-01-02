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
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.TextView

/** Selectable output text with single-tap dictionary lookup and tap-to-edit. */
class TranslationTextView
  @JvmOverloads
  constructor(
    context: Context,
    attrs: AttributeSet? = null,
  ) : TextView(context, attrs) {
    var wordTapListener: ((Int) -> Unit)? = null
    var editTapListener: (() -> Unit)? = null

    var wordTapMode: Boolean = false
      set(value) {
        if (field == value) return
        field = value
        // Consume taps ourselves and drop the selection UI while the mode is on.
        isClickable = value
        setTextIsSelectable(!value)
        invalidate()
      }

    private val tapDetector =
      GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
          override fun onSingleTapUp(e: MotionEvent): Boolean {
            val l = layout ?: return false
            val x = e.x - totalPaddingLeft + scrollX
            val y = e.y - totalPaddingTop + scrollY
            val line = l.getLineForVertical(y.toInt())
            wordTapListener?.invoke(l.getOffsetForHorizontal(line, x))
            performClick()
            return true
          }
        },
      )

    private val editDetector =
      GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
          override fun onDown(e: MotionEvent): Boolean = true

          override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (wordTapMode || hasSelection()) return false
            val edit = editTapListener ?: return false
            edit()
            return true
          }
        },
      )

    override fun onTouchEvent(event: MotionEvent): Boolean {
      if (wordTapMode) {
        tapDetector.onTouchEvent(event)
        return true
      }
      if (editTapListener != null) editDetector.onTouchEvent(event)
      return super.onTouchEvent(event)
    }
  }
