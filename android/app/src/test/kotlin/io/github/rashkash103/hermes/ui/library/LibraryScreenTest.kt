package io.github.rashkash103.hermes.ui.library

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.data.ArtifactSummary
import io.github.rashkash103.hermes.data.PinRepository
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val now = Instant.parse("2026-12-19T17:00:00Z")
  private fun a(id: String, title: String, kind: ArtifactKind) =
    ArtifactSummary(id, PinRepository.refOf("tool:$id"), title, kind, 1, now.minusSeconds(3600))

  @Test
  fun filtersByKindAndCountsPins() {
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        LibraryScreen(
          LibraryUiState(
            artifacts = listOf(a("releases", "Releases", ArtifactKind.Dashboard), a("plan", "Garden plan", ArtifactKind.Markdown)),
            pinned = setOf(PinRepository.refOf("tool:releases")),
          ),
          onRefresh = {},
          onTogglePin = {},
          now = now,
        )
      }
    }
    compose.onNodeWithText("2 artifacts, 1 pinned").assertExists()
    compose.onNodeWithTag("library-kind-Document").performClick()
    compose.onNodeWithText("Garden plan").assertExists()
    compose.onNodeWithText("Releases").assertDoesNotExist()
  }

  @Test
  fun aCardsMenuArchivesAndDeletesAndArchivedOnesHaveTheirOwnView() {
    val did = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        LibraryScreen(
          LibraryUiState(
            artifacts = listOf(a("releases", "Releases", ArtifactKind.Dashboard), a("plan", "Garden plan", ArtifactKind.Markdown).copy(archived = true)),
          ),
          onRefresh = {},
          onTogglePin = {},
          now = now,
          actions = LibraryActions({ did += "archive ${it.id}" }, { did += "restore ${it.id}" }, { did += "delete ${it.id}" }),
        )
      }
    }
    compose.onNodeWithText("Garden plan").assertDoesNotExist()
    compose.onNodeWithTag("library-menu-releases").performClick()
    compose.onNodeWithText("Archive").performClick()
    // Deleting asks first.
    compose.onNodeWithTag("library-menu-releases").performClick()
    compose.onNodeWithText("Delete").performClick()
    compose.runOnIdle { org.junit.Assert.assertEquals(listOf("archive releases"), did) }
    compose.onNodeWithTag("library-delete-confirm").performClick()
    compose.onNodeWithTag("library-archived").performClick()
    compose.onNodeWithText("Releases").assertDoesNotExist()
    compose.onNodeWithTag("library-menu-plan").performClick()
    compose.onNodeWithText("Restore").performClick()
    compose.runOnIdle { org.junit.Assert.assertEquals(listOf("archive releases", "delete releases", "restore plan"), did) }
  }

  @Test
  fun anEmptyLibrarySaysWhatGoesThereOrWhatWentWrong() {
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        LibraryScreen(LibraryUiState(artifacts = emptyList(), error = "Hermes needs the newer hermes-android plugin to list artifacts."), onRefresh = {}, onTogglePin = {})
      }
    }
    compose.onNodeWithText("Hermes needs the newer hermes-android plugin to list artifacts.").assertExists()
  }
}
