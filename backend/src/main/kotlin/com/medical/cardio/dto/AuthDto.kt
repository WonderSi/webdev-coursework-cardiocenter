package com.medical.cardio.dto

import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.Role
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.security.core.userdetails.UserDetails

data class LoginRequest(
    @field:NotBlank @field:Email @field:Size(max = 255)
    @field:Schema(description = "Email сотрудника", example = "doctor@example.com")
    val email: String,

    @field:NotBlank
    @field:Schema(description = "Пароль сотрудника", example = "ExamplePassword123!", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
    val password: String,

    @field:Schema(description = "Поле прежнего запроса. Для входа используются сессионные cookie.", example = "false", deprecated = true)
    val rememberMe: Boolean = false
)

data class LoginResponse(
    @field:Schema(description = "Email сотрудника", example = "doctor@example.com")
    val email: String,
    @field:Schema(description = "Роль сотрудника с префиксом ROLE_", example = "ROLE_DOCTOR")
    val role: String,
    @field:Schema(description = "Права сотрудника. SUPER_ADMIN получает все права.")
    val permissions: Set<EmployeePermission>
)

internal fun UserDetails.toLoginResponse(): LoginResponse {
    val authorityNames = authorities.map { it.authority }.toSet()
    val role = Role.entries.first { "ROLE_$it" in authorityNames }
    val permissions = EmployeePermission.entries.filterTo(mutableSetOf()) {
        role == Role.SUPER_ADMIN || it.name in authorityNames
    }

    return LoginResponse(email = username, role = "ROLE_$role", permissions = permissions)
}
