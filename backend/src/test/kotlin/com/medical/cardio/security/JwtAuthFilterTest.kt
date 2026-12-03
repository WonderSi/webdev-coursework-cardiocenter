package com.medical.cardio.security

import com.medical.cardio.config.SecurityConfig
import com.medical.cardio.controller.AuthController
import com.medical.cardio.exception.InvalidTokenException
import com.medical.cardio.exception.TokenExpiredException
import com.medical.cardio.service.AuthService
import com.medical.cardio.service.LoginRateLimitService
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.http.MediaType
import org.hamcrest.Matchers
import java.util.UUID


@WebMvcTest(AuthController::class)
@Import(SecurityConfig::class, JwtAuthFilter::class, ProblemResponseWriter::class)
class JwtAuthFilterTest {

    @Test
    fun `authentication infrastructure failure returns safe internal problem`() {
        val accessSession = JwtService.AccessSession("doctor@example.com", UUID.randomUUID())
        given(jwtService.extractAccessSession("valid.token")).willReturn(accessSession)
        given(adminUserDetailsService.loadUserForSession(accessSession.login, accessSession.sessionId))
            .willThrow(IllegalStateException("jdbc:postgresql://internal-db/private"))

        mockMvc.get("/api/auth/me") {
            cookie(Cookie("access_token", "valid.token"))
        }.andExpect {
            status { isInternalServerError() }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.status") { value(500) }
            jsonPath("$.type") { value("urn:cardiocenter:problem:internal-server-error") }
            jsonPath("$.code") { value("INTERNAL_SERVER_ERROR") }
            jsonPath("$.instance") { value("/api/auth/me") }
            jsonPath("$.errors") { doesNotExist() }
            content { string(Matchers.not(Matchers.containsString("internal-db"))) }
        }
    }

    @Autowired
    lateinit var mockMvc: MockMvc

    @MockitoBean
    lateinit var jwtService: JwtService

    @MockitoBean
    lateinit var adminUserDetailsService: AdminUserDetailsService

    @MockitoBean
    lateinit var authenticationManager: AuthenticationManager

    @MockitoBean
    lateinit var authService: AuthService

    @MockitoBean
    lateinit var authCookieService: AuthCookieService

    @MockitoBean
    lateinit var loginRateLimitService: LoginRateLimitService

    @Test
    fun `invalid JWT cookie returns 401 with error body`() {
        given(jwtService.extractAccessSession("bad.token.here"))
            .willThrow(InvalidTokenException("bad token"))

        mockMvc.get("/api/auth/me") {
            cookie(Cookie("access_token", "bad.token.here"))
        }.andExpect {
            status { isUnauthorized() }
            content {
                contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            }
            jsonPath("$.type") { value("urn:cardiocenter:problem:invalid-token") }
            jsonPath("$.title") { value("Недействительный токен") }
            jsonPath("$.status") { value(401) }
            jsonPath("$.detail") { value("Войдите в систему снова.") }
            jsonPath("$.instance") { value("/api/auth/me") }
            jsonPath("$.code") { value("INVALID_TOKEN") }
            jsonPath("$.errors") { doesNotExist() }
        }
    }

    @Test
    fun `malformed JWT cookie returns 401 with error body`() {
        given(jwtService.extractAccessSession("notajwtatall"))
            .willThrow(InvalidTokenException("malformed token"))

        mockMvc.get("/api/auth/me") {
            cookie(Cookie("access_token", "notajwtatall"))
        }.andExpect {
            status { isUnauthorized() }
            content {
                contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            }
            jsonPath("$.type") { value("urn:cardiocenter:problem:invalid-token") }
            jsonPath("$.title") { value("Недействительный токен") }
            jsonPath("$.status") { value(401) }
            jsonPath("$.detail") { value("Войдите в систему снова.") }
            jsonPath("$.instance") { value("/api/auth/me") }
            jsonPath("$.code") { value("INVALID_TOKEN") }
            jsonPath("$.errors") { doesNotExist() }
        }
    }

    @Test
    fun `request without cookie to protected endpoint returns 401`() {
        mockMvc.get("/api/auth/me")
            .andExpect {
                status { isUnauthorized() }
                content {
                    contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                }
                jsonPath("$.type") { value("urn:cardiocenter:problem:authentication") }
                jsonPath("$.title") { value("Требуется авторизация") }
                jsonPath("$.status") { value(401) }
                jsonPath("$.detail") { value("Войдите в систему для выполнения запроса.") }
                jsonPath("$.instance") { value("/api/auth/me") }
                jsonPath("$.code") { value("UNAUTHORIZED") }
                jsonPath("$.errors") { doesNotExist() }
            }
    }

    @Test
    fun `expired JWT cookie returns problem details`() {
        given(jwtService.extractAccessSession("expired.token"))
            .willThrow(TokenExpiredException("Internal expiration details"))

        mockMvc.get("/api/auth/me") {
            cookie(Cookie("access_token", "expired.token"))
        }.andExpect {
            status { isUnauthorized() }
            content {
                string(Matchers.not(Matchers.containsString("Internal expiration details")))
            }
            content {
                contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            }
            jsonPath("$.type") { value("urn:cardiocenter:problem:token-expired") }
            jsonPath("$.title") { value("Сессия истекла") }
            jsonPath("$.status") { value(401) }
            jsonPath("$.detail") { value("Войдите в систему снова.") }
            jsonPath("$.instance") { value("/api/auth/me") }
            jsonPath("$.code") { value("TOKEN_EXPIRED") }
            jsonPath("$.errors") { doesNotExist() }
        }
    }

    @Test
    fun `JWT for an inactive session returns invalid token problem details`() {
        val accessSession = JwtService.AccessSession("doctor@example.com", UUID.randomUUID())
        given(jwtService.extractAccessSession("inactive-session.token")).willReturn(accessSession)

        given(adminUserDetailsService.loadUserForSession(accessSession.login, accessSession.sessionId))
            .willThrow(InvalidTokenException("Internal session details"))

        mockMvc.get("/api/auth/me") {
            cookie(Cookie("access_token", "inactive-session.token"))
        }.andExpect {
            status { isUnauthorized() }
            content {
                string(Matchers.not(Matchers.containsString("Internal session details")))
            }
            content {
                contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            }
            jsonPath("$.type") { value("urn:cardiocenter:problem:invalid-token") }
            jsonPath("$.title") { value("Недействительный токен") }
            jsonPath("$.status") { value(401) }
            jsonPath("$.detail") { value("Войдите в систему снова.") }
            jsonPath("$.instance") { value("/api/auth/me") }
            jsonPath("$.code") { value("INVALID_TOKEN") }
            jsonPath("$.errors") { doesNotExist() }
        }
    }
}
