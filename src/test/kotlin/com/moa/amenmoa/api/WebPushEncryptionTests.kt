package com.moa.amenmoa.api

import com.moa.amenmoa.api.domain.notification.WebPushEncryption
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.ECPrivateKeySpec
import java.util.Base64
import kotlin.test.assertContentEquals
import org.junit.jupiter.api.Test

class WebPushEncryptionTests {
    @Test
    fun `RFC 8291 example produces the expected HTTP body`() {
        val decode: (String) -> ByteArray = Base64.getUrlDecoder()::decode
        val senderPoint = decode("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")
        val senderPrivate = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(
            BigInteger(1, decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")), WebPushEncryption.parameters,
        ))
        val receiver = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"
        val auth = "BTBZMqHH6r4Tts7J_aSIgg"
        WebPushEncryption.validate(receiver, auth)
        val encrypted = WebPushEncryption.seal(
            "When I grow up, I want to be a watermelon".toByteArray(),
            decode(receiver), decode(auth), KeyPair(WebPushEncryption.publicKey(senderPoint), senderPrivate),
            decode("DGv6ra1nlYgDCS1FRnbzlw"),
        )
        val expected = decode(
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27ml" +
                "mlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPT" +
                "pK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
        )
        assertContentEquals(expected, encrypted)
    }
}
