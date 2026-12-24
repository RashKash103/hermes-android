package io.github.rashkash103.hermes.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.PullRequest
import io.github.rashkash103.hermes.data.PullRequests

/** Where pull request cards read from; null (previews, tests) draws none. */
val LocalPullRequests = staticCompositionLocalOf<PullRequests?> { null }

/** A card for each GitHub pull request [text] links to, once the reply is whole. */
@Composable
fun PullRequestCards(text: String, modifier: Modifier = Modifier) {
  val source = LocalPullRequests.current ?: return
  val links = remember(text) { PullRequest.linksIn(text) }
  if (links.isEmpty()) return
  Column(modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    links.forEach { url ->
      var result by remember(url) { mutableStateOf(source.peek(url)) }
      LaunchedEffect(url) { result = source.load(url) }
      result?.fold(
        onSuccess = { PullRequestCard(it) },
        // A pull request Hermes can't read stays a plain link in the text: no card.
        onFailure = {},
      ) ?: PullRequestLoading()
    }
  }
}

@Composable
private fun PullRequestLoading() {
  Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      LoadingIndicator(Modifier.size(24.dp))
      Text("Reading the pull request…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** A pull request: its state, title, where it is and who opened it, its size and its checks. Tapping opens it. */
@Composable
fun PullRequestCard(pr: PullRequest, modifier: Modifier = Modifier) {
  val uri = LocalUriHandler.current
  val colors = MaterialTheme.colorScheme
  val (label, tint) = when (pr.state) {
    "merged" -> "Merged" to colors.tertiary
    "closed" -> "Closed" to colors.error
    "draft" -> "Draft" to colors.outline
    else -> "Open" to colors.primary
  }
  Surface(
    shape = MaterialTheme.shapes.large,
    color = colors.surfaceContainer,
    modifier = modifier.fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = "Open on GitHub") { runCatching { uri.openUri(pr.url) } }
      .testTag("pull-request-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_alt_route), null, Modifier.size(18.dp), tint = tint)
        Text(label, style = MaterialTheme.typography.labelLarge, color = tint, fontWeight = FontWeight.SemiBold)
        Text("${pr.repo} #${pr.number}", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
      }
      Text(pr.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
      Text(
        listOfNotNull(
          pr.author.takeIf { it.isNotBlank() }?.let { "by $it" },
          "${pr.files} file" + (if (pr.files == 1) "" else "s"),
          pr.comments.takeIf { it > 0 }?.let { "$it comment" + if (it == 1) "" else "s" },
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
      )
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("+${pr.additions}", style = MaterialTheme.typography.labelMedium, color = Color(0xFF1A7F37))
        Text("−${pr.deletions}", style = MaterialTheme.typography.labelMedium, color = colors.error)
        pr.checks?.takeIf { it.total > 0 }?.let { c -> Checks(c) }
      }
    }
  }
}

@Composable
private fun Checks(c: PullRequest.Checks) {
  val colors = MaterialTheme.colorScheme
  val (icon, text, tint) = when {
    c.failed > 0 -> Triple(R.drawable.ic_error, "${c.failed} of ${c.total} checks failed", colors.error)
    c.running > 0 -> Triple(R.drawable.ic_pending, "${c.running} of ${c.total} checks running", colors.onSurfaceVariant)
    else -> Triple(R.drawable.ic_check_circle, "All ${c.total} checks passed", colors.primary)
  }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("pull-request-checks")) {
    Icon(painterResource(icon), null, Modifier.size(16.dp), tint = tint)
    Text(text, style = MaterialTheme.typography.labelMedium, color = tint)
  }
}
