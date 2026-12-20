package io.github.rashkash103.hermes.testing

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Runs a test again (up to [TRIES] times in all) when, and only when, Compose under Robolectric fails its first frame with
 * "performMeasureAndLayout called during measure layout". That happens now and then on slow CI
 * runners, never locally or on a device, and is a known Robolectric and Compose interaction rather
 * than a bug in the screen. Any other failure, or this one on every try, fails the test.
 *
 * Put it outside the compose rule (RuleChain or a lower `order`), so each try gets a fresh one.
 */
class RetryReentrantMeasure : TestRule {
  override fun apply(base: Statement, description: Description) = object : Statement() {
    override fun evaluate() {
      repeat(TRIES - 1) {
        try {
          return base.evaluate()
        } catch (e: IllegalArgumentException) {
          if (e.message?.contains("performMeasureAndLayout called during measure layout") != true) throw e
          System.err.println("${description.displayName}: re-entrant measure under Robolectric, trying again")
        }
      }
      base.evaluate()
    }
  }

  private companion object {
    const val TRIES = 3
  }
}
