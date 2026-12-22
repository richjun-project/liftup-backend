package com.richjun.liftupai.domain.auth.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.richjun.liftupai.domain.auth.dto.DeviceLoginRequest
import com.richjun.liftupai.domain.auth.dto.DeviceRegisterRequest
import com.richjun.liftupai.domain.auth.dto.RegisterRequest
import com.richjun.liftupai.domain.auth.entity.DeviceSession
import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.auth.repository.DeviceSessionRepository
import com.richjun.liftupai.domain.auth.repository.UserRepository
import com.richjun.liftupai.global.exception.UnsupportedDeviceIdException
import com.richjun.liftupai.global.security.JwtTokenProvider
import com.richjun.liftupai.global.util.ValidationUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.Optional

/** 안드로이드 Build.ID 는 같은 펌웨어의 모든 폰이 같다 — 기기 식별자로 받지 않는다(남의 계정에 로그인된다) */
class AuthDeviceBuildIdTest {
    private val users = mockk<UserRepository>(relaxed = true)
    private val jwt = mockk<JwtTokenProvider>(relaxed = true)
    private val sessions = mockk<DeviceSessionRepository> {
        every { findByUserAndDeviceId(any(), any()) } returns Optional.empty()
        every { save(any<DeviceSession>()) } answers { firstArg() }
    }
    private val service = AuthService(
        users, sessions, mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), jwt, ValidationUtil(), ObjectMapper()
    )

    private val buildIds = listOf("UP1A.231005.007", "TP1A.220624.014", "AP2A.240805.005.F1", "OPR6.170623.013", "ap2a.240805.005_b1")

    @Test
    fun `Build ID 로는 기기 로그인할 수 없다`() {
        every { users.findByDeviceIdWithProfile(any()) } returns Optional.of(User(id = 7, deviceId = "x", nickname = "victim"))
        buildIds.forEach { id ->
            assertThrows(UnsupportedDeviceIdException::class.java, { service.loginDevice(DeviceLoginRequest(id)) }, id)
        }
    }

    @Test
    fun `Build ID 로는 기기 가입도 이메일형 기기 가입도 할 수 없다`() {
        buildIds.forEach { id ->
            assertThrows(UnsupportedDeviceIdException::class.java, {
                service.registerDevice(DeviceRegisterRequest(deviceId = id, nickname = "n", experienceLevel = "beginner", goals = emptyList(), ptStyle = "GAME_MASTER"))
            }, id)
            assertThrows(UnsupportedDeviceIdException::class.java, {
                service.register(RegisterRequest(email = "$id@device.liftup.ai", password = "Device_$id"))
            }, id)
        }
        verify(exactly = 0) { users.save(any()) }
    }

    @Test
    fun `iOS UUID 와 설치 UUID 는 그대로 로그인된다`() {
        val id = "6F9619FF-8B86-D011-B42D-00C04FC964FF"
        val user = User(id = 7, deviceId = id, nickname = "me")
        every { users.findByDeviceIdWithProfile(id) } returns Optional.of(user)
        every { users.save(any()) } returns user
        assertEquals(7L, service.loginDevice(DeviceLoginRequest(id)).user.id)
    }
}
