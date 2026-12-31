package dev.davidv.translator

import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.davidv.translator.ui.components.holdToTalk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HoldToTalkTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun pressStartsImmediatelyAndReleaseFinishesOnceAcrossRecomposition() {
    val events = mutableListOf<String>()
    compose.setContent {
      var recording by remember { mutableStateOf(false) }
      IconButton(
        modifier = Modifier.testTag("mic").size(if (recording) 52.dp else 48.dp)
          .holdToTalk(
            enabled = true,
            onStart = { events.add("start"); recording = true },
            onFinish = { events.add("finish"); recording = false },
          ),
        onClick = { events.add("click") },
      ) {}
    }
    val mic = compose.onNodeWithTag("mic")
    mic.performTouchInput { down(center) }
    compose.runOnIdle { assertEquals(listOf("start"), events) }
    mic.performTouchInput { up() }
    compose.runOnIdle { assertEquals(listOf("start", "finish"), events) }
    mic.performTouchInput {
      down(center)
      cancel()
    }
    compose.runOnIdle { assertEquals(listOf("start", "finish", "start", "finish"), events) }
  }
}
