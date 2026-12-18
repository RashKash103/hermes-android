package io.github.rashkash103.hermes

import java.io.File

/** Shared fixtures in the repository's contract/ directory. */
object Contract {
  val dir: File =
    File(System.getProperty("hermes.contractDir") ?: error("hermes.contractDir not set by Gradle"))

  fun file(path: String): File = File(dir, path).also { require(it.exists()) { "missing $it" } }
}
