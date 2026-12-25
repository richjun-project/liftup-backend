package com.richjun.liftupai.domain.auth.service

import com.richjun.liftupai.domain.auth.dto.*
import com.richjun.liftupai.domain.auth.entity.*
import com.richjun.liftupai.domain.user.entity.*
import com.richjun.liftupai.domain.user.dto.BodyInfoDto
import com.richjun.liftupai.domain.user.dto.SubscriptionDto
import com.richjun.liftupai.global.exception.DuplicateResourceException
import com.richjun.liftupai.global.exception.InvalidCredentialsException
import com.richjun.liftupai.global.exception.ResourceNotFoundException
import com.richjun.liftupai.global.exception.UnsupportedDeviceIdException
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.domain.auth.repository.DeviceSessionRepository
import com.richjun.liftupai.domain.user.repository.UserProfileRepository
import com.richjun.liftupai.domain.user.repository.UserSettingsRepository
import com.richjun.liftupai.domain.user.service.StrengthAssessmentEstimator
import com.richjun.liftupai.global.i18n.ErrorLocalization
import com.richjun.liftupai.global.security.JwtTokenProvider
import com.richjun.liftupai.global.util.ValidationUtil
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import com.richjun.liftupai.global.time.AppTime
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.time.LocalDateTime
import com.fasterxml.jackson.databind.ObjectMapper

