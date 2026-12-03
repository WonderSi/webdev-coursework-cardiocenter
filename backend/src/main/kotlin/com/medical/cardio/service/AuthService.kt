package com.medical.cardio.service

import com.medical.cardio.config.RefreshTokenConfig
import com.medical.cardio.dto.LoginRequest
import com.medical.cardio.dto.LoginResult
import com.medical.cardio.dto.toLoginResponse
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.exception.InvalidRefreshTokenException
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.security.AdminUserDetailsService
import com.medical.cardio.security.JwtService
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.DisabledException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class AuthService(
    private val authenticationManager: AuthenticationManager,
    private val employeeRepository: EmployeeRepository,
    private val adminUserDetailsService: AdminUserDetailsService,
    private val jwtService: JwtService,
    private val employeeSessionService: EmployeeSessionService,
    private val refreshTokenConfig: RefreshTokenConfig
) {
    @Transactional
    fun login(request: LoginRequest): LoginResult {
        // Password resets and blocking take the same lock before revoking sessions.
        val employee = employeeRepository.findByLoginForUpdate(request.email)
        authenticationManager.authenticate(
            UsernamePasswordAuthenticationToken(request.email, request.password)
        )

        if (employee == null) throw BadCredentialsException("Invalid credentials")
        if (employee.isBlocked) throw DisabledException("User is disabled")

        val session = employeeSessionService.issue(employee, refreshTokenConfig.lifetimeFor(false))
        return authenticationResult(employee, session)
    }

    @Transactional
    fun refresh(rawRefreshToken: String?): LoginResult {
        val session = employeeSessionService.rotate(rawRefreshToken)
        val employee = employeeRepository.findById(session.employeeId).orElseThrow { InvalidRefreshTokenException() }
        if (employee.isBlocked) throw InvalidRefreshTokenException()

        return authenticationResult(employee, session)
    }

    @Transactional
    fun logout(rawRefreshToken: String?) {
        employeeSessionService.revoke(rawRefreshToken)
    }

    private fun authenticationResult(employee: EmployeeEntity, session: EmployeeSessionService.SessionTokens): LoginResult {
        val user = adminUserDetailsService.userDetails(employee)
        return LoginResult(
            user = user.toLoginResponse(),
            accessToken = jwtService.generateToken(user, session.sessionId),
            refreshToken = session.refreshToken,
        )
    }
}
