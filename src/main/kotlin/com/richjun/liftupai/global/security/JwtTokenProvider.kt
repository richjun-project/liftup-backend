package com.richjun.liftupai.global.security

import io.jsonwebtoken.Claims
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.SignatureAlgorithm
import io.jsonwebtoken.security.Keys
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Component
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*
import javax.crypto.SecretKey

@Component
class JwtTokenProvider(
    @Value("\${jwt.secret}")
    private val jwtSecret: String,

    @Value("\${jwt.access-token-expiration}")
    private val accessTokenExpiration: Long,

    @Value("\${jwt.refresh-token-expiration}")
    private val refreshTokenExpiration: Long
) {
    private val key: SecretKey = Keys.hmacShaKeyFor(jwtSecret.toByteArray())

    fun generateAccessToken(userId: Long, identifier: String): String {
        return createToken(userId, identifier, TYPE_ACCESS, accessTokenExpiration)
    }

    fun generateRefreshToken(userId: Long, identifier: String): String {
        return createToken(userId, identifier, TYPE_REFRESH, refreshTokenExpiration)
    }

    private fun createToken(userId: Long, identifier: String, type: String, expiration: Long): String {
        val now = Date()
        val expiryDate = Date(now.time + expiration)

        return Jwts.builder()
            .setSubject(userId.toString())
            .claim("identifier", identifier)
            .claim(TYPE_CLAIM, type)
            .setIssuedAt(now)
            .setExpiration(expiryDate)
            .signWith(key, SignatureAlgorithm.HS512)
            .compact()
    }

    fun getUserIdFromToken(token: String): Long {
        val claims = getClaimsFromToken(token)
        return claims.subject.toLong()
    }

    fun getIdentifierFromToken(token: String): String {
        val claims = getClaimsFromToken(token)
        return claims["identifier"] as String
    }

    fun validateToken(token: String): Boolean {
        return try {
            val claims = getClaimsFromToken(token)
            !claims.expiration.before(Date())
        } catch (e: Exception) {
            false
        }
    }

    /** API 호출에 쓸 수 있는 토큰인가 — 서명·만료가 맞는 액세스 토큰만 */
    fun isAccessToken(token: String): Boolean = try {
        typeOf(getClaimsFromToken(token)) == TYPE_ACCESS
    } catch (e: Exception) {
        false
    }

    /** 종류 표시(2026-12-23) 전에 나간 토큰은 수명(exp - iat)으로 가른다 — 하루를 넘으면 리프레시. 지금 사용자는 로그아웃되지 않는다. */
    private fun typeOf(claims: Claims): String =
        claims[TYPE_CLAIM] as? String
            ?: if (claims.expiration.time - claims.issuedAt.time > REFRESH_MIN_LIFETIME_MS) TYPE_REFRESH else TYPE_ACCESS

    private fun getClaimsFromToken(token: String): Claims {
        return Jwts.parserBuilder()
            .setSigningKey(key)
            .build()
            .parseClaimsJws(token)
            .body
    }

    fun getExpirationFromToken(token: String): Date {
        val claims = getClaimsFromToken(token)
        return claims.expiration
    }

    /**
     * 리프레시 토큰이면 (사용자, 발급 시각 UTC 초 단위), 아니면 null.
     * 서명·만료가 맞는 리프레시 토큰이어야 한다 — 액세스 토큰(1시간)을 리프레시로 쓰지 못하게([typeOf]).
     */
    fun parseRefreshToken(token: String): RefreshTokenClaims? = try {
        val claims = getClaimsFromToken(token)
        val issuedAt = claims.issuedAt
        val expiration = claims.expiration
        if (issuedAt == null || expiration == null || expiration.before(Date())) null
        else if (typeOf(claims) != TYPE_REFRESH) null
        else RefreshTokenClaims(
            userId = claims.subject.toLong(),
            issuedAt = LocalDateTime.ofInstant(issuedAt.toInstant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS),
        )
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TYPE_CLAIM = "typ"
        private const val TYPE_ACCESS = "access"
        private const val TYPE_REFRESH = "refresh"
        const val REFRESH_MIN_LIFETIME_MS = 24L * 60 * 60 * 1000
    }
}

data class RefreshTokenClaims(val userId: Long, val issuedAt: LocalDateTime)