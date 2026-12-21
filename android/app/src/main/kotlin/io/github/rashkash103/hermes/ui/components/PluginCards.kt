package io.github.rashkash103.hermes.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.rememberMarkdownState
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.TranscriptItem
import kotlinx.serialization.json.JsonObject

/**
 * Native renderers for plugin card directives, by name. A card whose directive isn't here shows its
 * text, as the desktop does (docs/spikes/events.md §2.8). A renderer gets the directive's attrs and
 * the plugin's live session events, keyed "plugin_id.event".
 */
typealias DirectiveRenderer = @Composable (card: TranscriptItem.PluginCard, state: Map<String, JsonObject>, modifier: Modifier) -> Unit

object Directives {
  /** Card-only renderers that read the plugin's live state. Reply directives (preview and the rest) are ReplyDirective's. */
  val renderers: Map<String, DirectiveRenderer> = emptyMap()
}

@Composable
fun PluginCardView(item: TranscriptItem.PluginCard, state: Map<String, JsonObject>, modifier: Modifier = Modifier, ctx: DirectiveContext = DirectiveContext()) {
  val renderer = item.directive?.let { Directives.renderers[it] }
  val name = item.directive
  when {
    renderer != null -> renderer(item, state, modifier)
    // The directives a reply can hold draw the same way on a card, under its text.
    name != null && name in io.github.rashkash103.hermes.ui.artifacts.TranscriptDirectives.NAMES -> Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
      if (item.text.isNotBlank()) TextPluginCard(item, Modifier)
      ReplyDirective(io.github.rashkash103.hermes.ui.artifacts.TranscriptDirective(name, item.attrs, "::$name"), ctx)
    }
    else -> TextPluginCard(item, modifier)
  }
}

@Composable
private fun TextPluginCard(item: TranscriptItem.PluginCard, modifier: Modifier) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().testTag("plugin-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_extension), null, Modifier.size(18.dp))
        Text(humanize(item.pluginId), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp))
      }
      val md = rememberMarkdownState(item.text, retainState = true, immediate = true)
      SelectionContainer { Markdown(md) }
    }
  }
}
