package com.medical.cardio.repository

import com.medical.cardio.entity.EmployeeEntity
import org.springframework.data.jpa.repository.JpaRepository

interface EmployeeRepository : JpaRepository<EmployeeEntity, Long> {
    fun findByLogin(login: String): EmployeeEntity?
}
