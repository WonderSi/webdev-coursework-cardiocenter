package com.medical.cardio.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.repository.EmployeeSessionRepository
import com.medical.cardio.support.ControllerTestBase
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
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
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.HexFormat

class LogoutControllerTest : ControllerTestBase() {
    @Autowired private lateinit var users: EmployeeRepository
    @Autowired private lateinit var tokens: EmployeeSessionRepository
    @Autowired private lateinit var passwordEncoder: PasswordEncoder
    @Autowired private lateinit var objectMapper: ObjectMapper
    @Value("\${app.jwt.secret}") private lateinit var jwtSecret: String

    private lateinit var user: EmployeeEntity
    private var otherUser: EmployeeEntity? = null

    @BeforeEach
    fun setUp() {
        user = users.save(EmployeeEntity(
            displayName = "Test Doctor",
            login = "logout-test@cardio.test",
            passwordHash = passwordEncoder.encode("TestPassword@2000")
        ))
    }

    @AfterEach
    fun tearDown() {
        otherUser?.let(::deleteEmployee)
        deleteEmployee(user)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `logout revokes current session clears cookies and can be repeated`(rememberMe: Boolean) {
        val loginCookies = login(rememberMe)
        val rawToken = loginCookies.getValue("refresh_token").value
        val sessionBefore = tokens.findByRefreshTokenHash(sha256(rawToken))!!
        val count = tokens.count()
        val csrf = csrf()
        val before = Instant.now().minusMillis(1)

        val response = mockMvc.perform(logoutRequest(rawToken, csrf))
            .andExpect(status().isOk())
            .andExpect(content().string(""))
            .andReturn().response

        val after = Instant.now().plusMillis(1)
        assertClearedCookies(response)
        val sessionAfter = tokens.findByRefreshTokenHash(sha256(rawToken))!!
        val firstRevocation = requireNotNull(sessionAfter.revokedAt)
        assertTrue(firstRevocation >= before && firstRevocation <= after)
        assertEquals(sessionBefore.id, sessionAfter.id)
        assertEquals(sessionBefore.expiresAt, sessionAfter.expiresAt)
        assertEquals(count, tokens.count())

        val repeated = mockMvc.perform(logoutRequest(rawToken, csrf))
            .andExpect(status().isOk()).andReturn().response
        assertClearedCookies(repeated)
        assertEquals(firstRevocation, tokens.findByRefreshTokenHash(sha256(rawToken))!!.revokedAt)
        mockMvc.perform(authRequest("/api/auth/refresh", rawToken, csrf))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("REFRESH_TOKEN_INVALID"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "empty", "blank", "unknown"])
    fun `logout without a known refresh still clears cookies`(state: String) {
        val rawToken = when (state) {
            "missing" -> null
            "empty" -> ""
            "blank" -> "   "
            else -> "unknown-refresh-token"
        }
        val count = tokens.count()

        val response = mockMvc.perform(logoutRequest(rawToken, csrf()))
            .andExpect(status().isOk()).andReturn().response

        assertClearedCookies(response)
        assertEquals(count, tokens.count())
    }

    @ParameterizedTest
    @ValueSource(strings = ["expired", "revoked", "blocked"])
    fun `unusable sessions can still be logged out`(state: String) {
        val issued = issueSession(user).refreshToken
        val session = tokens.findByRefreshTokenHash(sha256(issued.rawToken))!!
        val oldRevocation = session.createdAt
        when (state) {
            "expired" -> fixtureJdbc.update(
                "UPDATE employee_sessions SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day' WHERE id = ?",
                session.id,
            )
            "revoked" -> fixtureJdbc.update("UPDATE employee_sessions SET revoked_at = created_at WHERE id = ?", session.id)
            "blocked" -> { user.isBlocked = true; users.save(user) }
        }

        val response = mockMvc.perform(logoutRequest(issued.rawToken, csrf()))
            .andExpect(status().isOk()).andReturn().response

        assertClearedCookies(response)
        val stored = tokens.findByRefreshTokenHash(sha256(issued.rawToken))!!
        assertNotNull(stored.revokedAt)
        if (state == "revoked") assertEquals(oldRevocation, stored.revokedAt)
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "expired", "invalid"])
    fun `logout does not require a valid access cookie`(state: String) {
        val issued = issueSession(user).refreshToken
        val staleAccess = when (state) {
            "expired" -> expiredAccess()
            "invalid" -> "broken-access-token"
            else -> null
        }

        mockMvc.perform(logoutRequest(issued.rawToken, csrf(staleAccess), staleAccess))
            .andExpect(status().isOk())

        assertNotNull(tokens.findByRefreshTokenHash(sha256(issued.rawToken))!!.revokedAt)
    }

