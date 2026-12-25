package com.richjun.liftupai.domain.auth.service

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/** Apple 이 서명하지 않은 토큰으로는 로그인할 수 없다. 예전엔 내용만 읽어서 아무 이메일이나 적으면 그 계정에 들어갔다. */
class AppleTokenVerifierTest {
    private val mapper = jacksonObjectMapper()
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val apple = rsa()
    private val attacker = rsa()
    private val now = 1_797_500_000_000L

    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun jwks(vararg keys: Pair<String, KeyPair>) = mapper.writeValueAsString(mapOf("keys" to keys.map { (kid, k) ->
        val pub = k.public as RSAPublicKey
        mapOf("kty" to "RSA", "kid" to kid, "use" to "sig", "alg" to "RS256",
            "n" to b64.encodeToString(pub.modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()),
            "e" to b64.encodeToString(pub.publicExponent.toByteArray()))
    }))

    private fun claims(vararg override: Pair<String, Any?>) = mapOf(
        "iss" to "https://appleid.apple.com", "aud" to "com.example.liftupai", "sub" to "001.abc", "email" to "victim@example.com",
        "exp" to now / 1000 + 600,
    ) + override

    private fun token(key: KeyPair = apple, kid: String = "K1", alg: String = "RS256", claims: Map<String, Any?> = claims()): String {
        val head = b64.encodeToString(mapper.writeValueAsBytes(mapOf("alg" to alg, "kid" to kid)))
        val body = b64.encodeToString(mapper.writeValueAsBytes(claims))
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(key.private); update("$head.$body".toByteArray()); sign() }
        return "$head.$body.${b64.encodeToString(sig)}"
    }

    private var fetches = 0
    private fun verifier(keys: () -> String = { jwks("K1" to apple) }) = AppleTokenVerifier(mapper, "com.example.liftupai", true).also {
        it.clock = { time }
        it.fetchKeys = { fetches++; keys() }
    }
    private var time = now

    private fun rejected(v: AppleTokenVerifier, token: String) { assertThrows(IllegalArgumentException::class.java) { v.verify(token) } }

    @Test
    fun `Apple 이 서명한 토큰은 통과하고 공개키는 한 번만 받는다`() {
        val v = verifier()
        repeat(3) { assertEquals("001.abc", v.verify(token())["sub"]) }
        assertEquals("victim@example.com", v.verify(token())["email"])
        assertEquals(1, fetches)
    }

    @Test
    fun `남이 만든 토큰·서명 없는 토큰·내용을 바꾼 토큰은 거절한다`() {
        val v = verifier()
        rejected(v, token(key = attacker))
        val (head, _, sig) = token().split(".")
        rejected(v, "$head.${b64.encodeToString(mapper.writeValueAsBytes(claims("email" to "other@example.com")))}.$sig")
        rejected(v, "$head.${token().split(".")[1]}.")
        val none = b64.encodeToString("""{"alg":"none","kid":"K1"}""".toByteArray())
        rejected(v, "$none.${token().split(".")[1]}.")
        rejected(v, token(alg = "HS256"))
        for (bad in listOf("", "a.b", "a.b.c", "....")) rejected(v, bad)
    }

    @Test
    fun `다른 앱의 토큰·다른 발급자·만료된 토큰·주인 없는 토큰은 거절한다`() {
        val v = verifier()
        rejected(v, token(claims = claims("aud" to "com.other.app")))
        rejected(v, token(claims = claims("iss" to "https://evil.example.com")))
        rejected(v, token(claims = claims("exp" to now / 1000 - 600)))
        rejected(v, token(claims = claims("exp" to null)))
        rejected(v, token(claims = claims("sub" to "")))
        v.verify(token(claims = claims("exp" to now / 1000 - 60))) // 서버 시계 차이 5분은 봐준다
    }

    @Test
    fun `대상 확인을 켜기 전에는 다른 aud 도 통과시킨다(서명·만료는 그대로 확인)`() {
        val v = AppleTokenVerifier(mapper, "com.example.liftupai", false).also { it.clock = { time }; it.fetchKeys = { jwks("K1" to apple) } }
        assertEquals("001.abc", v.verify(token(claims = claims("aud" to "com.other.app")))["sub"])
        rejected(v, token(claims = claims("exp" to now / 1000 - 600)))
        rejected(v, token(key = attacker))
    }

    @Test
    fun `Apple 이 키를 바꾸면 다시 받고, 모르는 키로 계속 두드려도 1분에 한 번만 받는다`() {
        var current = jwks("K1" to apple)
        val v = verifier { current }
        v.verify(token())
        val next = rsa(); current = jwks("K2" to next)
        rejected(v, token(key = next, kid = "K2"))
        assertEquals(1, fetches, "방금 받았으면 바로 다시 받지 않는다")
        time += AppleTokenVerifier.RETRY_MS
        assertEquals("001.abc", v.verify(token(key = next, kid = "K2"))["sub"])
        repeat(20) { rejected(v, token(key = attacker, kid = "X$it")) }
        assertEquals(2, fetches)
    }

    @Test
    fun `Apple 서버가 안 되면 기억한 키로 검증하고, 키가 하나도 없으면 통과시키지 않는다`() {
        var down = true
        val v = verifier { if (down) throw IllegalStateException("down") else jwks("K1" to apple) }
        rejected(v, token())
        down = false; time += AppleTokenVerifier.RETRY_MS
        v.verify(token())
        down = true; time += AppleTokenVerifier.KEYS_TTL_MS + 1
        assertTrue(v.verify(token(claims = claims("exp" to time / 1000 + 600))).isNotEmpty())
        rejected(v, token(key = attacker, claims = claims("exp" to time / 1000 + 600)))
    }

    /** 실제 Apple 서버에서 받은 공개키를 읽을 수 있는가 — 평소엔 건너뛴다: APPLE_KEYS_LIVE=1 ./gradlew test --tests '*AppleTokenVerifierTest' */
    @Test
    @EnabledIfEnvironmentVariable(named = "APPLE_KEYS_LIVE", matches = "1")
    fun `실제 Apple 공개키 응답을 읽는다`() {
        val v = AppleTokenVerifier(mapper, "com.example.liftupai", true)
        val body = v.fetchKeys()
        val kids = mapper.readTree(body).path("keys").map { it.path("kid").asText() }
        assertTrue(kids.isNotEmpty(), body.take(200))
        // 진짜 kid 로 남의 서명을 보내면 "모르는 키"가 아니라 "서명이 틀림"까지 간다 = 공개키를 제대로 읽었다
        val e = assertThrows(IllegalArgumentException::class.java) { v.verify(token(key = attacker, kid = kids.first())) }
        assertEquals("Invalid Apple token signature", e.message)
    }
}
