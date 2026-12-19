package io.github.rashkash103.hermes.push

import com.google.crypto.tink.apps.fixed_webpush.WebPushHybridDecrypt
import io.github.rashkash103.hermes.Contract
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import java.util.Base64
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The bridge's WebPush encryption (bridge/internal/push/webpush.go) against the decryptor the
 * UnifiedPush connector runs on the phone, with the vector the bridge's tests write.
 */
class WebPushVectorTest {
  @Test
  fun theConnectorDecryptsWhatTheBridgeEncrypts() {
    val v = GatewayJson.parseToJsonElement(Contract.file("webpush-vector.json").readText()).jsonObject
    val b64 = Base64.getUrlDecoder()
    val decrypt = WebPushHybridDecrypt.Builder()
      .withAuthSecret(b64.decode(v.string("auth_secret")))
      .withRecipientPublicKey(b64.decode(v.string("ua_public")))
      .withRecipientPrivateKey(b64.decode(v.string("ua_private")))
      .build()
    val plain = decrypt.decrypt(b64.decode(v.string("body")), null)
    assertEquals(v.string("plaintext"), plain.decodeToString())
    assertEquals(PushPayload(PushPayload.Kind.Approval, "prompt:p1", "p1", "s1"), PushPayload.fromJson(plain))
  }
}
