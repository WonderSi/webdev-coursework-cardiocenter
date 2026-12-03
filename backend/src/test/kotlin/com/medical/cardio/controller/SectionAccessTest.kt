package com.medical.cardio.controller

import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.service.AdminService
import com.medical.cardio.service.EmployeeSessionService
import com.medical.cardio.support.ControllerTestBase
import jakarta.servlet.http.Cookie
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.userdetails.User
import java.time.Duration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.multipart

@TestPropertySource(properties = ["spring.jpa.open-in-view=false"])
class SectionAccessTest : ControllerTestBase() {
    @Autowired private lateinit var users: EmployeeRepository
    @Autowired private lateinit var adminService: AdminService
    @Autowired private lateinit var sessionService: EmployeeSessionService
    @Autowired private lateinit var jdbc: JdbcTemplate
    private lateinit var doctor: EmployeeEntity

    @BeforeEach
    fun createDoctor() {
        doctor = users.saveAndFlush(EmployeeEntity(
            displayName = "Test Doctor", login = "section-access@cardio.test", passwordHash = "unused-test-hash"))
    }

    @AfterEach
    fun deleteDoctor() {
        jdbc.update("DELETE FROM employee_sessions WHERE employee_id = ?", doctor.id)
        users.deleteById(doctor.id)
    }

    private fun authCookie(employee: EmployeeEntity): Cookie {
        val session = sessionService.issue(employee, Duration.ofMinutes(5))
        val user = User.withUsername(employee.login).password(employee.passwordHash).roles("DOCTOR").build()
        return Cookie("access_token", jwtService.generateToken(user, session.sessionId))
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/admin/dashboard", "/api/admin/upload/template",
        "/api/admin/model", "/api/admin/dataset/schema", "/api/admin/unknown"])
    fun `doctor without permissions cannot read protected data`(path: String) {
        mockMvc.get(path) { cookie(authCookie(doctor)) }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("FORBIDDEN") }
        }
        mockMvc.get(path).andExpect { status { isUnauthorized() } }
    }

    @ParameterizedTest
    @ValueSource(strings = ["/api/admin/upload", "/api/admin/patients", "/api/admin/retrain"])
    fun `doctor without permissions cannot write protected data`(path: String) {
        mockMvc.post(path) { cookie(authCookie(doctor)) }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `permissions change on next request with same cookie and permissions stay independent`() {
        val cookie = authCookie(doctor)
        adminService.updateDoctorPermissions(doctor.id, setOf(EmployeePermission.VIEW_ANALYTICS))
        mockMvc.get("/api/admin/dashboard") { cookie(cookie) }.andExpect { status { isOk() } }
        mockMvc.get("/api/admin/upload/template") { cookie(cookie) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/auth/me") { cookie(cookie) }.andExpect {
            status { isOk() }
            jsonPath("$.role") { value("ROLE_DOCTOR") }
            jsonPath("$.permissions[0]") { value("VIEW_ANALYTICS") }
        }

        adminService.updateDoctorPermissions(doctor.id, setOf(EmployeePermission.IMPORT_PATIENTS))
        mockMvc.get("/api/admin/dashboard") { cookie(cookie) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/admin/upload/template") { cookie(cookie) }.andExpect { status { isOk() } }
        mockMvc.get("/api/admin/super-admin/doctors") { cookie(cookie) }.andExpect { status { isForbidden() } }

        adminService.updateDoctorPermissions(doctor.id, emptySet())
        mockMvc.get("/api/admin/upload/template") { cookie(cookie) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/auth/me") { cookie(cookie) }.andExpect {
            status { isOk() }
            jsonPath("$.permissions") { isEmpty() }
        }
    }

    @Test
    fun `view patients permission does not grant unrelated APIs`() {
        adminService.updateDoctorPermissions(doctor.id, setOf(EmployeePermission.VIEW_PATIENTS))
        mockMvc.get("/api/admin/dashboard") { cookie(authCookie(doctor)) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/admin/upload/template") { cookie(authCookie(doctor)) }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `retraining permission is independent and revocable with same cookie`() {
        val cookie = authCookie(doctor)
        adminService.updateDoctorPermissions(doctor.id, setOf(EmployeePermission.VIEW_MODELS))
        mockMvc.post("/api/admin/retrain") { cookie(cookie) }.andExpect { status { isForbidden() } }

        adminService.updateDoctorPermissions(doctor.id, setOf(EmployeePermission.RETRAIN_MODELS))

        mockMvc.multipart("/api/admin/retrain") { cookie(cookie) }.andExpect { status { isBadRequest() } }
        mockMvc.get("/api/admin/model") { cookie(cookie) }.andExpect { status { isForbidden() } }

        adminService.updateDoctorPermissions(doctor.id, emptySet())
        mockMvc.post("/api/admin/retrain") { cookie(cookie) }.andExpect { status { isForbidden() } }
    }
}
