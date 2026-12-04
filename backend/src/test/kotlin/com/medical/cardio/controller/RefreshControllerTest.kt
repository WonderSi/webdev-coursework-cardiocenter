package com.medical.cardio.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.repository.EmployeeSessionRepository
import com.medical.cardio.service.AdminService
import com.medical.cardio.support.ControllerTestBase
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import jakarta.servlet.http.Cookie
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post as postRequest
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.net.HttpCookie
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import java.util.HexFormat

class RefreshControllerTest : ControllerTestBase() {
    @Autowired private lateinit var employeeRepository: EmployeeRepository
    @Autowired private lateinit var employeeSessionRepository: EmployeeSessionRepository
    @Autowired private lateinit var admins: AdminService
    @Autowired private lateinit var passwordEncoder: PasswordEncoder
    @Autowired private lateinit var objectMapper: ObjectMapper
    @Value("\${app.jwt.secret}") private lateinit var jwtSecret: String

    private lateinit var user: EmployeeEntity

    @BeforeEach
    fun setUp() {
        user = employeeRepository.save(EmployeeEntity(
            displayName = "Test Doctor",
            login = "refresh-controller@cardio.test",
            passwordHash = passwordEncoder.encode("TestPassword@2000"),
            permissions = mutableSetOf(EmployeePermission.IMPORT_PATIENTS)
        ))
    }

    @AfterEach
    fun tearDown() {
        deleteEmployee(user)
    }

    @ParameterizedTest
    @CsvSource("false,missing", "true,missing", "false,expired", "true,expired", "false,invalid", "true,invalid")
    fun `refresh issues usable access and preserves session and cookie policy`(rememberMe: Boolean, accessState: String) {
        val loginCookies = login(rememberMe)
        val rawRefreshToken = loginCookies.getValue("refresh_token").value
        val sessionBefore = requireNotNull(employeeSessionRepository.findByRefreshTokenHash(sha256(rawRefreshToken)))
        val sessionCount = employeeSessionRepository.count()
        val staleAccess = when (accessState) {
            "expired" -> expiredAccess()
            "invalid" -> "invalid-access-token"
            else -> null
        }
        if (accessState == "expired") {
            mockMvc.get("/api/auth/me") { cookie(Cookie("access_token", staleAccess!!)) }
                .andExpect { status { isUnauthorized() }; jsonPath("$.code") { value("TOKEN_EXPIRED") } }
        }

        val csrf = csrf(staleAccess)
        val response = mockMvc.perform(refreshRequest(rawRefreshToken, csrf, staleAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value(user.login))
            .andExpect(jsonPath("$.role").value("ROLE_DOCTOR"))
            .andExpect(jsonPath("$.permissions[0]").value("IMPORT_PATIENTS"))
            .andExpect(jsonPath("$.accessToken").doesNotExist())
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andReturn().response

        val cookies = responseCookies(response)
        assertEquals(setOf("access_token", "refresh_token"), cookies.keys)
        val newAccessCookie = cookies.getValue("access_token")
        assertEquals(-1L, newAccessCookie.maxAge)
        val newRefreshCookie = cookies.getValue("refresh_token")
        assertEquals(-1L, newRefreshCookie.maxAge)
        assertEquals("/api/auth", newRefreshCookie.path)
        assertTrue(newRefreshCookie.isHttpOnly)
        assertNotEquals(rawRefreshToken, newRefreshCookie.value)
        assertEquals("/", newAccessCookie.path)
        assertTrue(newAccessCookie.isHttpOnly)
        assertTrue(response.getHeaders("Set-Cookie").all { it.contains("SameSite=Strict") })
        val lifetimeMs = jwtService.extractClaim(newAccessCookie.value) { it.expiration.time - it.issuedAt.time }
        assertEquals(900_000L, lifetimeMs)

        mockMvc.get("/api/auth/me") { cookie(Cookie("access_token", newAccessCookie.value)) }
            .andExpect { status { isOk() }; jsonPath("$.email") { value(user.login) } }

        assertNull(employeeSessionRepository.findByRefreshTokenHash(sha256(rawRefreshToken)))
        val sessionAfter = requireNotNull(employeeSessionRepository.findByRefreshTokenHash(sha256(newRefreshCookie.value)))
        assertEquals(sessionBefore.id, sessionAfter.id)
        assertEquals(sessionBefore.expiresAt, sessionAfter.expiresAt)
        assertNull(sessionAfter.revokedAt)
        assertEquals(sessionCount, employeeSessionRepository.count())
    }

    @Test
    fun `csrf bootstrap is public stateless and not cacheable`() {
        val sessionCount = employeeSessionRepository.count()
        val result = mockMvc.get("/api/auth/csrf") {
            cookie(Cookie("access_token", "broken-access"))
        }.andExpect {
            status { isOk() }
            header { string("Cache-Control", containsString("no-store")) }
            jsonPath("$.headerName") { value("X-XSRF-TOKEN") }
            jsonPath("$.token") { isNotEmpty() }
        }.andReturn()
        val response = result.response

        val cookie = responseCookies(response).getValue("XSRF-TOKEN")
        assertEquals("/api/auth", cookie.path)
        assertTrue(cookie.isHttpOnly)
        assertFalse(cookie.secure)
        assertEquals("Strict", response.getCookie("XSRF-TOKEN")!!.getAttribute("SameSite"))
        assertNull(result.request.getSession(false))
        assertEquals(sessionCount, employeeSessionRepository.count())
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "empty", "unknown", "malformed"])
    fun `invalid refresh is a uniform unauthorized problem`(tokenState: String) {
        val rawToken = when (tokenState) {
            "missing" -> null
            "empty" -> ""
            "unknown" -> "a".repeat(43)
            else -> "malformed-refresh-token"
        }
        assertRefreshRejected(rawToken)
    }

