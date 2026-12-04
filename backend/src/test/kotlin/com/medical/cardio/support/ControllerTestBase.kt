package com.medical.cardio.support

import com.medical.cardio.BaseIntegrationTest
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.security.JwtService
import com.medical.cardio.service.EmployeeSessionService
import jakarta.servlet.http.Cookie
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.userdetails.User
import org.springframework.test.web.servlet.MockMvc
import java.time.Duration

@AutoConfigureMockMvc
abstract class ControllerTestBase : BaseIntegrationTest() {

    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jwtService: JwtService

    @Autowired protected lateinit var fixtureJdbc: JdbcTemplate
    @Autowired private lateinit var fixtureEmployees: EmployeeRepository
    @Autowired private lateinit var fixtureSessions: EmployeeSessionService

    protected fun issueSession(employee: EmployeeEntity) = fixtureSessions.issue(employee, Duration.ofDays(1))

    protected fun deleteEmployee(employee: EmployeeEntity) {
        fixtureJdbc.update("DELETE FROM employee_sessions WHERE employee_id = ?", employee.id)
        fixtureEmployees.deleteById(employee.id)
    }

    protected fun authCookie(user: EmployeeEntity): Cookie {
        val userDetails = User.withUsername(user.login).password(user.passwordHash).roles(user.role.name).build()
        val token = jwtService.generateToken(userDetails, issueSession(user).sessionId)
        return Cookie("access_token", token)
    }
}
