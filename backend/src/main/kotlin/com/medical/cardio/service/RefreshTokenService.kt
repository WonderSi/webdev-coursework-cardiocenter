package com.medical.cardio.service

import com.medical.cardio.dto.IssuedRefreshToken
import com.medical.cardio.entity.AdminUserEntity
import com.medical.cardio.entity.RefreshTokenEntity
import com.medical.cardio.exception.InvalidRefreshTokenException
import com.medical.cardio.repository.RefreshTokenRepository
import com.medical.cardio.security.RefreshTokenCodec
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

@Service
class RefreshTokenService(
    private val refreshTokenRepository: RefreshTokenRepository
) {
    @Transactional
    fun issueToken(user: AdminUserEntity, lifetime: Duration, rememberMe: Boolean = false): IssuedRefreshToken {
        require(!lifetime.isZero && !lifetime.isNegative) {
            "Refresh token lifetime must be positive"
        }

        val rawToken = RefreshTokenCodec.generate()
        val tokenHash = RefreshTokenCodec.hash(rawToken)
        val createdDate = Instant.now()
        val expiresDate = createdDate.plus(lifetime)

        val refreshSession = RefreshTokenEntity(
            creator = user,
            tokenHash = tokenHash,
            createdDate = createdDate,
            expiresDate = expiresDate,
            rememberMe = rememberMe
        )

        refreshTokenRepository.save(refreshSession)

        return IssuedRefreshToken(
            rawToken = rawToken,
            expiresDate = expiresDate
        )
    }

    @Transactional(readOnly = true)
    fun validateToken(rawToken: String?): RefreshTokenEntity {
        if (rawToken.isNullOrBlank()) throw InvalidRefreshTokenException()

        val session = refreshTokenRepository.findByTokenHash(RefreshTokenCodec.hash(rawToken))
            ?: throw InvalidRefreshTokenException()
        if (session.revokedDate != null || !session.expiresDate.isAfter(Instant.now()) || session.creator.isBlocked) {
            throw InvalidRefreshTokenException()
        }
        return session
    }

    @Transactional
    fun revokeToken(rawToken: String?) {
        if (rawToken.isNullOrBlank()) return

        val tokenHash = RefreshTokenCodec.hash(rawToken)
        val revokedDate: Instant = Instant.now()
        refreshTokenRepository.revokeByTokenHash(tokenHash, revokedDate)
    }
}
