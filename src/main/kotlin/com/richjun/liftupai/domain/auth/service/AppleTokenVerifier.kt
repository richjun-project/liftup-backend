package com.richjun.liftupai.domain.auth.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.client.RestTemplateBuilder
import org.springframework.stereotype.Component
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.time.Duration
import java.util.Base64

/**
 * Apple 로그인 토큰(identity token, RS256 JWT)을 Apple 공개키로 검증한다(2026-12-17).
 *
 * 예전에는 내용(iss·aud)만 읽고 **서명을 확인하지 않았다** — 누구나 아무 이메일을 적은 토큰을 만들어 보내면
 * 같은 이메일의 기존 계정에 로그인됐다(findOrCreateUser 의 이메일 연결).
 *
 * 공개키는 [KEYS_TTL_MS] 동안 기억한다. 모르는 kid(Apple 이 키를 바꿈)면 다시 받되 1분에 한 번만.
 * 다시 받기가 실패하면 기억해 둔 키로 계속 검증하고, 키가 하나도 없으면 로그인을 거절한다(검증 없이 통과시키지 않는다).
 */
@Component
class AppleTokenVerifier(
    private val objectMapper: ObjectMapper,
    @Value("\${oauth.apple.client-ids:com.example.liftupai}") private val clientIds: String,
    @Value("\${oauth.audience-enforce:false}") private val enforceAudience: Boolean,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    internal var clock: () -> Long = System::currentTimeMillis
    internal var fetchKeys: () -> String = {
        RestTemplateBuilder().connectTimeout(Duration.ofSeconds(3)).readTimeout(Duration.ofSeconds(5)).build()
            .getForObject(KEYS_URL, String::class.java) ?: throw IllegalStateException("empty Apple key response")
    }

    @Volatile private var keys: Map<String, PublicKey> = emptyMap()
    @Volatile private var fetchedAt = 0L
    private var triedAt = 0L

    /** 검증된 claims. 서명·발급자·만료(enforce 면 대상도) 중 하나라도 틀리면 [IllegalArgumentException] */
    fun verify(identityToken: String): Map<String, Any> {
        val parts = identityToken.split(".")
        require(parts.size == 3) { "Invalid Apple identity token format" }
        val header = json(parts[0])
        // 알고리즘은 토큰이 아니라 우리가 정한다("none"·HS256 으로 바꿔 보내는 것을 막는다)
        require(header.path("alg").asText() == "RS256") { "Invalid Apple token algorithm" }
        val key = requireNotNull(keyFor(header.path("kid").asText())) { "Unknown Apple token key" }
        val valid = runCatching {
            Signature.getInstance("SHA256withRSA").run {
                initVerify(key)
                update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
                verify(Base64.getUrlDecoder().decode(parts[2]))
            }
        }.getOrDefault(false)
        require(valid) { "Invalid Apple token signature" }

        val claims = json(parts[1])
        require(claims.path("iss").asText() == ISSUER) { "Invalid Apple token issuer" }
        require(OAuthAudience.allows("apple", claims.path("aud").asText(), OAuthAudience.parse(clientIds), enforceAudience)) {
            "Invalid Apple token audience"
        }
        require(claims.path("exp").asLong() * 1000 + LEEWAY_MS > clock()) { "Expired Apple token" }
        require(claims.path("sub").asText().isNotBlank()) { "Apple token has no subject" }
        @Suppress("UNCHECKED_CAST")
        return objectMapper.convertValue(claims, Map::class.java) as Map<String, Any>
    }

    private fun json(part: String): JsonNode = try {
        objectMapper.readTree(Base64.getUrlDecoder().decode(part))
    } catch (e: Exception) {
        throw IllegalArgumentException("Invalid Apple identity token format")
    }

    private fun keyFor(kid: String): PublicKey? {
        val fresh = clock() - fetchedAt < KEYS_TTL_MS
        keys[kid]?.takeIf { fresh }?.let { return it }
        refresh()
        return keys[kid]
    }

    @Synchronized
    private fun refresh() {
        val now = clock()
        if (now - triedAt < RETRY_MS) return
        triedAt = now
        try {
            val loaded = objectMapper.readTree(fetchKeys()).path("keys").filter { it.path("kty").asText() == "RSA" }
                .associate { it.path("kid").asText() to rsaKey(it.path("n").asText(), it.path("e").asText()) }
            check(loaded.isNotEmpty()) { "no RSA key in Apple key response" }
            keys = loaded
            fetchedAt = now
        } catch (e: Exception) {
            log.error("[OAuth] Apple public keys refresh failed (cached={}): {}", keys.size, e.toString())
        }
    }

    private fun rsaKey(n: String, e: String): PublicKey {
        fun int(v: String) = BigInteger(1, Base64.getUrlDecoder().decode(v))
        return KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(int(n), int(e)))
    }

    companion object {
        const val KEYS_URL = "https://appleid.apple.com/auth/keys"
        const val ISSUER = "https://appleid.apple.com"
        const val KEYS_TTL_MS = 12 * 60 * 60 * 1000L
        const val RETRY_MS = 60 * 1000L
        const val LEEWAY_MS = 5 * 60 * 1000L
    }
}
