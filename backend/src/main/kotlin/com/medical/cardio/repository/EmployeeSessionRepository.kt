package com.medical.cardio.repository

import com.medical.cardio.entity.EmployeeSessionEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface EmployeeSessionRepository : JpaRepository<EmployeeSessionEntity, UUID> {
    fun findByRefreshTokenHash(refreshTokenHash: String): EmployeeSessionEntity?

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE EmployeeSessionEntity session
        SET session.refreshTokenHash = :replacementHash
        WHERE session.refreshTokenHash = :currentHash
            AND session.refreshTokenHash <> :replacementHash
            AND session.revokedAt IS NULL
            AND session.expiresAt > :checkedAt
            AND EXISTS (
                SELECT employee.id FROM EmployeeEntity employee
                WHERE employee.id = session.employee.id AND employee.isBlocked = false
            )
        """,
    )
    fun rotateRefreshTokenHash(
        @Param("currentHash") currentHash: String,
        @Param("replacementHash") replacementHash: String,
        @Param("checkedAt") checkedAt: Instant,
    ): Int

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE EmployeeSessionEntity session
        SET session.revokedAt = :revokedAt
        WHERE session.refreshTokenHash = :refreshTokenHash AND session.revokedAt IS NULL
        """,
    )
    fun revokeByRefreshTokenHash(
        @Param("refreshTokenHash") refreshTokenHash: String,
        @Param("revokedAt") revokedAt: Instant,
    ): Int
}
