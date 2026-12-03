package com.medical.cardio.entity

import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.ElementCollection
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.Table
import org.hibernate.annotations.Generated
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant

@Entity
@Table(name = "employees")
class EmployeeEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0,

    @Column(name = "display_name", nullable = false, length = 200)
    val displayName: String,

    @Column(nullable = false, unique = true, length = 255)
    val login: String,

    @Column(name = "password_hash", nullable = false, columnDefinition = "text")
    var passwordHash: String,

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(nullable = false, columnDefinition = "employee_role")
    val role: Role = Role.DOCTOR,

    @Column(name = "is_blocked", nullable = false)
    var isBlocked: Boolean = false,

    @ElementCollection
    @CollectionTable(
        name = "employee_permissions",
        joinColumns = [JoinColumn(name = "employee_id", nullable = false)],
    )
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "permission", nullable = false, columnDefinition = "permission_code")
    val permissions: MutableSet<EmployeePermission> = mutableSetOf(),
) {
    @Generated
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant? = null
}