    @Test
    fun `logout preserves other sessions of the same user and another user`() {
        val current = issueSession(user).refreshToken
        val anotherSession = issueSession(user).refreshToken
        val foreignUser = users.save(EmployeeEntity(displayName = "Other Doctor", login = "other-logout@cardio.test", passwordHash = "test-hash"))
        otherUser = foreignUser
        val foreignSession = issueSession(foreignUser).refreshToken
        val csrf = csrf()

        mockMvc.perform(logoutRequest(current.rawToken, csrf)).andExpect(status().isOk())

        assertNotNull(tokens.findByRefreshTokenHash(sha256(current.rawToken))!!.revokedAt)
        assertNull(tokens.findByRefreshTokenHash(sha256(anotherSession.rawToken))!!.revokedAt)
        assertNull(tokens.findByRefreshTokenHash(sha256(foreignSession.rawToken))!!.revokedAt)
        mockMvc.perform(authRequest("/api/auth/refresh", anotherSession.rawToken, csrf))
            .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(user.login))
        mockMvc.perform(authRequest("/api/auth/refresh", foreignSession.rawToken, csrf))
            .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(foreignUser.login))
    }

    @Test
    fun `logout immediately revokes an already issued access token`() {
        val loginCookies = login(false)
        val copiedAccess = loginCookies.getValue("access_token").value
        val rawToken = loginCookies.getValue("refresh_token").value

        mockMvc.perform(logoutRequest(rawToken, csrf())).andExpect(status().isOk())

        mockMvc.get("/api/auth/me").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/auth/me") { cookie(Cookie("access_token", copiedAccess)) }
            .andExpect { status { isUnauthorized() } }
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "wrong", "mismatched"])
    fun `csrf failure does not revoke the session or clear authentication cookies`(state: String) {
        val issued = issueSession(user).refreshToken
        val csrf = csrf()
        val request = postRequest("/api/auth/logout").cookie(Cookie("refresh_token", issued.rawToken))
        when (state) {
            "wrong" -> request.cookie(csrf.cookie).header(csrf.headerName, "invalid-csrf")
            "mismatched" -> request.cookie(csrf.cookie).header(csrf.headerName, this.csrf().token)
        }

        val response = mockMvc.perform(request)
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"))
            .andExpect(jsonPath("$.instance").value("/api/auth/logout"))
            .andReturn().response

        assertNull(tokens.findByRefreshTokenHash(sha256(issued.rawToken))!!.revokedAt)
        assertTrue(response.getHeaders("Set-Cookie").none {
            it.startsWith("access_token=") || it.startsWith("refresh_token=")
        })
    }

    private fun assertClearedCookies(response: MockHttpServletResponse) {
        val cookies = responseCookies(response)
        assertEquals(setOf("access_token", "refresh_token"), cookies.keys)
        assertEquals("/", cookies.getValue("access_token").path)
        assertEquals("/api/auth", cookies.getValue("refresh_token").path)
        cookies.values.forEach {
            assertEquals("", it.value)
            assertEquals(0L, it.maxAge)
            assertTrue(it.isHttpOnly)
            assertFalse(it.secure)
        }
        response.getHeaders("Set-Cookie").forEach { assertTrue(it.contains("SameSite=Strict")) }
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

    private fun authRequest(path: String, rawToken: String?, csrf: CsrfState): MockHttpServletRequestBuilder {
        val request = postRequest(path).cookie(csrf.cookie).header(csrf.headerName, csrf.token)
        if (rawToken != null) request.cookie(Cookie("refresh_token", rawToken))
        return request
    }

    private fun logoutRequest(rawToken: String?, csrf: CsrfState, accessToken: String? = null): MockHttpServletRequestBuilder {
        val request = authRequest("/api/auth/logout", rawToken, csrf)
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
        response.getHeaders("Set-Cookie").associate {
            val cookie = HttpCookie.parse(it).single()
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
