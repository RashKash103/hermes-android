package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseSheetTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val dashboard = Dashboard.parse(
    """{"sections":[
      {"type":"gallery","items":[
        {"title":"Fallout Season 3","subtitle":"TV · Prime Video","badge":"Summer 2027","details":"The wasteland again.",
         "links":[{"label":"Request it","url":"https://requests.example.net/tv/1"}]},
        {"title":"Spyro","date":"2027-04-02","url":"https://example.com/spyro"}]},
      {"type":"calendar","month":"2027-01","events":[{"date":"2027-01-14","title":"Fallout Season 3"}]}
    ]}""",
  )!!

  @Test
  fun tilesAndDaysOpenWhatTheyKnow() {
    val opened = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        androidx.compose.runtime.CompositionLocalProvider(
          LocalUriHandler provides object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
          },
        ) { DashboardView(dashboard, today = LocalDate.of(2027, 1, 10)) }
      }
    }
    // A tile with only a link opens it.
    compose.onNodeWithText("Spyro").performClick()
    assertEquals(listOf("https://example.com/spyro"), opened)

    // One with details opens a sheet, its links named with their hosts.
    // The tile, not the calendar day of the same name below it.
    compose.onAllNodesWithText("Fallout Season 3")[0].performClick()
    compose.onNodeWithTag("dashboard-detail").assertExists()
    compose.onNodeWithText("The wasteland again.").assertExists()
    compose.onNodeWithText("requests.example.net").assertExists()
    compose.onNodeWithText("Request it").performClick()
    assertEquals("https://requests.example.net/tv/1", opened.last())
  }

  @Test
  fun aCalendarDayBorrowsItsTilesDetails() {
    compose.setContent {
      HermesTheme(dynamicColor = false) { DashboardView(dashboard, today = LocalDate.of(2027, 1, 10)) }
    }
    compose.onNodeWithTag("agenda-row").performClick()
    compose.onNodeWithTag("dashboard-detail").assertExists()
    compose.onNodeWithText("The wasteland again.").assertExists()
  }
}
