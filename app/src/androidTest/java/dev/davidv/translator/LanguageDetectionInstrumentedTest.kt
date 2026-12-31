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

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.davidv.translator.ui.TranslatorViewModel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguageDetectionInstrumentedTest {
  @get:Rule
  val composeTestRule = createAndroidComposeRule<MainActivity>()

  @Test
  fun explicitItalianWithoutModelShowsDownloadInResultCard() {
    TestUtils.setupLanguagesForApp()
    val activity = composeTestRule.activity
    val app = activity.application as TranslatorApplication
    app.catalogRepository.refresh()
    val vm = composeTestRule.runOnIdle { ViewModelProvider(activity)[TranslatorViewModel::class.java] }
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      vm.translation.selection.value is MainSelection.Ready
    }
    val italian = checkNotNull(vm.languageStateManager.languageByCode("it"))
    val expected = activity.getString(R.string.text_missing_model, italian.localizedName())
    composeTestRule.runOnIdle {
      vm.handleMessage(TranslatorMessage.FromLang(italian))
    }
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val field = checkNotNull(device.wait(Until.findObject(By.desc(activity.getString(R.string.a11y_primary_input))), 5000))
    field.click()
    field.text = "Buongiorno, come stai? Oggi vorrei andare al mercato."
    composeTestRule.waitUntil(timeoutMillis = 5000) {
      composeTestRule.onAllNodes(hasText(expected), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText(expected, useUnmergedTree = true).assertIsDisplayed()
    composeTestRule.onNodeWithText(activity.getString(R.string.text_download), useUnmergedTree = true).assertIsDisplayed()
  }
}
