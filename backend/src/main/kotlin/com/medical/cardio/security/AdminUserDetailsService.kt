package com.medical.cardio.security

import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.Role
import com.medical.cardio.exception.InvalidTokenException
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.repository.EmployeeSessionRepository
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class AdminUserDetailsService(
    private val employeeRepository: EmployeeRepository,
    private val employeeSessionRepository: EmployeeSessionRepository,
) : UserDetailsService {

    @Transactional(readOnly = true)
    override fun loadUserByUsername(login: String): UserDetails =
        employeeRepository.findByLogin(login)?.let(::userDetails)
            ?: throw UsernameNotFoundException("Employee not found")

    @Transactional(readOnly = true)
    fun loadUserForSession(login: String, sessionId: UUID): UserDetails =
        employeeSessionRepository.findActiveEmployee(sessionId, login, Instant.now())?.let(::userDetails)
            ?: throw InvalidTokenException("Session is no longer active")

    fun userDetails(employee: EmployeeEntity): UserDetails {
        val permissions = if (employee.role == Role.SUPER_ADMIN) EmployeePermission.entries else employee.permissions
        val authorities = listOf("ROLE_${employee.role}") + permissions.map(EmployeePermission::name)
        return User.withUsername(employee.login)
            .password(employee.passwordHash)
            .authorities(*authorities.toTypedArray())
            .disabled(employee.isBlocked)
            .build()
    }

    fun authentication(userDetails: UserDetails) =
        UsernamePasswordAuthenticationToken(
            userDetails,
            null,
            userDetails.authorities
        )
}
