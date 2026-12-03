package com.medical.cardio.controller

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.BaseIntegrationTest
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.Role
import com.medical.cardio.repository.EmployeeRepository
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import kotlin.test.assertNotNull

@SpringBootTest(classes = [EmployeeAuthIntegrationTest.AuthTestConfiguration::class])
@AutoConfigureMockMvc
@ActiveProfiles("employee-web-test")
class AdminControllerTest : BaseIntegrationTest() {
    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var json: ObjectMapper

    @Autowired
    private lateinit var employeeRepository: EmployeeRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    private lateinit var doctorUser: EmployeeEntity
    private lateinit var extendedUser: EmployeeEntity

    @BeforeEach
    fun setUp() {
        doctorUser = employeeRepository.save(
            EmployeeEntity(
                displayName = "Test Doctor",
                login = "admin-doctor@cardio.ru",
                passwordHash = passwordEncoder.encode("ValidPass@2000"),
                role = Role.DOCTOR
            )
        )
        extendedUser = employeeRepository.save(
            EmployeeEntity(
                displayName = "Test Admin",
                login = "admin-extended@cardio.ru",
                passwordHash = passwordEncoder.encode("ValidPass@2000"),
                role = Role.SUPER_ADMIN
            )
        )
    }

    @AfterEach
    fun tearDown() {
        for (login in listOf(doctorUser.login, extendedUser.login, "doctor@example.com")) {
            val employee = employeeRepository.findByLogin(login) ?: continue
            jdbc.update("DELETE FROM employee_sessions WHERE employee_id = ?", employee.id)
            employeeRepository.delete(employee)
        }
    }

