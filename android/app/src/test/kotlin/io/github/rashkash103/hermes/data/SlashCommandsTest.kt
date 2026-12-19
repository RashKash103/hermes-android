package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.Contract
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SlashCommandsTest {
  @Test
  fun offersExactlyWhatTheBridgeAllows() {
    val fixture = GatewayJson.parseToJsonElement(Contract.file("slash-commands.json").readText()).jsonObject
    assertEquals(fixture["commands"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(), SlashCommands.HERMES)
    assertEquals(fixture["aliases"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }, SlashCommands.ALIASES)
  }

  /** The same catalog as the bridge's TestSkillsNeedTheCatalog: the two must agree on skills. */
  @Test
  fun skillsOnlyWhenNothingElseSharesTheName() {
    val catalog = GatewayJson.parseToJsonElement(
      """{"pairs":[["/help","Show help"],["/release-notes","Draft notes"],["/ship","Shadowed"],["/ok","alias"],["/hello","Plugin"],["/deploy_now","Skill"]],
      "canon":{"/help":"/help","/ok":"/ok","/hello":"/hello"},
      "commands":{"/approve":{"slash_exec":true},"/help":{"slash_exec":true}},
      "categories":[{"name":"User commands","pairs":[["/ok","alias → /approve"],["/ship","alias → /yolo"]]}],
      "skills":{"/release-notes":{},"/ship":{},"/hello":{},"/approve":{},"/deploy-now":{}},
      "plugin_commands":{"hello":"Say hello"}}""",
    ).jsonObject
    val commands = SlashCommands.fromCatalog(catalog)
    assertEquals(listOf("deploy-now", "release-notes"), commands.filter { it.kind == SlashCommand.Kind.Skill }.map { it.name })
    assertEquals("Draft notes", commands.single { it.name == "release-notes" }.description)
    assertEquals("Show help", commands.single { it.name == "help" }.description)
    assertEquals(SlashCommands.APP, commands.take(SlashCommands.APP.size))
    // Nothing that answers or turns off approvals.
    listOf("approve", "deny", "yolo", "approvals", "ok", "ship", "hello").forEach { n -> assertNull(n, commands.firstOrNull { it.name == n }) }
  }

  @Test
  fun thePaletteFollowsTheTypedName() {
    val commands = SlashCommands.APP + SlashCommand("status", "", SlashCommand.Kind.Hermes) +
      SlashCommand("skills", "", SlashCommand.Kind.Hermes)
    assertEquals(listOf("stop", "status"), SlashCommands.matches(commands, "/st").map { it.name })
    assertEquals(listOf("status"), SlashCommands.matches(commands, "/STATUS").map { it.name })
    assertEquals(emptyList<SlashCommand>(), SlashCommands.matches(commands, "/status now"))
    assertEquals(emptyList<SlashCommand>(), SlashCommands.matches(commands, "status"))
    assertEquals(commands.size, SlashCommands.matches(commands, "/").size)
  }

  @Test
  fun parsesAsHermesDoes() {
    assertEquals("title" to "Groceries for the week", SlashCommands.parse("  /title  Groceries for the week "))
    assertEquals("status" to "", SlashCommands.parse("//status"))
    assertNull(SlashCommands.parse("hello /status"))
    assertNull(SlashCommands.parse("/"))
    assertEquals("deploy-now", SlashCommands.key("/Deploy_Now"))
  }
}
