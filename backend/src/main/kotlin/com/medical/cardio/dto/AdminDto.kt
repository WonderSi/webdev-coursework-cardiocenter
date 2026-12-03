package com.medical.cardio.dto

import com.medical.cardio.entity.EmployeePermission
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.Email

data class ResetPasswordRequest(
    @field:NotBlank @field:Size(min = 12, max = 100)
    @field:Schema(description = "Новый пароль: от 12 до 100 символов", example = "NewExamplePassword123!", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
    val newPassword: String
)

data class DoctorResponse(
    @field:Schema(description = "Идентификатор записи", example = "1")
    val id: Long,
    @field:Schema(description = "Email сотрудника", example = "doctor@example.com")
    val email: String,
    @field:Schema(description = "Отображаемое имя врача", example = "Анна Иванова")
    val displayName: String,
    @field:Schema(description = "true — врач заблокирован; false — активен", example = "false")
    val isBlocked: Boolean,
    @field:Schema(description = "Права врача")
    val permissions: Set<EmployeePermission>
)

data class CreateDoctorRequest(
    @field:NotBlank @field:Size(max = 255) @field:Email
    @field:Schema(description = "Email сотрудника", example = "doctor@example.com")
    val email: String,
    @field:NotBlank @field:Size(max = 200)
    @field:Schema(description = "Отображаемое имя врача", example = "Анна Иванова")
    val displayName: String,
    @field:NotBlank @field:Size(min = 12, max = 100)
    @field:Schema(description = "Пароль сотрудника", example = "ExamplePassword123!", format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
    val password: String,
    @field:Schema(description = "Права врача. Если поле пропущено, список пуст.")
    @field:JsonSetter(nulls = Nulls.FAIL, contentNulls = Nulls.FAIL)
    val permissions: Set<EmployeePermission> = emptySet()
)

data class UpdateDoctorPermissionsRequest(
    @field:Schema(description = "Полный новый набор прав. Пустой список удаляет все права.")
    @field:JsonSetter(nulls = Nulls.FAIL, contentNulls = Nulls.FAIL)
    val permissions: Set<EmployeePermission>
)

data class UpdateDoctorBlockedRequest(
    @field:NotNull
    @field:Schema(description = "true — врач заблокирован; false — активен", example = "false")
    val isBlocked: Boolean?
)
