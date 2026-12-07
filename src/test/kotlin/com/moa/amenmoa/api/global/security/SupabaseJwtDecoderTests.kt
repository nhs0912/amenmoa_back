package com.moa.amenmoa.api.global.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.JWSSigner
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.ECKeyGenerator
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.time.Instant
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestTemplate

class SupabaseJwtDecoderTests {
    @Test
    fun `Supabase ES256과 RS256 액세스 토큰을 공개 키로 검증한다`() {
        val fixture = Fixture()

        val ecToken = fixture.token()
        val rsaToken = fixture.token(JWSAlgorithm.RS256, fixture.rsaKey.keyID, RSASSASigner(fixture.rsaKey))

        assertEquals(USER_ID, fixture.decoder.decode(ecToken).subject)
        assertEquals(USER_ID, fixture.decoder.decode(rsaToken).subject)
        fixture.server.verify()
    }

    @Test
    fun `서명이 올바르더라도 다른 프로젝트와 비회원 토큰을 거부한다`() {
        val fixture = Fixture()
        val invalidClaims: List<JWTClaimsSet.Builder.() -> Unit> = listOf(
            { issuer("https://different.supabase.co/auth/v1") },
            { audience("anon") },
            { claim("role", "service_role") },
            { claim("role", 1) },
            { claim("is_anonymous", true) },
            { subject("1-2-3-4-5") },
            { claim("session_id", null) },
            { expirationTime(null) },
            { expirationTime(Date.from(Instant.now().minusSeconds(120))) },
        )

        for (invalidClaim in invalidClaims) {
            assertFailsWith<JwtException> { fixture.decoder.decode(fixture.token(claims = invalidClaim)) }
        }
        fixture.server.verify()
    }

    @Test
    fun `다른 서명 키와 Spring의 HS256 토큰을 거부한다`() {
        val fixture = Fixture()
        val unrelatedKey = ECKeyGenerator(Curve.P_256).generate()

        assertFailsWith<JwtException> {
            fixture.decoder.decode(fixture.token(signer = ECDSASigner(unrelatedKey)))
        }
        assertFailsWith<JwtException> {
            val springToken = fixture.token(JWSAlgorithm.HS256, fixture.ecKey.keyID, MACSigner(ByteArray(32))) {
                issuer("urn:amenmoa:auth")
                audience("amenmoa-api")
                subject("1")
            }
            fixture.decoder.decode(springToken)
        }
        fixture.server.verify()
    }

    private class Fixture {
        val ecKey = ECKeyGenerator(Curve.P_256).keyID("supabase-ec-test").generate()
        val rsaKey = RSAKeyGenerator(2048).keyID("supabase-rsa-test").generate()
        private val restTemplate = RestTemplate()
        val server: MockRestServiceServer = MockRestServiceServer.bindTo(restTemplate).build()
        val decoder = createSupabaseJwtDecoder(ISSUER, restTemplate)

        init {
            val publicKeys = JWKSet(listOf(ecKey.toPublicJWK(), rsaKey.toPublicJWK()))
            server.expect(requestTo("$ISSUER/.well-known/jwks.json"))
                .andRespond(withSuccess(publicKeys.toString(), MediaType.APPLICATION_JSON))
        }

        fun token(
            algorithm: JWSAlgorithm = JWSAlgorithm.ES256,
            keyId: String = ecKey.keyID,
            signer: JWSSigner = ECDSASigner(ecKey),
            claims: JWTClaimsSet.Builder.() -> Unit = {},
        ): String {
            val now = Instant.now()
            val jwtClaims = JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience("authenticated")
                .subject(USER_ID)
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("role", "authenticated")
                .claim("is_anonymous", false)
                .claim("session_id", "223e4567-e89b-12d3-a456-426614174000")
                .apply(claims)
                .build()
            return SignedJWT(JWSHeader.Builder(algorithm).keyID(keyId).build(), jwtClaims)
                .apply { sign(signer) }
                .serialize()
        }
    }

    private companion object {
        const val ISSUER = "https://example.supabase.co/auth/v1"
        const val USER_ID = "123e4567-e89b-12d3-a456-426614174000"
    }
}
