package io.github.rashkash103.hermes.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class CommandLinesTest {
  @Test
  fun splitsAfterTopLevelOperators() {
    assertEquals(
      listOf("cd /src &&", "npm ci &&", "npm test ||", "echo failed;", "rm -rf node_modules"),
      commandLines("cd /src && npm ci   &&npm test || echo failed; rm -rf node_modules"),
    )
  }

  @Test
  fun leavesQuotesSubshellsAndEscapesWhole() {
    val cmd = """echo 'a && b' && echo "c; d" && x=$(cd /tmp && ls) && (a || b) && echo \&\& && `true && false`"""
    assertEquals(
      listOf("echo 'a && b' &&", "echo \"c; d\" &&", "x=$(cd /tmp && ls) &&", "(a || b) &&", "echo \\&\\& &&", "`true && false`"),
      commandLines(cmd),
    )
  }

  @Test
  fun keepsPipesCaseArmsAndItsOwnLines() {
    assertEquals(listOf("ps aux | grep x | wc -l"), commandLines("ps aux | grep x | wc -l"))
    assertEquals(listOf("case x in a) echo;; esac"), commandLines("case x in a) echo;; esac"))
    assertEquals(listOf("set -e", "make"), commandLines("set -e\n\nmake\n"))
    assertEquals(listOf("sleep 1 &", ), commandLines("sleep 1 &"))
  }

  @Test
  fun joiningTheLinesGivesTheSameCommand() {
    val cmd = "a && b || c; d"
    // A shell reads a line that ends in && or || or ; as continuing: the shown text runs the same.
    assertEquals("a && b || c; d", commandLines(cmd).joinToString(" "))
  }
}
