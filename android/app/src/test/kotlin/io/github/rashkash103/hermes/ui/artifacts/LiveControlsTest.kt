package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.data.LiveFilter
import io.github.rashkash103.hermes.data.LiveSpec
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveControlsTest {
  @get:Rule val compose = createComposeRule()

  private val spec = LiveSpec(
    300,
    listOf(
      LiveFilter(Dashboard.Field("city", "City", "select", listOf("Oslo", "Lisbon"), false, null), "Oslo"),
      LiveFilter(Dashboard.Field("street", "Street", "text", emptyList(), false, null), ""),
    ),
    null,
  )

  @Test
  fun chipsSayTheFiltersAndTheProblem() {
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        LiveControls(spec, mapOf("city" to "Lisbon"), 100.0, "Its script failed", Instant.ofEpochSecond(400)) {}
      }
    }
    compose.onNodeWithText("City: Lisbon").assertExists()
    compose.onNodeWithTag("live-filter-city").assertIsSelected()
    compose.onNodeWithText("Street").assertExists()
    compose.onNodeWithText("Updated 5m ago").assertExists()
    compose.onNodeWithText("Couldn't refresh: Its script failed").assertExists()
  }

  @Test
  fun applyingSendsEveryFilterAndResetNone() {
    val applied = mutableListOf<Map<String, String>>()
    compose.setContent { HermesTheme(dynamicColor = false) { FilterFields(spec, emptyMap()) { applied += it } } }
    compose.onNodeWithText("Lisbon").performClick()
    compose.onNodeWithText("Street").performTextInput("Rua A")
    compose.onNodeWithTag("live-apply").performClick()
    compose.onNodeWithTag("live-reset").performClick()
    assertEquals(listOf(mapOf("city" to "Lisbon", "street" to "Rua A"), emptyMap()), applied)
  }
}
