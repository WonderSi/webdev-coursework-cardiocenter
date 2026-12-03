package com.medical.cardio.repository

import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.Role
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface EmployeeRepository : JpaRepository<EmployeeEntity, Long> {
    fun findByLogin(login: String): EmployeeEntity?
    fun existsByRole(role: Role): Boolean

    @EntityGraph(attributePaths = ["permissions"])
    fun findAllByRoleOrderById(role: Role): List<EmployeeEntity>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT employee FROM EmployeeEntity employee WHERE employee.login = :login")
    fun findByLoginForUpdate(@Param("login") login: String): EmployeeEntity?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT employee FROM EmployeeEntity employee WHERE employee.id = :id")
    fun findByIdForUpdate(@Param("id") id: Long): EmployeeEntity?
}
