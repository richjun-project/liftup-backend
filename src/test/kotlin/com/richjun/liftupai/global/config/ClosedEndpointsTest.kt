package com.richjun.liftupai.global.config

import com.richjun.liftupai.domain.auth.entity.User
import com.richjun.liftupai.domain.subscription.repository.SubscriptionRepository
import com.richjun.liftupai.domain.workout.api.ApiTestSupport
import jakarta.servlet.Filter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext

/** 로그인만 하면 누구나 부를 수 있던 관리자 길과 공짜 PRO 길(2026-12-17). 실제 보안 필터를 켜고 본다. */
class ClosedEndpointsTest : ApiTestSupport() {
    @Autowired private lateinit var web: WebApplicationContext
    @Autowired @Qualifier("springSecurityFilterChain") private lateinit var security: Filter
    @Autowired private lateinit var subscriptions: SubscriptionRepository

    private val secured by lazy {
        MockMvcBuilders.webAppContextSetup(web).addFilters<DefaultMockMvcBuilder>(security).build()
    }

    /** 테스트 JWT 비밀키가 짧아 실제 토큰은 못 만든다 — 필터가 토큰을 확인한 뒤와 같은 자리에 로그인 사용자를 넣는다 */
    private fun status(request: MockHttpServletRequestBuilder, user: User?): Int = secured.perform(
        request.contentType(MediaType.APPLICATION_JSON).also { r ->
            if (user == null) return@also
            loginAs(user)
            r.requestAttr(RequestAttributeSecurityContextRepository.DEFAULT_REQUEST_ATTR_NAME, SecurityContextImpl(SecurityContextHolder.getContext().authentication))
            SecurityContextHolder.clearContext()
        }
    ).andReturn().response.status

    @Test
    fun `로그인한 사용자도 앱 버전 등록·수정·점검 모드를 부를 수 없고, 앱이 쓰는 버전 확인은 된다`() {
        val user = newUser("closed-version")
        assertEquals(200, status(get("/api/subscription/status"), user), "로그인은 유효하다")
        for (r in listOf(
            { post("/api/version/maintenance?platform=IOS&enabled=true") }, { post("/api/version").content("{}") },
            { put("/api/version/1").content("{}") }, { delete("/api/version/1") },
        )) {
            assertEquals(403, status(r(), user))
            assertTrue(status(r(), null) in setOf(401, 403))
        }
        val check = status(post("/api/version/check").content("""{"platform":"IOS","current_version":"2.0.2","current_build":85}"""), null)
        assertFalse(check in setOf(401, 403), "앱의 버전 확인은 로그인 전에도 열려 있다: $check")
    }

    @Test
    fun `영수증 없이 PRO 를 받던 길이 없다`() {
        val user = newUser("closed-pro")
        val status = status(post("/api/subscription/subscribe").content("""{"plan":"PRO","payment_method":"x"}"""), user)
        assertTrue(status >= 400, "status=$status")
        assertTrue(subscriptions.findByUser_Id(user.id).isEmpty)
    }
}
