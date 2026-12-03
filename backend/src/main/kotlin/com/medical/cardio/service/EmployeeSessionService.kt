package com.medical.cardio.service

import com.medical.cardio.dto.IssuedRefreshToken
import com.medical.cardio.exception.InvalidRefreshTokenException
import com.medical.cardio.repository.EmployeeSessionRepository
import com.medical.cardio.security.RefreshTokenCodec
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Service
class EmployeeSessionService(
    private val employeeSessionRepository: EmployeeSessionRepository,
) {
    @Transactional
    fun rotate(rawRefreshToken: String?): RotationResult {
        if (rawRefreshToken.isNullOrBlank()) throw InvalidRefreshTokenException()

        val currentHash = RefreshTokenCodec.hash(rawRefreshToken)
        val session = employeeSessionRepository.findByRefreshTokenHash(currentHash)
            ?: throw InvalidRefreshTokenException()
        val employeeId = session.employee.id
        val expiresAt = session.expiresAt

        val replacement = RefreshTokenCodec.generate()
        val updates = employeeSessionRepository.rotateRefreshTokenHash(
            currentHash = currentHash,
            replacementHash = RefreshTokenCodec.hash(replacement),
            checkedAt = Instant.now(),
        )
        if (updates != 1) throw InvalidRefreshTokenException()

        return RotationResult(employeeId, IssuedRefreshToken(replacement, expiresAt))
    }

    class RotationResult(
        val employeeId: Long,
        val refreshToken: IssuedRefreshToken,
    )
}
