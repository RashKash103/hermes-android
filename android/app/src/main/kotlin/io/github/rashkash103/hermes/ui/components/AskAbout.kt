package io.github.rashkash103.hermes.ui.components

import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/** Starts a message about a passage of a reply; null where there's no composer to fill. */
val LocalAskAbout = compositionLocalOf<((String) -> Unit)?> { null }

private object AskAboutKey

/** The message an "Ask about this" starts: the passage as a Markdown quote, then room to ask. */
fun askAboutText(selected: String): String {
  val quoted = selected.trim().take(MAX_QUOTE).lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" }
  return "$quoted\n\n"
}

private const val MAX_QUOTE = 4_000

/**
 * Selectable reply text whose selection menu also offers "Ask about this", which quotes the
 * selection into the composer.
 */
@Composable
fun AskableSelection(content: @Composable () -> Unit) {
  val ask = LocalAskAbout.current
  if (ask == null) {
    SelectionContainer(content = content)
    return
  }
  val selection = rememberSelectionState()
  SelectionContainer(
    state = selection,
    modifier = Modifier.appendTextContextMenuComponents {
      val text = selection.selectedTexts.joinToString("\n") { it.text }
      if (text.isNotBlank()) {
        separator()
        item(AskAboutKey, "Ask about this") {
          ask(askAboutText(text))
          selection.clear()
          close()
        }
      }
    },
    content = content,
  )
}
