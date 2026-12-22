package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PictureTest {
  private fun parse(json: String) = Picture.parse(GatewayJson.parseToJsonElement(json).jsonObject)

  @Test
  fun readsWhatThePluginSends() {
    assertEquals(
      Picture("p_0123456789abcdef", "a turtle", PictureShape.Portrait, 17.5),
      parse("""{"id":"p_0123456789abcdef","prompt":"a turtle","shape":"portrait","mime":"image/png","created_at":17.5,"bytes":9}"""),
    )
    // An unknown shape is drawn square; something that isn't a picture's id is dropped.
    assertEquals(PictureShape.Square, parse("""{"id":"p_1","shape":"round"}""")!!.shape)
    assertNull(parse("""{"id":"../x"}"""))
  }
}
