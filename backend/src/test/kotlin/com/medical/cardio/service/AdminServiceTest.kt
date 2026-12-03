package com.medical.cardio.service

import com.medical.cardio.BaseIntegrationTest
import com.medical.cardio.controller.EmployeeAuthIntegrationTest
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.Role
import com.medical.cardio.repository.EmployeeRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.ActiveProfiles

@SpringBootTest(classes = [EmployeeAuthIntegrationTest.AuthTestConfiguration::class])
@ActiveProfiles("employee-web-test")
class AdminServiceTest : BaseIntegrationTest() {

    @Autowired
    private lateinit var adminService: AdminService

    @Autowired
    private lateinit var employeeRepository: EmployeeRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    private var savedUser: EmployeeEntity? = null

    @AfterEach
    fun tearDown() {
        savedUser?.let { employeeRepository.delete(it) }
        savedUser = null
    }

    @Test
    fun `resetPassword updates password hash`() {
        val user = employeeRepository.save(
            EmployeeEntity(
                displayName = "Test Doctor",
                login = "service-reset-test@cardio.ru",
                passwordHash = passwordEncoder.encode("OldPassword@2000"),
                role = Role.DOCTOR
            )
        )
        savedUser = user

        val newPassword = "NewValidPass@2000"
        adminService.resetPassword(user.id, newPassword)

        val updated = employeeRepository.findById(user.id).orElseThrow()
        assertTrue(passwordEncoder.matches(newPassword, updated.passwordHash))
    }

    @Test
    fun `resetPassword with non-existent user throws NoSuchElementException`() {
        assertThrows<NoSuchElementException> {
            adminService.resetPassword(Long.MAX_VALUE, "ValidNewPass@2000")
        }
    }
}