    @ParameterizedTest
    @ValueSource(strings = ["expired", "revoked", "blocked", "deleted-session"])
    fun `unusable session cannot renew access`(state: String) {
        val issued = issueSession(user).refreshToken
        val session = requireNotNull(employeeSessionRepository.findByRefreshTokenHash(sha256(issued.rawToken)))
        when (state) {
            "expired" -> fixtureJdbc.update(
                "UPDATE employee_sessions SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day' WHERE id = ?",
                session.id,
            )
            "revoked" -> fixtureJdbc.update("UPDATE employee_sessions SET revoked_at = now() WHERE id = ?", session.id)
            "blocked" -> { user.isBlocked = true; employeeRepository.save(user) }
            "deleted-session" -> employeeSessionRepository.delete(session)
        }
        assertRefreshRejected(issued.rawToken)
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "missing-header", "missing-cookie", "wrong", "mismatched"])
    fun `csrf failures reject refresh before access is issued`(state: String) {
        val rawToken = login(false).getValue("refresh_token").value
        val token = csrf()
        val request = postRequest("/api/auth/refresh").cookie(Cookie("refresh_token", rawToken))
        when (state) {
            "missing-header" -> request.cookie(token.cookie)
            "missing-cookie" -> request.header(token.headerName, token.token)
            "wrong" -> request.cookie(token.cookie).header(token.headerName, "invalid-csrf")
            "mismatched" -> request.cookie(token.cookie).header(token.headerName, csrf().token)
        }
        val response = mockMvc.perform(request)
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"))
            .andExpect(jsonPath("$.instance").value("/api/auth/refresh"))
            .andReturn().response
        assertTrue(response.getHeaders("Set-Cookie").none {
            it.startsWith("access_token=") || it.startsWith("refresh_token=")
        })
    }

    @Test
    fun `refresh uses current user role`() {
        val rawToken = login(false).getValue("refresh_token").value
        fixtureJdbc.update("UPDATE employees SET role = 'SUPER_ADMIN' WHERE id = ?", user.id)

        val response = mockMvc.perform(refreshRequest(rawToken, csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.role").value("ROLE_SUPER_ADMIN"))
            .andExpect(jsonPath("$.permissions.length()").value(EmployeePermission.entries.size))
            .andReturn().response
        val access = responseCookies(response).getValue("access_token").value
        val authorities = EmployeePermission.entries.map { it.name }.toSet() + "ROLE_SUPER_ADMIN"
        assertEquals(authorities, jwtService.extractRoles(access).toSet())
        mockMvc.get("/api/auth/me") { cookie(Cookie("access_token", access)) }.andExpect {
            status { isOk() }
            jsonPath("$.role") { value("ROLE_SUPER_ADMIN") }
            jsonPath("$.permissions.length()") { value(EmployeePermission.entries.size) }
        }
    }

    @Test
    fun `refresh returns current permissions after permissions changed`() {
        val rawToken = login(false).getValue("refresh_token").value
        admins.updateDoctorPermissions(user.id, setOf(EmployeePermission.VIEW_ANALYTICS))
        mockMvc.perform(refreshRequest(rawToken, csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.permissions.length()").value(1))
            .andExpect(jsonPath("$.permissions[0]").value("VIEW_ANALYTICS"))
    }

    @Test
    fun `rotated refresh replaces the old token without extending expiry`() {
        val rawToken = login(false).getValue("refresh_token").value
        val csrf = csrf()
        val before = requireNotNull(employeeSessionRepository.findByRefreshTokenHash(sha256(rawToken)))

        val response = mockMvc.perform(refreshRequest(rawToken, csrf))
            .andExpect(status().isOk()).andReturn().response
        val replacement = responseCookies(response).getValue("refresh_token").value
        assertRefreshRejected(rawToken)
        val after = requireNotNull(employeeSessionRepository.findByRefreshTokenHash(sha256(replacement)))
        assertEquals(before.id, after.id)
        assertEquals(before.expiresAt, after.expiresAt)
        assertNull(after.revokedAt)
    }

    @Test
    fun `access cookie alone cannot refresh a session`() {
        val accessToken = login(false).getValue("access_token").value
        mockMvc.perform(refreshRequest(null, csrf(), accessToken))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"))
    }

    private fun assertRefreshRejected(rawToken: String?) {
        val sessionCount = employeeSessionRepository.count()
        mockMvc.perform(refreshRequest(rawToken, csrf()))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"))
            .andExpect(jsonPath("$.status").value(401))
            .andExpect(jsonPath("$.instance").value("/api/auth/refresh"))
            .andExpect(jsonPath("$.errors").doesNotExist())
            .andExpect(header().doesNotExist("Set-Cookie"))
        assertEquals(sessionCount, employeeSessionRepository.count())
    }

    private data class CsrfState(val cookie: Cookie, val headerName: String, val token: String)

    private fun csrf(staleAccess: String? = null): CsrfState {
        val response = mockMvc.get("/api/auth/csrf") {
            if (staleAccess != null) cookie(Cookie("access_token", staleAccess))
        }.andExpect { status { isOk() } }.andReturn().response
        val body = objectMapper.readTree(response.contentAsString)
        val cookie = responseCookies(response).getValue("XSRF-TOKEN")
        return CsrfState(Cookie(cookie.name, cookie.value), body.path("headerName").asText(), body.path("token").asText())
    }

    private fun refreshRequest(rawToken: String?, csrf: CsrfState, accessToken: String? = null): MockHttpServletRequestBuilder {
        val request = postRequest("/api/auth/refresh").cookie(csrf.cookie).header(csrf.headerName, csrf.token)
        if (rawToken != null) request.cookie(Cookie("refresh_token", rawToken))
        if (accessToken != null) request.cookie(Cookie("access_token", accessToken))
        return request
    }

    private fun login(rememberMe: Boolean): Map<String, HttpCookie> {
        val response = mockMvc.post("/api/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"${user.login}","password":"TestPassword@2000","rememberMe":$rememberMe}"""
        }.andExpect { status { isOk() } }.andReturn().response
        return responseCookies(response)
    }

    private fun responseCookies(response: MockHttpServletResponse): Map<String, HttpCookie> =
        response.getHeaders("Set-Cookie").associate { header ->
            val cookie = HttpCookie.parse(header).single()
            cookie.name to cookie
        }

    private fun expiredAccess(): String = Jwts.builder()
        .subject(user.login)
        .issuedAt(Date(System.currentTimeMillis() - 3_600_000))
        .expiration(Date(System.currentTimeMillis() - 60_000))
        .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(jwtSecret)))
        .compact()

    private fun sha256(rawToken: String): String = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(rawToken.toByteArray(Charsets.UTF_8))
    )
}
