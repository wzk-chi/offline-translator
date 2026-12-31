package dev.davidv.translator

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import dev.davidv.translator.ui.components.StyledTextField
import dev.davidv.translator.ui.components.StyledTextFieldFocusController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class FlippedCardInputTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun flippingRemovesOnlyUpperEditorAndRestoresItsDraft() {
    val flipped = mutableStateOf(false)
    val upper = StyledTextFieldFocusController()
    val lower = StyledTextFieldFocusController()
    compose.setContent {
      Column {
        StyledTextField("draft", {}, {}, focusController = upper, readOnly = flipped.value)
        StyledTextField("other", {}, {}, focusController = lower)
      }
    }
    compose.runOnIdle {
      assertNotNull(upper.editText)
      flipped.value = true
    }
    compose.runOnIdle {
      assertNull(upper.editText)
      assertEquals("other", lower.editText?.text?.toString())
      flipped.value = false
    }
    compose.runOnIdle {
      assertEquals("draft", upper.editText?.text?.toString())
    }
  }
}
