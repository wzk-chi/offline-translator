package dev.davidv.translator

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.ui.components.FlippedText
import dev.davidv.translator.ui.components.StyledTextField
import dev.davidv.translator.ui.components.StyledTextFieldFocusController
import dev.davidv.translator.ui.components.TranslationField
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class FlippedCardInputTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun flippedTranslationRetainsSpeechAndCopyAndHidesEditingTools() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    compose.setContent {
      TranslatorTheme {
        TranslationField(
          text = TranslatedText("Hello", null, source = "Hola"),
          flippedHint = "Hold the microphone",
          dictionaryAvailable = true,
          speakerAvailable = true,
        )
      }
    }
    compose.onNodeWithText("Hold the microphone").assertIsDisplayed()
    compose.onNodeWithContentDescription(context.getString(R.string.a11y_speak_translation)).assertIsDisplayed()
    compose.onNodeWithContentDescription(context.getString(R.string.a11y_copy_translation)).assertIsDisplayed()
    compose.onNodeWithContentDescription(context.getString(R.string.a11y_dictionary_mode_off)).assertDoesNotExist()
    compose.onNodeWithContentDescription(context.getString(R.string.a11y_alternatives_mode_off)).assertDoesNotExist()
  }

  @Test
  fun flippingRemovesOnlyUpperEditorAndRestoresItsDraft() {
    val flipped = mutableStateOf(false)
    val upper = StyledTextFieldFocusController()
    val lower = StyledTextFieldFocusController()
    compose.setContent {
      Column {
        Box(Modifier.weight(1f)) {
          if (flipped.value) FlippedText("draft", "Hold the microphone", MaterialTheme.typography.bodyLarge)
          else StyledTextField("draft", {}, {}, focusController = upper)
        }
        StyledTextField("other", {}, {}, focusController = lower)
      }
    }
    compose.runOnIdle {
      assertNotNull(upper.editText)
      flipped.value = true
    }
    compose.onNodeWithText("Hold the microphone").assertIsDisplayed()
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
