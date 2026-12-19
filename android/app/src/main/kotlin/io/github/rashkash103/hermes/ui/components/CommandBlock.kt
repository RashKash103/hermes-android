package io.github.rashkash103.hermes.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.ui.theme.CodeStyle

/** More lines than this get line numbers. */
private const val NUMBER_AFTER = 3

/**
 * A shell command laid out to read: one step per line at its top-level `&&`, `||` and `;`, each
 * line keeping its operator, so the text is still the same command. Line numbers sit in their own
 * column, outside the selection, so a copy is the command alone.
 */
@Composable
fun CommandBlock(command: String, modifier: Modifier = Modifier) {
  val lines = remember(command) { commandLines(command) }
  val style = MaterialTheme.typography.bodyMedium.merge(CodeStyle)
  Row(modifier.horizontalScroll(rememberScrollState()).padding(12.dp).testTag("command-block")) {
    if (lines.size > NUMBER_AFTER) {
      DisableSelection {
        Column(Modifier.padding(end = 12.dp), horizontalAlignment = Alignment.End) {
          lines.indices.forEach {
            Text("${it + 1}", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
          }
        }
      }
    }
    SelectionContainer {
      Column(verticalArrangement = Arrangement.Top) {
        lines.forEachIndexed { i, line ->
          // Continuation lines are indented, as a shell script would be.
          Text(if (i == 0) line else "  $line", style = style, softWrap = false)
        }
      }
    }
  }
}

/**
 * [command] split after each top-level `&&`, `||` and `;` and at its own line breaks, never inside
 * quotes, escapes, `$(…)`, backticks or parentheses. Lines are trimmed and keep their operator.
 */
fun commandLines(command: String): List<String> {
  val lines = mutableListOf<String>()
  val cur = StringBuilder()
  var single = false
  var double = false
  var backtick = false
  var depth = 0
  var i = 0
  fun cut() {
    cur.toString().trim().takeIf { it.isNotEmpty() }?.let(lines::add)
    cur.setLength(0)
  }
  while (i < command.length) {
    val c = command[i]
    val next = command.getOrNull(i + 1)
    when {
      single -> {
        cur.append(c)
        if (c == '\'') single = false
      }
      c == '\\' && next != null -> {
        cur.append(c).append(next)
        i++
      }
      double -> {
        cur.append(c)
        if (c == '"') double = false
      }
      backtick -> {
        cur.append(c)
        if (c == '`') backtick = false
      }
      c == '\'' -> { cur.append(c); single = true }
      c == '"' -> { cur.append(c); double = true }
      c == '`' -> { cur.append(c); backtick = true }
      c == '(' -> { cur.append(c); depth++ }
      c == ')' -> { cur.append(c); if (depth > 0) depth-- }
      depth > 0 -> cur.append(c)
      (c == '&' && next == '&') || (c == '|' && next == '|') -> {
        // One space before the operator, however many the command had.
        cur.setLength(cur.trimEnd().length)
        cur.append(' ').append(c).append(next)
        i++
        cut()
      }
      // A case arm's ;; stays with its line.
      c == ';' && next == ';' -> {
        cur.append(c).append(next)
        i++
      }
      c == ';' -> {
        cur.setLength(cur.trimEnd().length)
        cur.append(c)
        cut()
      }
      c == '\n' -> cut()
      else -> cur.append(c)
    }
    i++
  }
  cut()
  return lines.ifEmpty { listOf(command) }
}
