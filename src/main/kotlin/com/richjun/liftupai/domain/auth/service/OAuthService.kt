package com.richjun.liftupai.domain.auth.service

import com.richjun.liftupai.domain.auth.dto.*
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.global.exception.InvalidCredentialsException
import com.richjun.liftupai.global.i18n.ErrorLocalization
import com.richjun.liftupai.global.security.JwtTokenProvider
import com.richjun.liftupai.global.time.AppTime
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestTemplate

@Service
@Transactional
class OAuthService(
    private val userRepository: UserRepository,
    private val jwtTokenProvider: JwtTokenProvider,
    private val appleTokenVerifier: AppleTokenVerifier
) {
    private val log = org.slf4j.LoggerFactory.getLogger(OAuthService::class.java)

    @Value("\${oauth.google.client-ids}")
    private lateinit var googleClientIds: String

    @Value("\${oauth.kakao.rest-api-key:NOT_SET}")
    private lateinit var kakaoRestApiKey: String

    @Value("\${oauth.kakao.app-ids:}")
    private var kakaoAppIds: String = ""

    @Value("\${oauth.audience-enforce:false}")
    private var enforceAudience: Boolean = false

    /** 테스트에서 외부 응답을 흉내 낸다 */
    internal var restTemplate: RestTemplate = RestTemplate()

    // ==================== GOOGLE ====================

    fun loginWithGoogle(request: GoogleLoginRequest, locale: String? = null): OAuthResponse {
        val payload = verifyGoogleToken(request.idToken)
        val email = payload["email"] as? String
            ?: throw IllegalArgumentException("Google token does not contain email")
        val googleId = payload["sub"] as String
        val name = payload["name"] as? String ?: email.substringBefore("@")

        return findOrCreateUser(
            provider = "GOOGLE",
            oauthId = googleId,
            email = email,
            emailVerified = payload["email_verified"]?.toString() == "true",
            nickname = name
        )
    }

    private fun verifyGoogleToken(idToken: String): Map<String, Any> {
        val response = rejectedAsUnauthorized("Google") {
            restTemplate.getForObject(
                "https://oauth2.googleapis.com/tokeninfo?id_token=$idToken",
                Map::class.java
            )
        } ?: throw InvalidCredentialsException("Failed to verify Google token")

        if (!OAuthAudience.allows("google", response["aud"] as? String, OAuthAudience.parse(googleClientIds), enforceAudience)) {
            throw InvalidCredentialsException("Invalid Google token audience")
        }

        @Suppress("UNCHECKED_CAST")
        return response as Map<String, Any>
    }

    // ==================== APPLE ====================

    fun loginWithApple(request: AppleLoginRequest, locale: String? = null): OAuthResponse {
        // 검증 실패(서명·대상·만료)는 서버 장애가 아니라 인증 실패다
        val payload = try {
            appleTokenVerifier.verify(request.identityToken)
        } catch (e: IllegalArgumentException) {
            throw InvalidCredentialsException(e.message ?: "Invalid Apple identity token")
        }
        val appleId = payload["sub"] as String
        val email = payload["email"] as? String
        val name = request.fullName ?: email?.substringBefore("@")
            ?: ErrorLocalization.message("user.default_nickname", locale ?: "en")

        return findOrCreateUser(
            provider = "APPLE",
            oauthId = appleId,
            email = email,
            emailVerified = payload["email_verified"]?.toString() == "true",
            nickname = name
        )
    }

    // ==================== KAKAO ====================

    fun loginWithKakao(request: KakaoLoginRequest, locale: String? = null): OAuthResponse {
        verifyKakaoApp(request.accessToken)
        val userInfo = getKakaoUserInfo(request.accessToken)
        val kakaoId = userInfo["id"].toString()
        val kakaoAccount = userInfo["kakao_account"] as? Map<*, *>
        val email = kakaoAccount?.get("email") as? String
        val profile = kakaoAccount?.get("profile") as? Map<*, *>
        val nickname = profile?.get("nickname") as? String ?: email?.substringBefore("@")
            ?: ErrorLocalization.message("user.default_nickname", locale ?: "en")

        return findOrCreateUser(
            provider = "KAKAO",
            oauthId = kakaoId,
            email = email,
            emailVerified = kakaoAccount?.get("is_email_verified") == true && kakaoAccount["is_email_valid"] != false,
            nickname = nickname
        )
    }

    /** 다른 앱이 받은 카카오 토큰으로는 로그인할 수 없다 — 안 그러면 아무 카카오 앱이나 자기 사용자의 토큰으로 여기 들어온다 */
    private fun verifyKakaoApp(accessToken: String) {
        val allowed = OAuthAudience.parse(kakaoAppIds)
        // app id 를 아직 모르면 거절할 근거가 없다 — 받은 값만 로그로 남겨 설정할 값을 찾는다
        val enforce = enforceAudience && allowed.isNotEmpty()
        val appId = try {
            kakaoGet("https://kapi.kakao.com/v1/user/access_token_info", accessToken)["app_id"]?.toString()
        } catch (e: Exception) {
            if (enforce) throw e
            log.warn("[AUTH-AUD] provider=kakao token info unavailable: {}", e.javaClass.simpleName)
            return
        }
        if (!OAuthAudience.allows("kakao", appId, allowed, enforce)) {
            throw InvalidCredentialsException("Kakao token was issued to another app")
        }
    }

    private fun getKakaoUserInfo(accessToken: String): Map<String, Any> =
        kakaoGet("https://kapi.kakao.com/v2/user/me", accessToken)

    private fun kakaoGet(url: String, accessToken: String): Map<String, Any> {
        val headers = HttpHeaders()
        headers.setBearerAuth(accessToken)
        val entity = HttpEntity<String>(headers)

        val response = rejectedAsUnauthorized("Kakao") {
            restTemplate.exchange(url, HttpMethod.GET, entity, Map::class.java)
        }

        @Suppress("UNCHECKED_CAST")
        return response.body as? Map<String, Any>
            ?: throw InvalidCredentialsException("Failed to get Kakao user info")
    }

    /** 제공자가 토큰을 4xx 로 거절하면 401. 제공자 장애(5xx·타임아웃)는 그대로 500 */
    private fun <T> rejectedAsUnauthorized(provider: String, call: () -> T): T = try {
        call()
    } catch (e: HttpClientErrorException) {
        throw InvalidCredentialsException("$provider rejected the token: ${e.statusCode}")
    }

    // ==================== COMMON ====================

    private fun findOrCreateUser(
        provider: String,
        oauthId: String,
        email: String?,
        emailVerified: Boolean,
        nickname: String
    ): OAuthResponse {
        // 제공자가 확인하지 않은 이메일은 남의 것일 수 있다 — 기존 계정에 잇지도, 새 계정에 적지도 않는다
        // (적어 두면 진짜 주인의 로그인이 나중에 이 계정에 이어진다)
        val verifiedEmail = email?.takeIf { emailVerified }
        // 1. Try to find by OAuth provider + ID
        val existingByOAuth = userRepository.findByOauthProviderAndOauthId(provider, oauthId)
        if (existingByOAuth.isPresent) {
            val user = existingByOAuth.get()
            log.info("[Funnel] oauth-login: provider=$provider userId=${user.id} new=false")
            return generateOAuthResponse(user, isNewUser = false)
        }

        // 2. Try to find by email (link accounts)
        if (verifiedEmail != null) {
            val existingByEmail = userRepository.findByEmail(verifiedEmail)
            if (existingByEmail.isPresent) {
                val user = existingByEmail.get()
                // 이메일·비밀번호 가입은 이메일 주인인지 확인하지 않는다. 주인이 제공자로 증명했으니 계정은 주인의 것이다 —
                // 먼저 만든 쪽의 비밀번호는 지운다(옛 리프레시 토큰은 generateOAuthResponse 가 새 것으로 바꾸며 끊는다)
                if (user.password != null) {
                    user.password = null
                    log.info("[OAuth] password cleared on social link user={}", user.id)
                }
                user.emailVerified = true
                user.oauthProvider = provider
                user.oauthId = oauthId
                userRepository.save(user)
                log.info("[Funnel] oauth-login: provider=$provider userId=${user.id} new=false linked=email")
                return generateOAuthResponse(user, isNewUser = false)
            }
        }

        // 3. Create new user
        val newUser = User(
            email = verifiedEmail,
            emailVerified = verifiedEmail != null,
            nickname = nickname,
            oauthProvider = provider,
            oauthId = oauthId,
            isDeviceAccount = false,
            isActive = true
        )
        val savedUser = userRepository.save(newUser)
        // email 부재는 카카오 이메일 미동의 케이스 감지에 중요 (과거 전면 403 사고의 원인)
        log.info("[Funnel] signup: provider=$provider userId=${savedUser.id} email=${if (verifiedEmail != null) "present" else "ABSENT"}")
        return generateOAuthResponse(savedUser, isNewUser = true)
    }

    private fun generateOAuthResponse(user: User, isNewUser: Boolean): OAuthResponse {
        if (!user.isActive || user.deletedAt != null) {
            throw InvalidCredentialsException("Inactive account user=${user.id}")
        }

        val identifier = user.email ?: user.oauthId ?: user.id.toString()
        val accessToken = jwtTokenProvider.generateAccessToken(user.id, identifier)
        val refreshToken = jwtTokenProvider.generateRefreshToken(user.id, identifier)

        user.refreshToken = refreshToken

        user.refreshFloorAt = null // 새 로그인 = 새 세션: 다른 기기의 옛 리프레시 토큰은 안 받는다(옛 동작 유지, RefreshTokenFamily)
        user.lastLoginAt = AppTime.utcNow()
        userRepository.save(user)

        return OAuthResponse(
            accessToken = accessToken,
            refreshToken = refreshToken,
            user = OAuthUserInfo(
                id = user.id,
                email = user.email,
                nickname = user.nickname,
                provider = user.oauthProvider ?: "DEVICE"
            ),
            isNewUser = isNewUser
        )
    }
}
