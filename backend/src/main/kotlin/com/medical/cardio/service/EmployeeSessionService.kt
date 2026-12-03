package com.medical.cardio.service

import com.medical.cardio.dto.IssuedRefreshToken
import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeeSessionEntity
import com.medical.cardio.exception.InvalidRefreshTokenException
import com.medical.cardio.repository.EmployeeSessionRepository
import com.medical.cardio.security.RefreshTokenCodec
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class EmployeeSessionService(
    private val employeeSessionRepository: EmployeeSessionRepository,
) {
    @Transactional
    fun issue(employee: EmployeeEntity, lifetime: Duration): SessionTokens {
        require(!lifetime.isZero && !lifetime.isNegative) { "Session lifetime must be positive" }

        val rawToken = RefreshTokenCodec.generate()
        val createdAt = Instant.now()
        val expiresAt = createdAt.plus(lifetime)
        val saved = employeeSessionRepository.save(
            EmployeeSessionEntity(
                employee = employee,
                refreshTokenHash = RefreshTokenCodec.hash(rawToken),
                createdAt = createdAt,
                expiresAt = expiresAt,
            ),
        )
        return SessionTokens(checkNotNull(saved.id), employee.id, IssuedRefreshToken(rawToken, expiresAt))
    }

    @Transactional
    fun rotate(rawRefreshToken: String?): SessionTokens {
        if (rawRefreshToken.isNullOrBlank()) throw InvalidRefreshTokenException()

        val currentHash = RefreshTokenCodec.hash(rawRefreshToken)
        val session = employeeSessionRepository.findByRefreshTokenHash(currentHash)
            ?: throw InvalidRefreshTokenException()
        val sessionId = checkNotNull(session.id)
        val employeeId = session.employee.id
        val expiresAt = session.expiresAt

        val replacement = RefreshTokenCodec.generate()
        val updates = employeeSessionRepository.rotateRefreshTokenHash(
            currentHash = currentHash,
            replacementHash = RefreshTokenCodec.hash(replacement),
            checkedAt = Instant.now(),
        )
        if (updates != 1) throw InvalidRefreshTokenException()

        return SessionTokens(sessionId, employeeId, IssuedRefreshToken(replacement, expiresAt))
    }

    @Transactional
    fun revoke(rawRefreshToken: String?) {
        if (rawRefreshToken.isNullOrBlank()) return

        employeeSessionRepository.revokeByRefreshTokenHash(RefreshTokenCodec.hash(rawRefreshToken), Instant.now())
    }

    class SessionTokens(
        val sessionId: UUID,
        val employeeId: Long,
        val refreshToken: IssuedRefreshToken,
    )
}