    @Test
    fun `resetPassword revokes every doctor session and accepts the new password`() {
        val cookie = authCookie(extendedUser)
        val sessions = List(2) { loginAs(doctorUser) }
        mockMvc.post("/api/admin/super-admin/users/${doctorUser.id}/reset-password") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"newPassword":"NewValidPassword@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isOk() }
        }
        sessions.forEach(::assertRevoked)
        mockMvc.get("/api/auth/me") { cookie(cookie) }.andExpect { status { isOk() } }
        login(doctorUser, "ValidPass@2000").andExpect { status { isUnauthorized() } }
        loginAs(doctorUser, "NewValidPassword@2000")
    }

    @Test
    fun `resetPassword with DOCTOR role returns 403`() {
        val cookie = authCookie(doctorUser)
        mockMvc.post("/api/admin/super-admin/users/${extendedUser.id}/reset-password") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"newPassword":"NewValidPassword@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isForbidden() }
        }
    }

    @Test
    fun `resetPassword with password too short returns 400`() {
        val cookie = authCookie(extendedUser)
        mockMvc.post("/api/admin/super-admin/users/${doctorUser.id}/reset-password") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"newPassword":"short"}"""
            cookie(cookie)
        }.andExpect {
            status { isBadRequest() }
        }
    }

    @Test
    fun `resetPassword with non-existent user returns 404`() {
        val cookie = authCookie(extendedUser)
        mockMvc.post("/api/admin/super-admin/users/${Long.MAX_VALUE}/reset-password") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"newPassword":"NewValidPassword@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isNotFound() }
        }
    }

    @Test
    fun `resetPassword without token returns 401`() {
        mockMvc.post("/api/admin/super-admin/users/${doctorUser.id}/reset-password") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"newPassword":"NewValidPassword@2000"}"""
        }.andExpect {
            status { isUnauthorized() }
        }
    }

    @Test
    fun `getDoctors with SUPER_ADMIN returns 200`() {
        val cookie = authCookie(extendedUser)
        mockMvc.get("/api/admin/super-admin/doctors") {
            cookie(cookie)
        }.andExpect {
            status { isOk() }
            content {
                json(
                    """[{"id":${doctorUser.id},"email":"${doctorUser.login}","displayName":"${doctorUser.displayName}","isBlocked":false,"permissions":[]}]""",
                    JsonCompareMode.STRICT
                )
            }
        }
    }

    @Test
    fun `getDoctors with DOCTOR role returns 403`() {
        val cookie = authCookie(doctorUser)
        mockMvc.get("/api/admin/super-admin/doctors") {
            cookie(cookie)
        }.andExpect {
            status { isForbidden() }
            content {
                contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            }
            jsonPath("$.type") { value("urn:cardiocenter:problem:forbidden") }
            jsonPath("$.title") { value("Доступ запрещён") }
            jsonPath("$.status") { value(403) }
            jsonPath("$.detail") { value("Недостаточно прав для выполнения запроса.") }
            jsonPath("$.instance") { value("/api/admin/super-admin/doctors") }
            jsonPath("$.code") { value("FORBIDDEN") }
            jsonPath("$.errors") { doesNotExist() }
        }
    }

    @Test
    fun `getDoctors without token returns 401`() {
        mockMvc.get("/api/admin/super-admin/doctors")
            .andExpect {
                status { isUnauthorized() }
            }
    }

    @Test
    fun `createDoctor with DOCTOR role returns 403` () {
        val cookie = authCookie(doctorUser)
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"doctor@example.com","password":"ValidPass@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isForbidden() }
        }
    }

    @Test
    fun `createDoctor without token returns 401` () {
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"doctor@example.com","password":"ValidPass@2000"}"""
        }.andExpect {
            status { isUnauthorized() }
        }
    }

    @Test
    fun `createDoctor with SUPER_ADMIN returns 201` () {
        val cookie = authCookie(extendedUser)
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"doctor@example.com","password":"ValidPass@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isCreated() }
            jsonPath("$.permissions") { isEmpty() }
        }

        val savedDoctor = employeeRepository.findByLogin("doctor@example.com")
            ?: error("Созданный врач не найден в БД")

        assertEquals(Role.DOCTOR, savedDoctor.role)
        assertTrue(passwordEncoder.matches("ValidPass@2000", savedDoctor.passwordHash))
    }

    @Test
    fun `createDoctor with existing email returns 400` () {
        val cookie = authCookie(extendedUser)
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"${doctorUser.login}","password":"ValidPass@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isBadRequest() }
        }
    }

    @Test
    fun `createDoctor with invalid email returns 400` () {
        val cookie = authCookie(extendedUser)
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"invalid-email","password":"ValidPass@2000"}"""
            cookie(cookie)
        }.andExpect {
            status { isBadRequest() }
        }
    }

    @Test
    fun `createDoctor with short password returns 400` () {
        val cookie = authCookie(extendedUser)
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"doctor@example.com","password":"short"}"""
            cookie(cookie)
        }.andExpect {
            status { isBadRequest() }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "   ", "omitted"])
    fun `createDoctor requires a nonblank display name`(displayName: String) {
        val request = json.createObjectNode().put("email", "doctor@example.com").put("password", "ValidPass@2000")
        if (displayName != "omitted") request.put("displayName", displayName)
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = request.toString()
            cookie(authCookie(extendedUser))
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `createDoctor enforces the display name length`() {
        val cookie = authCookie(extendedUser)
        for ((length, expectedStatus) in listOf(201 to 400, 200 to 201)) {
            mockMvc.post("/api/admin/super-admin/doctors") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"displayName":"${"A".repeat(length)}","email":"doctor@example.com","password":"ValidPass@2000"}"""
                cookie(cookie)
            }.andExpect { status { isEqualTo(expectedStatus) } }
        }
    }

    @Test
    fun `blocking revokes every session and unblocking allows a new login`() {
        val cookie = authCookie(extendedUser)
        val sessions = List(2) { loginAs(doctorUser) }
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"isBlocked":true}"""
            cookie(cookie)
        }.andExpect {
            status { isNoContent() }
        }

        val updatedDoctor = employeeRepository.findById(doctorUser.id).orElseThrow()
        assertTrue(updatedDoctor.isBlocked)
        login(doctorUser, "ValidPass@2000").andExpect { status { isUnauthorized() } }

        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"isBlocked":false}"""
            cookie(cookie)
        }.andExpect { status { isNoContent() } }

        sessions.forEach(::assertRevoked)
        loginAs(doctorUser)
    }

    @ParameterizedTest
    @ValueSource(strings = ["{}", "{\"isBlocked\":null}"])
    fun `changing blocked state requires an explicit boolean`(body: String) {
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = body
            cookie(authCookie(extendedUser))
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `updateDoctorBlocked with SUPER_ADMIN unblocks doctor returns 204` () {
        doctorUser.isBlocked = true
        employeeRepository.save(doctorUser)

        val cookie = authCookie(extendedUser)
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"isBlocked":false}"""
            cookie(cookie)
        }.andExpect {
            status { isNoContent() }
        }

        val updatedDoctor = employeeRepository.findById(doctorUser.id).orElseThrow()
        assertTrue(!updatedDoctor.isBlocked)
    }

    @Test
    fun `updateDoctorBlocked with DOCTOR role returns 403`() {
        val cookie = authCookie(doctorUser)
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"isBlocked":true}"""
            cookie(cookie)
        }.andExpect {
            status { isForbidden() }
        }

        val updatedDoctor = employeeRepository.findById(doctorUser.id).orElseThrow()
        assertTrue(!updatedDoctor.isBlocked)
    }

    @Test
    fun `updateDoctorBlocked with non-existent doctor returns 404`() {
        val cookie = authCookie(extendedUser)
        mockMvc.put("/api/admin/super-admin/doctors/${Long.MAX_VALUE}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"isBlocked":true}"""
            cookie(cookie)
        }.andExpect {
            status { isNotFound() }
        }
    }

    @Test
    fun `updateDoctorBlocked with non-doctor user returns 400`() {
        val cookie = authCookie(extendedUser)
        mockMvc.put("/api/admin/super-admin/doctors/${extendedUser.id}/blocked") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"isBlocked":true}"""
            cookie(cookie)
        }.andExpect {
            status { isBadRequest() }
        }
    }

    @Test
    fun `creates doctor with permissions and returns them in list`() {
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"doctor@example.com","password":"ValidPass@2000","permissions":["IMPORT_PATIENTS"]}"""
            cookie(authCookie(extendedUser))
        }.andExpect {
            status { isCreated() }
            jsonPath("$.displayName") { value("Анна Иванова") }
            jsonPath("$.permissions[0]") { value("IMPORT_PATIENTS") }
        }
        mockMvc.get("/api/admin/super-admin/doctors") {
            cookie(authCookie(extendedUser))
        }.andExpect {
            status { isOk() }
            jsonPath("$[?(@.email == 'doctor@example.com')].displayName") { value("Анна Иванова") }
            jsonPath("$[?(@.email == 'doctor@example.com')].permissions[0]") { value("IMPORT_PATIENTS") }
        }
    }

    @Test
    fun `replaces permissions and then clears them`() {
        val adminCookie = authCookie(extendedUser)
        val doctorCookie = authCookie(doctorUser)
        for (permissions in listOf("[\"VIEW_ANALYTICS\"]", "[\"IMPORT_PATIENTS\"]", "[]")) {
            mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/permissions") {
                contentType = MediaType.APPLICATION_JSON
                content = """{"permissions":$permissions}"""
                cookie(adminCookie)
            }.andExpect {
                status { isOk() }
                content { json("""{"permissions":$permissions}""") }
            }
            mockMvc.get("/api/admin/super-admin/doctors") {
                cookie(adminCookie)
            }.andExpect {
                status { isOk() }
                content { json("""[{"id":${doctorUser.id},"permissions":$permissions}]""") }
            }
            mockMvc.get("/api/auth/me") { cookie(doctorCookie) }.andExpect {
                status { isOk() }
                content { json("""{"permissions":$permissions}""") }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["{}", "{\"permissions\":null}", "{\"permissions\":[\"UNKNOWN\"]}", "{\"permissions\":[null]}"])
    fun `invalid permissions update returns 400`(body: String) {
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/permissions") {
            contentType = MediaType.APPLICATION_JSON
            content = body
            cookie(authCookie(extendedUser))
        }.andExpect { status { isBadRequest() } }
    }

    @ParameterizedTest
    @ValueSource(strings = ["null", "[\"UNKNOWN\"]", "[null]"])
    fun `invalid permissions on creation returns 400`(permissions: String) {
        mockMvc.post("/api/admin/super-admin/doctors") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"displayName":"Анна Иванова","email":"doctor@example.com","password":"ValidPass@2000","permissions":$permissions}"""
            cookie(authCookie(extendedUser))
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `doctor cannot change own permissions`() {
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/permissions") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"permissions":["IMPORT_PATIENTS"]}"""
            cookie(authCookie(doctorUser))
        }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `permissions update requires authentication`() {
        mockMvc.put("/api/admin/super-admin/doctors/${doctorUser.id}/permissions") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"permissions":[]}"""
        }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `permissions update of missing doctor returns 404`() {
        mockMvc.put("/api/admin/super-admin/doctors/${Long.MAX_VALUE}/permissions") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"permissions":[]}"""
            cookie(authCookie(extendedUser))
        }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `permissions update of super admin returns 400`() {
        mockMvc.put("/api/admin/super-admin/doctors/${extendedUser.id}/permissions") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"permissions":[]}"""
            cookie(authCookie(extendedUser))
        }.andExpect { status { isBadRequest() } }
    }

    private fun authCookie(employee: EmployeeEntity): Cookie = loginAs(employee).access

    private fun loginAs(employee: EmployeeEntity, password: String = "ValidPass@2000"): SessionCookies {
        val response = login(employee, password).andExpect { status { isOk() } }.andReturn().response
        return SessionCookies(
            access = assertNotNull(response.getCookie("access_token")),
            refresh = assertNotNull(response.getCookie("refresh_token")),
        )
    }

    private fun login(employee: EmployeeEntity, password: String) = mockMvc.post("/api/auth/login") {
        contentType = MediaType.APPLICATION_JSON
        content = json.createObjectNode().put("email", employee.login).put("password", password).toString()
    }

    private fun assertRevoked(session: SessionCookies) {
        mockMvc.get("/api/auth/me") { cookie(session.access) }.andExpect { status { isUnauthorized() } }

        val csrf = mockMvc.get("/api/auth/csrf").andExpect { status { isOk() } }.andReturn().response
        val body = json.readTree(csrf.contentAsByteArray)
        mockMvc.post("/api/auth/refresh") {
            cookie(session.refresh, assertNotNull(csrf.getCookie("XSRF-TOKEN")))
            header(body["headerName"].asText(), body["token"].asText())
        }.andExpect { status { isUnauthorized() } }
    }

    private data class SessionCookies(val access: Cookie, val refresh: Cookie)
}
