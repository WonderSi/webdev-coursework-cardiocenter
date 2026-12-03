package com.medical.cardio.service

import com.medical.cardio.dto.CreateDoctorRequest
import com.medical.cardio.dto.DoctorResponse
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.Role
import com.medical.cardio.repository.EmployeeRepository
import com.medical.cardio.repository.EmployeeSessionRepository
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Service
class AdminService(
    private val employeeRepository: EmployeeRepository,
    private val employeeSessionRepository: EmployeeSessionRepository,
    private val passwordEncoder: PasswordEncoder,
) {
    @Transactional
    fun resetPassword(userId: Long, newPassword: String) {
        val user = findEmployeeForUpdate(userId)
        user.passwordHash = passwordEncoder.encode(newPassword)
        employeeSessionRepository.revokeAllByEmployeeId(user.id, Instant.now())
    }

    @Transactional(readOnly = true)
    fun getDoctors(): List<DoctorResponse> =
        employeeRepository.findAllByRoleOrderById(Role.DOCTOR).map(::doctorResponse)

    @Transactional
    fun createDoctor(request: CreateDoctorRequest): DoctorResponse {
        val doctor = EmployeeEntity(
            displayName = request.displayName.trim(),
            login = request.email,
            passwordHash = passwordEncoder.encode(request.password),
            role = Role.DOCTOR,
            permissions = request.permissions.toMutableSet(),
        )

        try {
            return doctorResponse(employeeRepository.saveAndFlush(doctor))
        } catch (exception: DataIntegrityViolationException) {
            val violation = exception.cause as? ConstraintViolationException
            if (violation?.constraintName == "employees_login_key") {
                throw IllegalArgumentException("Пользователь с таким email уже существует", exception)
            }
            throw exception
        }
    }

    @Transactional
    fun updateDoctorPermissions(userId: Long, permissions: Set<EmployeePermission>): DoctorResponse {
        val doctor = findEmployeeForUpdate(userId)
        require(doctor.role == Role.DOCTOR) { "Изменять права можно только у врача" }
        doctor.permissions.clear()
        doctor.permissions.addAll(permissions)
        return doctorResponse(doctor)
    }

    @Transactional
    fun updateDoctorBlocked(userId: Long, isBlocked: Boolean) {
        val doctor = findEmployeeForUpdate(userId)
        require(doctor.role == Role.DOCTOR) { "Изменять блокировку можно только у врача" }

        doctor.isBlocked = isBlocked
        if (isBlocked) {
            employeeSessionRepository.revokeAllByEmployeeId(doctor.id, Instant.now())
        }
    }

    private fun findEmployeeForUpdate(id: Long): EmployeeEntity =
        employeeRepository.findByIdForUpdate(id)
            ?: throw NoSuchElementException("Employee with id $id not found")

    private fun doctorResponse(doctor: EmployeeEntity): DoctorResponse = DoctorResponse(
        id = doctor.id,
        email = doctor.login,
        displayName = doctor.displayName,
        isBlocked = doctor.isBlocked,
        permissions = doctor.permissions.toSet(),
    )
}
