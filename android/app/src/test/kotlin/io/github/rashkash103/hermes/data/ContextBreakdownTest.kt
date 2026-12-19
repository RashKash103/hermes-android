package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ContextBreakdownTest {
  @Test
  fun readsHermesBreakdownLargestFirst() {
    // As agent/context_breakdown.py compute_session_context_breakdown sends it.
    val b = ContextBreakdown.of(
      GatewayJson.parseToJsonElement(
        """
        {"categories": [
          {"color": "var(--context-usage-system)", "id": "system_prompt", "label": "System prompt", "tokens": 3200},
          {"color": "var(--context-usage-tools)", "id": "tool_definitions", "label": "", "tokens": 12400},
          {"color": "var(--context-usage-mcp)", "id": "mcp", "label": "MCP", "tokens": 0},
          {"color": "var(--context-usage-conversation)", "id": "conversation", "label": "Conversation", "tokens": 29500}],
         "estimated_total": 45100, "context_max": 128000, "context_percent": 35, "context_used": 45100,
         "context_source": "provider_usage", "context_estimated": false, "model": "deepseek-chat",
         "prompt_cache": {}, "context_files": []}
        """.trimIndent(),
      ).jsonObject,
    )
    assertEquals(listOf("Conversation", "Tools", "System prompt"), b.parts.map { it.label })
    assertEquals(45100L, b.total)
    assertEquals(Triple(45100L, 128000L, 35), Triple(b.used, b.max, b.percent))
    assertEquals(false, b.estimated)
    assertEquals("deepseek-chat", b.model)
  }

  @Test
  fun beforeTheAgentExistsThereAreNoParts() {
    val b = ContextBreakdown.of(
      GatewayJson.parseToJsonElement(
        """{"categories": [], "context_max": 0, "context_percent": 0, "context_used": 0, "estimated_total": 0, "context_estimated": true, "model": ""}""",
      ).jsonObject,
    )
    assertEquals(emptyList<ContextBreakdown.Part>(), b.parts)
    assertEquals(true, b.estimated)
  }

  @Test
  fun shortTokenCounts() {
    assertEquals(listOf("950", "1.2k", "3k", "45k", "128k", "1M", "1.5M"), listOf(950L, 1234L, 3000L, 45100L, 128000L, 1_000_000L, 1_500_000L).map(ContextBreakdown::tokens))
  }
}