@Service
@Transactional
class AuthService(
    private val userRepository: UserRepository,
    private val deviceSessionRepository: DeviceSessionRepository,
    private val userProfileRepository: UserProfileRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val passwordEncoder: PasswordEncoder,
    private val jwtTokenProvider: JwtTokenProvider,
    private val validationUtil: ValidationUtil,
    private val objectMapper: ObjectMapper
) {
    private val log = org.slf4j.LoggerFactory.getLogger(AuthService::class.java)

    private fun resolveLocale(): String {
        val attributes = RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes
        val acceptLanguage = attributes?.request?.getHeader("Accept-Language") ?: return "en"
        val primary = acceptLanguage.split(",").firstOrNull()?.trim()?.split(";")?.firstOrNull()?.trim() ?: return "en"
        return when {
            primary.startsWith("ko") -> "ko"
            primary.startsWith("ja") -> "ja"
            else -> "en"
        }
    }

    fun register(request: RegisterRequest): AuthResponse {
        val locale = resolveLocale()

        // 이메일 유효성 검증
        if (!validationUtil.isValidEmail(request.email)) {
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_email_format", locale))
        }

        // 디바이스 계정 여부 확인
        val isDeviceAccount = validationUtil.isDeviceAccount(request.email)

        var email = request.email

        // 디바이스 계정인 경우 디바이스 ID 검증
        if (isDeviceAccount) {
            val deviceId = validationUtil.extractDeviceIdFromEmail(request.email)
            if (!validationUtil.isValidDeviceId(deviceId)) {
                throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_device_id", locale))
            }
            // Build.ID 로 만든 이메일은 여러 폰이 같고 비밀번호도 짐작된다 — 계정마다 고유한 값으로 바꾼다
            if (validationUtil.isAndroidBuildId(deviceId)) {
                email = validationUtil.createDeviceEmail(uniqueDeviceId(deviceId!!))
            }
        }

        // 이메일 중복 확인
        if (userRepository.existsByEmail(email)) {
            throw DuplicateResourceException(ErrorLocalization.message("error.email_already_in_use", locale))
        }

        // 새 사용자 생성 — 닉네임이 없으면 소셜 가입과 같이 이메일 앞부분을 임시로 쓰고, 온보딩에서 바뀐다
        val nickname = request.nickname?.trim()?.takeIf { it.isNotEmpty() }
            ?: email.substringBefore("@").take(20).takeIf { it.isNotBlank() }
            ?: ErrorLocalization.message("user.default_nickname", locale)
        val user = User(
            email = email,
            password = passwordEncoder.encode(request.password),
            nickname = nickname,
            isDeviceAccount = isDeviceAccount,
            emailVerified = isDeviceAccount // 디바이스 계정은 자동 인증
        )

        // 디바이스 계정인 경우 디바이스 정보 저장
        if (isDeviceAccount) {
            val deviceId = validationUtil.extractDeviceIdFromEmail(email)
            user.deviceId = deviceId
            if (request.deviceInfo != null) {
                user.deviceInfo = objectMapper.writeValueAsString(request.deviceInfo)
            }
        }

        // 기본 프로필 생성
        val profile = UserProfile(
            user = user,
            bodyInfo = null,
            goals = mutableSetOf(),
            ptStyle = PTStyle.GAME_MASTER,
            experienceLevel = ExperienceLevel.BEGINNER
        )
        user.profile = profile

        val savedUser = userRepository.save(user)

        // JWT 토큰 생성
        val accessToken = jwtTokenProvider.generateAccessToken(savedUser.id, savedUser.email ?: savedUser.deviceId ?: savedUser.id.toString())
        val refreshToken = jwtTokenProvider.generateRefreshToken(savedUser.id, savedUser.email ?: savedUser.deviceId ?: savedUser.id.toString())

        // Refresh token 저장
        savedUser.refreshToken = refreshToken
        savedUser.refreshFloorAt = null // 새 로그인 = 새 세션: 다른 기기의 옛 리프레시 토큰은 안 받는다(옛 동작 유지, RefreshTokenFamily)
        userRepository.save(savedUser)

        return AuthResponse(
            userId = savedUser.id,
            accessToken = accessToken,
            refreshToken = refreshToken
        )
    }

    fun login(request: LoginRequest): AuthResponse {
        val locale = resolveLocale()

        // 실패 이유는 로그에만 남긴다(응답은 같은 문구) — 이메일·비밀번호는 안 남기고 도메인·사용자 id 만.
        // 2026-12-17 Play 로봇이 2.0.4 심사 중 이메일 로그인 401 을 60번 내고 같은 이메일로 가입 409 → Google 로그인으로 넘어갔다.
        // 심사 계정(play.review@) 비밀번호가 콘솔과 어긋났는지 로그로 가릴 수 없었다.
        val domain = request.email.substringAfter('@', "").lowercase().take(40)
        val user = userRepository.findByEmailWithProfile(request.email)
            .orElseThrow {
                log.info("[AUTH] login failed reason=no_user domain={}", domain)
                InvalidCredentialsException(ErrorLocalization.message("error.invalid_credentials", locale))
            }

        // 디바이스 계정인 경우 디바이스 세션 업데이트
        if (user.isDeviceAccount && user.deviceId != null) {
            updateDeviceSession(user, request.deviceInfo)
        }

        if (!passwordEncoder.matches(request.password, user.password)) {
            log.info("[AUTH] login failed reason=bad_password user={} domain={}", user.id, domain)
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_credentials", locale))
        }

        if (!user.isActive) {
            log.info("[AUTH] login failed reason=inactive user={} domain={}", user.id, domain)
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_credentials", locale))
        }

        // 마지막 로그인 시간 업데이트
        user.lastLoginAt = AppTime.utcNow()

        // JWT 토큰 생성
        val accessToken = jwtTokenProvider.generateAccessToken(user.id, user.email ?: user.deviceId ?: user.id.toString())
        val refreshToken = jwtTokenProvider.generateRefreshToken(user.id, user.email ?: user.deviceId ?: user.id.toString())

        // Refresh token 저장
        user.refreshToken = refreshToken
        user.refreshFloorAt = null // 새 로그인 = 새 세션: 다른 기기의 옛 리프레시 토큰은 안 받는다(옛 동작 유지, RefreshTokenFamily)
        userRepository.save(user)

        val profileDto = user.profile?.let { profile ->
            UserProfileDto(
                userId = user.id,
                email = user.email ?: "",
                nickname = user.nickname,
                level = profile.experienceLevel.name,
                joinDate = AppTime.formatUtcRequired(user.joinDate),
                goals = profile.goals.map { it.name },
                ptStyle = profile.ptStyle.name,
                subscription = SubscriptionDto(),
                isDeviceAccount = user.isDeviceAccount,
                deviceRegisteredAt = if (user.isDeviceAccount) AppTime.formatUtcRequired(user.joinDate) else null
            )
        }

        return AuthResponse(
            userId = user.id,
            accessToken = accessToken,
            refreshToken = refreshToken,
            profile = profileDto
        )
    }

    fun refreshToken(request: RefreshTokenRequest): AuthResponse {
        val locale = resolveLocale()

        // 응답 본문은 GlobalExceptionHandler 가 공통 인증 실패 문구로 내보낸다. 여기 메시지는 로그 구분용.
        if (!jwtTokenProvider.validateToken(request.refreshToken)) {
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_refresh_token", locale))
        }
        // 액세스 토큰(수명 1시간)은 여기서 걸린다
        val claims = jwtTokenProvider.parseRefreshToken(request.refreshToken)
            ?: throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_refresh_token", locale))

        // 저장된 토큰과 같으면 그대로, 아니면 '가족' 규칙(갱신 응답을 못 받은 앱의 직전 토큰) — RefreshTokenFamily
        val user = userRepository.findByRefreshToken(request.refreshToken).orElse(null)
            ?: userRepository.findById(claims.userId).orElse(null)
                ?.takeIf { RefreshTokenFamily.accepts(it, claims) }
                ?.also { log.info("[AUTH] refresh accepted by family user={} iat={} floor={}", it.id, claims.issuedAt, it.refreshFloorAt) }
            ?: run {
                log.info("[AUTH] refresh rejected user={} iat={}", claims.userId, claims.issuedAt)
                throw InvalidCredentialsException(ErrorLocalization.message("error.refresh_token_mismatch", locale))
            }

        if (!user.isActive || user.deletedAt != null) {
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_refresh_token", locale))
        }

        val accessToken = jwtTokenProvider.generateAccessToken(user.id, user.email ?: user.deviceId ?: user.id.toString())
        val newRefreshToken = jwtTokenProvider.generateRefreshToken(user.id, user.email ?: user.deviceId ?: user.id.toString())

        user.refreshFloorAt = RefreshTokenFamily.nextFloor(user.refreshFloorAt, claims.issuedAt)
        user.refreshToken = newRefreshToken
        // 리프레시는 활성 사용자의 유일한 주기적 인증 접점 — DAU 측정을 위해 여기서도 갱신한다
        user.lastLoginAt = AppTime.utcNow()
        userRepository.save(user)

        return AuthResponse(
            userId = user.id,
            accessToken = accessToken,
            refreshToken = newRefreshToken
        )
    }

    fun logout(userId: Long) {
        val locale = resolveLocale()

        val user = userRepository.findById(userId)
            .orElseThrow { ResourceNotFoundException(ErrorLocalization.message("error.user_not_found", locale)) }

        user.refreshToken = null
        user.refreshFloorAt = null // 로그아웃 뒤엔 어떤 옛 리프레시 토큰도 안 받는다
        userRepository.save(user)
    }

    fun checkNickname(nickname: String): Boolean {
        return !userRepository.existsByNickname(nickname)
    }

    fun checkExistingDevice(deviceId: String): Boolean {
        return userRepository.existsByDeviceId(deviceId)
    }

    fun registerDevice(request: DeviceRegisterRequest): DeviceAuthResponse {
        val locale = resolveLocale()

        // 디바이스 ID 유효성 검증
        if (!validationUtil.isValidDeviceId(request.deviceId)) {
            throw IllegalArgumentException(ErrorLocalization.message("error.invalid_device_id", locale))
        }

        // 옛 안드로이드 앱은 Build.ID 를 보낸다 — 가입은 받되 계정마다 고유한 id 를 지어 저장한다(앱은 응답의 값을 쓰지 않는다)
        val deviceId = if (validationUtil.isAndroidBuildId(request.deviceId)) uniqueDeviceId(request.deviceId) else request.deviceId

        // 디바이스 ID로 기존 사용자 확인
        if (userRepository.existsByDeviceId(deviceId)) {
            throw DuplicateResourceException(ErrorLocalization.message("error.device_already_registered", locale))
        }

        // 새 사용자 생성 (이메일/비밀번호 없음)
        val user = User(
            email = null,
            password = null,
            nickname = request.nickname,
            deviceId = deviceId,
            deviceInfo = request.deviceInfo?.let { objectMapper.writeValueAsString(it) },
            isDeviceAccount = true,
            emailVerified = true // 디바이스 계정은 자동 인증
        )

        // Experience Level 설정
        user.level = try {
            UserLevel.valueOf(request.experienceLevel.uppercase())
        } catch (e: Exception) {
            UserLevel.BEGINNER
        }

        // 프로필 생성
        val profile = UserProfile(
            user = user,
            bodyInfo = request.bodyInfo?.let {
                BodyInfo(
                    height = it.height ?: 0.0,
                    weight = it.weight ?: 0.0,
                    bodyFat = it.bodyFat,
                    muscleMass = it.muscleMass
                )
            },
            goals = mutableSetOf(),
            ptStyle = try {
                PTStyle.valueOf(request.ptStyle.uppercase())
            } catch (e: Exception) {
                PTStyle.GAME_MASTER
            },
            experienceLevel = try {
                ExperienceLevel.valueOf(request.experienceLevel.uppercase())
            } catch (e: Exception) {
                ExperienceLevel.BEGINNER
            }
        )

        // Workout preferences 설정
        request.workoutPreferences?.let { prefs ->
            profile.weeklyWorkoutDays = prefs.weeklyDays
            profile.workoutSplit = prefs.workoutSplit
            profile.preferredWorkoutTime = prefs.preferredWorkoutTime ?: "evening"
            profile.workoutDuration = prefs.workoutDuration
            profile.availableEquipment.clear()
            profile.availableEquipment.addAll(prefs.availableEquipment)
        }

        // Goals 설정
        // 앱의 세부 목표(굵은 팔·식스팩 등)도 가까운 서버 목표로 — 예전엔 전부 GENERAL_FITNESS 로 뭉개졌다
        val parsedGoals = com.richjun.liftupai.domain.user.util.FitnessGoalMapper.parseAll(request.goals)
        profile.goals.addAll(parsedGoals.ifEmpty { if (request.goals.isNotEmpty()) setOf(FitnessGoal.GENERAL_FITNESS) else emptySet() })

        // Body info 추가 설정
        request.bodyInfo?.let { bodyInfo ->
            profile.age = bodyInfo.age
            profile.gender = bodyInfo.gender ?: "unknown"
        }

        // Save injuries to profile (used by ProgramEnrollmentService for auto-overrides)
        // Store as "bodyPart:severity" so InjuryFilterService can apply severity-aware filtering
        request.injuries?.let { injuries ->
            profile.injuries.clear()
            profile.injuries.addAll(injuries.map { "${it.bodyPart}:${it.effectiveSeverity}" })
        }

        // Compute initial 1RM estimates from bodyweight strength assessment
        request.strengthAssessment?.takeIf { it.isNotEmpty() }?.let { assessment ->
            profile.strengthTestCompleted = true
            val estimatedMaxes = StrengthAssessmentEstimator.estimateMaxes(
                assessment = assessment,
                bodyWeightKg = request.bodyInfo?.weight,
                gender = profile.gender,
                age = profile.age,
                experienceLevel = profile.experienceLevel,
            )
            if (estimatedMaxes.isNotEmpty()) {
                profile.estimatedMaxes = objectMapper.writeValueAsString(estimatedMaxes)
            }
        }

        // Notification 설정
        profile.notificationEnabled = request.notificationEnabled

        user.profile = profile

        val savedUser = userRepository.save(user)

        // 디바이스 세션 생성
        val deviceSession = DeviceSession(
            user = savedUser,
            deviceId = deviceId,
            deviceInfo = request.deviceInfo?.let { objectMapper.writeValueAsString(it) }
        )
        deviceSessionRepository.save(deviceSession)
        log.info("[Funnel] signup: provider=DEVICE userId=${savedUser.id}")

        // JWT 토큰 생성
        val accessToken = jwtTokenProvider.generateAccessToken(savedUser.id, savedUser.deviceId ?: savedUser.id.toString())
        val refreshToken = jwtTokenProvider.generateRefreshToken(savedUser.id, savedUser.deviceId ?: savedUser.id.toString())

        // Refresh token 저장
        savedUser.refreshToken = refreshToken
        savedUser.refreshFloorAt = null // 새 로그인 = 새 세션: 다른 기기의 옛 리프레시 토큰은 안 받는다(옛 동작 유지, RefreshTokenFamily)
        userRepository.save(savedUser)

        return DeviceAuthResponse(
            user = DeviceUserDto(
                id = savedUser.id,
                deviceId = savedUser.deviceId!!,
                nickname = savedUser.nickname,
                isDeviceAccount = true,
                deviceRegisteredAt = AppTime.formatUtcRequired(savedUser.joinDate)
            ),
            accessToken = accessToken,
            refreshToken = refreshToken
        )
    }

    fun loginDevice(request: DeviceLoginRequest): DeviceAuthResponse {
        val locale = resolveLocale()

        rejectSharedDeviceId(request.deviceId, locale)

        // 디바이스 ID로 사용자 조회
        val user = userRepository.findByDeviceIdWithProfile(request.deviceId)
            .orElseThrow { ResourceNotFoundException(ErrorLocalization.message("error.device_not_registered", locale)) }

        if (!user.isActive) {
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_credentials", locale))
        }

        // 마지막 로그인 시간 업데이트
        user.lastLoginAt = AppTime.utcNow()

        // JWT 토큰 생성
        val accessToken = jwtTokenProvider.generateAccessToken(user.id, user.deviceId ?: user.id.toString())
        val refreshToken = jwtTokenProvider.generateRefreshToken(user.id, user.deviceId ?: user.id.toString())

        // Refresh token 저장
        user.refreshToken = refreshToken
        user.refreshFloorAt = null // 새 로그인 = 새 세션: 다른 기기의 옛 리프레시 토큰은 안 받는다(옛 동작 유지, RefreshTokenFamily)
        userRepository.save(user)

        // 디바이스 세션 업데이트
        updateDeviceSession(user, null)

        return DeviceAuthResponse(
            user = DeviceUserDto(
                id = user.id,
                deviceId = user.deviceId!!,
                nickname = user.nickname,
                isDeviceAccount = user.isDeviceAccount,
                deviceRegisteredAt = AppTime.formatUtcRequired(user.joinDate)
            ),
            accessToken = accessToken,
            refreshToken = refreshToken
        )
    }

    private fun uniqueDeviceId(shared: String): String {
        log.info("[AUTH] shared Android build id replaced build={}", shared)
        return "legacy-android-${java.util.UUID.randomUUID()}"
    }

    private fun rejectSharedDeviceId(deviceId: String?, locale: String) {
        if (validationUtil.isAndroidBuildId(deviceId)) {
            throw UnsupportedDeviceIdException(ErrorLocalization.message("error.invalid_device_id", locale))
        }
    }

    private fun updateDeviceSession(user: User, deviceInfo: Any?) {
        val deviceId = user.deviceId ?: return

        val existingSession = deviceSessionRepository.findByUserAndDeviceId(user, deviceId)

        if (existingSession.isPresent) {
            val session = existingSession.get()
            session.isActive = true
            session.updatedAt = AppTime.utcNow()
            // Note: deviceInfo is immutable in data class, so we can't update it
            deviceSessionRepository.save(session)
        } else {
            val newSession = DeviceSession(
                user = user,
                deviceId = deviceId,
                deviceInfo = deviceInfo?.let { objectMapper.writeValueAsString(it) }
            )
            deviceSessionRepository.save(newSession)
        }
    }

    fun reactivateAccount(email: String, password: String): Map<String, Any> {
        val locale = resolveLocale()

        val user = userRepository.findByEmail(email)
            .orElseThrow { InvalidCredentialsException(ErrorLocalization.message("error.invalid_credentials", locale)) }

        // 비밀번호 확인
        if (!passwordEncoder.matches(password, user.password)) {
            throw InvalidCredentialsException(ErrorLocalization.message("error.invalid_credentials", locale))
        }

        // 활성 계정인지 확인
        if (user.isActive) {
            throw IllegalStateException(ErrorLocalization.message("error.account_already_active", locale))
        }

        // 탈퇴 후 30일 경과 확인
        user.deletedAt?.let { deletedAt ->
            val daysSinceDeleted = java.time.Duration.between(deletedAt, AppTime.utcNow()).toDays()
            if (daysSinceDeleted > 30) {
                throw IllegalStateException(ErrorLocalization.message("error.account_recovery_expired", locale))
            }
        }

        // 사용자 재활성화
        user.isActive = true
        user.deletedAt = null

        userRepository.save(user)

        return mapOf(
            "success" to true,
            "message" to ErrorLocalization.message("error.account_reactivated", locale)
        )
    }

    private fun mapToProfileDto(user: User, profile: UserProfile): UserProfileDto {
        return UserProfileDto(
            userId = user.id,
            email = user.email ?: "",
            nickname = user.nickname,
            level = profile.experienceLevel.name,
            joinDate = AppTime.formatUtcRequired(user.joinDate),
            bodyInfo = profile.bodyInfo?.let {
                BodyInfoDto(
                    height = it.height,
                    weight = it.weight,
                    bodyFat = it.bodyFat,
                    muscleMass = it.muscleMass,
                    age = null,
                    gender = null
                )
            },
            goals = profile.goals.map { it.name },
            ptStyle = profile.ptStyle.name,
            subscription = SubscriptionDto(),  // 프로토타입이므로 기본값 사용
            isDeviceAccount = user.isDeviceAccount,
            deviceRegisteredAt = if (user.isDeviceAccount) AppTime.formatUtcRequired(user.joinDate) else null
        )
    }
}
