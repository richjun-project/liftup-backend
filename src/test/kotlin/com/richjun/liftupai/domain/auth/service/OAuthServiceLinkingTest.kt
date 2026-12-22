package com.richjun.liftupai.domain.auth.service

import com.richjun.liftupai.domain.auth.dto.AppleLoginRequest
import com.richjun.liftupai.domain.auth.dto.GoogleLoginRequest
import com.richjun.liftupai.domain.auth.dto.KakaoLoginRequest
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.global.exception.InvalidCredentialsException
import com.richjun.liftupai.global.security.JwtTokenProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.http.HttpEntity
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestTemplate
import java.time.LocalDateTime
import java.util.Optional

class OAuthServiceLinkingTest {
    private val users = mockk<UserRepository>()
    private val apple = mockk<AppleTokenVerifier>()
    private val http = mockk<RestTemplate>()
    private val jwt = mockk<JwtTokenProvider> {
        every { generateAccessToken(any(), any()) } returns "access"
        every { generateRefreshToken(any(), any()) } returns "new-refresh"
    }

    private fun service(kakaoAppId: String = "111", enforce: Boolean = true) = OAuthService(users, jwt, apple).also { s ->
        s.restTemplate = http
        fun set(name: String, value: Any) =
            OAuthService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(s, value)
        set("googleClientIds", "web-client, google-client")
        set("kakaoRestApiKey", "rest-key")
        set("kakaoAppIds", kakaoAppId)
        set("enforceAudience", enforce)
    }

    /** 이메일·비밀번호로 먼저 만든 계정(남이 피해자 이메일로 만들어 둔 것일 수 있다) */
    private val passwordAccount = User(
        id = 5, email = "victim@example.com", password = "attacker-hash", nickname = "n",
        refreshToken = "attacker-refresh", refreshFloorAt = LocalDateTime.of(2026, 1, 1, 0, 0),
    )

    private fun stubUsers(existing: User?): () -> User {
        val saved = slot<User>()
        every { users.findByOauthProviderAndOauthId(any(), any()) } returns Optional.empty()
        every { users.findByEmail(any()) } returns Optional.ofNullable(existing)
        every { users.save(capture(saved)) } answers { saved.captured }
        return { saved.captured }
    }

    private fun google(verified: String) {
        every { http.getForObject(any<String>(), Map::class.java) } returns
            mapOf("aud" to "google-client", "sub" to "g-1", "email" to "victim@example.com", "email_verified" to verified)
    }

    private fun kakao(appId: Int, verified: Boolean) {
        every { http.exchange(match<String> { it.contains("access_token_info") }, HttpMethod.GET, any<HttpEntity<String>>(), Map::class.java) } returns
            ResponseEntity.ok(mapOf("id" to 99, "app_id" to appId) as Map<*, *>)
        every { http.exchange(match<String> { it.contains("user/me") }, HttpMethod.GET, any<HttpEntity<String>>(), Map::class.java) } returns
            ResponseEntity.ok(
                mapOf("id" to 99, "kakao_account" to mapOf("email" to "victim@example.com", "is_email_valid" to true, "is_email_verified" to verified)) as Map<*, *>
            )
    }

    @Test
    fun `다른 앱에 발급된 카카오 토큰은 거절한다`() {
        stubUsers(passwordAccount)
        kakao(appId = 222, verified = true)
        assertThrows(InvalidCredentialsException::class.java) { service().loginWithKakao(KakaoLoginRequest("t")) }
    }

    @Test
    fun `앱 id 를 모르면 enforce 여도 거절하지 않는다`() {
        stubUsers(null)
        kakao(appId = 222, verified = true)
        assertTrue(service(kakaoAppId = "").loginWithKakao(KakaoLoginRequest("t")).isNewUser)
    }

    @Test
    fun `enforce 를 켜기 전에는 대상이 달라도 로그인된다`() {
        stubUsers(null)
        kakao(appId = 222, verified = true)
        assertTrue(service(enforce = false).loginWithKakao(KakaoLoginRequest("t")).isNewUser)
        every { http.getForObject(any<String>(), Map::class.java) } returns
            mapOf("aud" to "someone-else", "sub" to "g-1", "email" to "a@b.com", "email_verified" to "true")
        assertTrue(service(enforce = false).loginWithGoogle(GoogleLoginRequest("id")).isNewUser)
        assertThrows(InvalidCredentialsException::class.java) { service().loginWithGoogle(GoogleLoginRequest("id")) }
    }

    @Test
    fun `확인 안 된 카카오 이메일은 기존 계정에 잇지 않고 저장하지도 않는다`() {
        val saved = stubUsers(passwordAccount)
        kakao(appId = 111, verified = false)
        val response = service().loginWithKakao(KakaoLoginRequest("t"))
        assertTrue(response.isNewUser)
        assertNull(saved().email)
        assertNull(passwordAccount.oauthId)
        assertEquals("attacker-hash", passwordAccount.password)
    }

    @Test
    fun `확인 안 된 구글 이메일은 잇지 않는다`() {
        stubUsers(passwordAccount)
        google("false")
        assertTrue(service().loginWithGoogle(GoogleLoginRequest("id")).isNewUser)
        assertNull(passwordAccount.oauthId)
    }

    @Test
    fun `비밀번호 계정에 소셜을 이으면 옛 비밀번호와 리프레시 토큰이 죽는다`() {
        stubUsers(passwordAccount)
        google("true")
        val response = service().loginWithGoogle(GoogleLoginRequest("id"))
        assertEquals(5L, response.user.id)
        assertNull(passwordAccount.password)
        assertEquals("new-refresh", passwordAccount.refreshToken)
        assertNull(passwordAccount.refreshFloorAt)
    }

    @Test
    fun `애플 토큰 검증 실패는 인증 실패다`() {
        every { apple.verify(any()) } throws IllegalArgumentException("Invalid Apple token signature")
        assertThrows(InvalidCredentialsException::class.java) { service().loginWithApple(AppleLoginRequest("bad")) }
    }

    @Test
    fun `구글·카카오가 토큰을 거절해도 500 이 아니라 인증 실패다`() {
        val rejected = HttpClientErrorException(HttpStatus.UNAUTHORIZED)
        every { http.getForObject(any<String>(), Map::class.java) } throws rejected
        every { http.exchange(any<String>(), HttpMethod.GET, any<HttpEntity<String>>(), Map::class.java) } throws rejected
        assertThrows(InvalidCredentialsException::class.java) { service().loginWithGoogle(GoogleLoginRequest("bad")) }
        assertThrows(InvalidCredentialsException::class.java) { service().loginWithKakao(KakaoLoginRequest("bad")) }
    }
}
