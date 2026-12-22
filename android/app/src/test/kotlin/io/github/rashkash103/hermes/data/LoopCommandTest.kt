package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.data.LoopCommand.Stop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LoopCommandTest {
  @Test
  fun buildsWhatHermesParses() {
    assertEquals("/loop 15m Check the build", LoopCommand("  Check the build ", "15m").text)
    assertEquals("/loop Tidy the inbox --times 3", LoopCommand("Tidy the inbox", stop = Stop.Times(3)).text)
    assertEquals("/loop 1h Check prices --later --until they drop under 40", LoopCommand("Check prices", "1h", Stop.Until("they drop under 40"), later = true).text)
    assertEquals("/loop 1d Water reminder --forever", LoopCommand("Water reminder", "1d", Stop.Never).text)
  }

  @Test
  fun refusesWhatHermesWouldReadDifferently() {
    assertNotNull(LoopCommand("").problem)
    assertNotNull(LoopCommand("/yolo", "5m").problem)
    assertNotNull(LoopCommand("go --times 9", "5m").problem)
    assertNotNull(LoopCommand("go", "5m", Stop.Until("done --forever")).problem)
    assertNotNull(LoopCommand("go", "5m", Stop.Times(0)).problem)
    assertNotNull(LoopCommand("go", "5m", Stop.Until(" ")).problem)
    assertNotNull(LoopCommand("go", "soon").problem)
    // Self-paced, a first word like "5m" would become the interval.
    assertNotNull(LoopCommand("5m stretch").problem)
    assertNotNull(LoopCommand("every day stretch").problem)
    assertNotNull(LoopCommand("10min stretch").problem)
    assertNull(LoopCommand("5m stretch", "1h").problem)
    assertNull(LoopCommand("Stretch for 5m").problem)
  }

  @Test
  fun saysIntervalsAsPeopleDo() {
    assertEquals("Every 15 minutes", LoopCommand.spoken("15m"))
    assertEquals("Every hour", LoopCommand.spoken("1h"))
    assertEquals("Every day", LoopCommand.spoken("1d"))
  }
}
