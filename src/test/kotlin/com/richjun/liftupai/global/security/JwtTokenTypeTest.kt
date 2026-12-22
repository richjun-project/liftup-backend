package com.richjun.liftupai.global.security

import com.richjun.liftupai.domain.auth.entity.User
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.SignatureAlgorithm
import io.jsonwebtoken.security.Keys
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.UsernameNotFoundException
import java.time.LocalDateTime
import java.util.Date

/** API 는 액세스 토큰만 받는다. 종류 표시가 없는 옛 토큰은 수명으로 가려 지금 사용자는 로그아웃되지 않는다. */
class JwtTokenTypeTest {
    private val secret = "k".repeat(64)
    private val provider = JwtTokenProvider(secret, 3_600_000, 2_592_000_000)
    private val details = mockk<CustomUserDetailsService>()

    @AfterEach fun clear() = SecurityContextHolder.clearContext()

    private fun authenticated(token: String, user: User? = User(id = 1, email = "a@b.com", nickname = "n")): Boolean {
        SecurityContextHolder.clearContext()
        if (user == null) every { details.loadUserById(1) } throws UsernameNotFoundException("gone")
        else every { details.loadUserById(1) } returns CustomUserDetails(user)
        val request = MockHttpServletRequest().apply { addHeader("Authorization", "Bearer $token") }
        JwtAuthenticationFilter(provider, details).doFilter(request, MockHttpServletResponse(), MockFilterChain())
        return SecurityContextHolder.getContext().authentication != null
    }

    private fun legacy(lifetimeMs: Long): String {
        val now = System.currentTimeMillis()
        return Jwts.builder().setSubject("1").claim("identifier", "a@b.com")
            .setIssuedAt(Date(now)).setExpiration(Date(now + lifetimeMs))
            .signWith(Keys.hmacShaKeyFor(secret.toByteArray()), SignatureAlgorithm.HS512).compact()
    }

    @Test
    fun `리프레시 토큰으로는 API 를 부를 수 없다`() {
        assertTrue(authenticated(provider.generateAccessToken(1, "a@b.com")))
        assertFalse(authenticated(provider.generateRefreshToken(1, "a@b.com")))
        assertNotNull(provider.parseRefreshToken(provider.generateRefreshToken(1, "a@b.com")))
        assertNull(provider.parseRefreshToken(provider.generateAccessToken(1, "a@b.com")))
    }

    @Test
    fun `이미 나간 토큰은 그대로 쓴다`() {
        assertTrue(authenticated(legacy(3_600_000)))
        assertFalse(authenticated(legacy(2_592_000_000)))
        assertNotNull(provider.parseRefreshToken(legacy(2_592_000_000)))
    }

    @Test
    fun `비활성·탈퇴 대기·삭제된 계정은 인증되지 않는다`() {
        val token = provider.generateAccessToken(1, "a@b.com")
        assertFalse(authenticated(token, User(id = 1, email = "a@b.com", nickname = "n", isActive = false)))
        assertFalse(authenticated(token, User(id = 1, email = "a@b.com", nickname = "n", deletedAt = LocalDateTime.now())))
        // 지운 계정의 토큰이 같은 이메일로 다시 가입한 계정에 들어가면 안 된다
        every { details.loadUserByIdentifier("a@b.com") } returns CustomUserDetails(User(id = 2, email = "a@b.com", nickname = "new"))
        assertFalse(authenticated(token, null))
    }
}
