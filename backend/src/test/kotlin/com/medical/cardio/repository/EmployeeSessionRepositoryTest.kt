package com.medical.cardio.repository

import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeeSessionEntity
import com.medical.cardio.exception.InvalidRefreshTokenException
import com.medical.cardio.service.EmployeeSessionService
import com.medical.cardio.support.PostgresTestContainer
import org.flywaydb.core.Flyway
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.boot.MetadataSources
import org.hibernate.boot.registry.StandardServiceRegistryBuilder
import org.hibernate.cfg.AvailableSettings
import org.junit.jupiter.api.Test
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EmployeeSessionRepositoryTest {
    @Test
    fun `service rotates raw tokens without extending the session`() {
        withSessionFactory { factory ->
            val initialToken = "fixture-initial-token"
            val sessionCreatedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            val expiresAt = sessionCreatedAt.plusSeconds(600)
            val (employeeId, sessionId) = factory.fromTransaction { session ->
                val employee = session.persistEmployee("rotation-service@example.invalid")
                val saved = session.sessionRepository().saveAndFlush(
                    EmployeeSessionEntity(
                        employee = employee,
                        refreshTokenHash = sha256(initialToken),
                        createdAt = sessionCreatedAt,
                        expiresAt = expiresAt,
                    ),
                )
                employee.id to assertNotNull(saved.id)
            }

            val first = factory.fromTransaction { session ->
                EmployeeSessionService(session.sessionRepository()).rotate(initialToken)
            }
            assertEquals(employeeId, first.employeeId)
            assertEquals(expiresAt, first.refreshToken.expiresDate)
            assertNotEquals(initialToken, first.refreshToken.rawToken)

            assertFailsWith<InvalidRefreshTokenException> {
                factory.fromTransaction { session ->
                    EmployeeSessionService(session.sessionRepository()).rotate(initialToken)
                }
            }

            val second = factory.fromTransaction { session ->
                EmployeeSessionService(session.sessionRepository()).rotate(first.refreshToken.rawToken)
            }
            assertEquals(employeeId, second.employeeId)
            assertEquals(expiresAt, second.refreshToken.expiresDate)
            assertNotEquals(first.refreshToken.rawToken, second.refreshToken.rawToken)

            factory.inTransaction { session ->
                val repository = session.sessionRepository()
                assertNull(repository.findByRefreshTokenHash(sha256(first.refreshToken.rawToken)))
                val stored = assertNotNull(repository.findByRefreshTokenHash(sha256(second.refreshToken.rawToken)))
                assertEquals(sessionId, stored.id)
                assertEquals(1L, repository.count())
            }
        }
    }

    @Test
    fun `concurrent rotations allow one replacement and preserve the original expiry`() {
        withSessionFactory { factory ->
            val original = factory.fromTransaction { session ->
                val repository = session.sessionRepository()
                val employee = session.persistEmployee("rotation@example.invalid")
                val saved = repository.saveSession(employee, "initial-hash")
                assertNotNull(saved.id)
                assertEquals(0, repository.rotateRefreshTokenHash("initial-hash", "initial-hash", checkedAt))
                saved
            }

            val replacementHashes = listOf("first-replacement", "second-replacement")
            val barrier = CyclicBarrier(replacementHashes.size)
            val executor = Executors.newFixedThreadPool(replacementHashes.size)
            val updates = try {
                val results = replacementHashes.map { hash ->
                    executor.submit(Callable {
                        factory.fromTransaction { session ->
                            val repository = session.sessionRepository()
                            barrier.await(10, TimeUnit.SECONDS)
                            repository.rotateRefreshTokenHash("initial-hash", hash, checkedAt)
                        }
                    })
                }
                results.map { it.get(15, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }

            assertEquals(listOf(0, 1), updates.sorted())
            val winningHash = replacementHashes[updates.indexOf(1)]
            val losingHash = replacementHashes[updates.indexOf(0)]
            factory.inTransaction { session ->
                val repository = session.sessionRepository()
                assertNull(repository.findByRefreshTokenHash("initial-hash"))
                assertNull(repository.findByRefreshTokenHash(losingHash))
                val rotated = assertNotNull(repository.findByRefreshTokenHash(winningHash))
                assertEquals(original.id, rotated.id)
                assertEquals(original.employee.id, rotated.employee.id)
                assertEquals(createdAt, rotated.createdAt)
                assertEquals(defaultExpiresAt, rotated.expiresAt)
                assertNull(rotated.revokedAt)
            }
        }
    }

    @Test
    fun `rotation rejects expired or revoked sessions and blocked employees`() {
        withSessionFactory { factory ->
            factory.inTransaction { session ->
                val repository = session.sessionRepository()
                val employee = session.persistEmployee("doctor@example.invalid")
                val blocked = session.persistEmployee("blocked@example.invalid", blocked = true)
                repository.saveSession(employee, "expired-hash", expiresAt = checkedAt)
                repository.saveSession(employee, "revoked-hash")
                repository.saveSession(blocked, "blocked-hash")

                assertEquals(1, repository.revokeByRefreshTokenHash("revoked-hash", checkedAt))
                assertEquals(0, repository.revokeByRefreshTokenHash("revoked-hash", checkedAt.plusSeconds(1)))
                assertEquals(checkedAt, repository.findByRefreshTokenHash("revoked-hash")?.revokedAt)

                for (hash in listOf("expired-hash", "revoked-hash", "blocked-hash")) {
                    val replacement = "replacement-$hash"
                    assertEquals(0, repository.rotateRefreshTokenHash(hash, replacement, checkedAt))
                    assertNotNull(repository.findByRefreshTokenHash(hash))
                    assertNull(repository.findByRefreshTokenHash(replacement))
                }
            }
        }
    }

    private fun Session.sessionRepository(): EmployeeSessionRepository =
        JpaRepositoryFactory(this).getRepository(EmployeeSessionRepository::class.java)

    private fun sha256(rawToken: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(rawToken.toByteArray(Charsets.UTF_8)))

    private fun Session.persistEmployee(login: String, blocked: Boolean = false): EmployeeEntity =
        EmployeeEntity(
            displayName = "Test Employee",
            login = login,
            passwordHash = "unused-test-hash",
            isBlocked = blocked,
        ).also { persist(it) }

    private fun EmployeeSessionRepository.saveSession(
        employee: EmployeeEntity,
        hash: String,
        expiresAt: Instant = defaultExpiresAt,
    ): EmployeeSessionEntity =
        saveAndFlush(
            EmployeeSessionEntity(
                employee = employee,
                refreshTokenHash = hash,
                createdAt = createdAt,
                expiresAt = expiresAt,
            ),
        )

    private fun withSessionFactory(test: (SessionFactory) -> Unit) {
        PostgresTestContainer().use { postgres ->
            Flyway.configure()
                .dataSource(postgres.dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate()

            val registry = StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.DATASOURCE, postgres.dataSource)
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "validate")
                .build()

            try {
                MetadataSources(registry)
                    .addAnnotatedClass(EmployeeEntity::class.java)
                    .addAnnotatedClass(EmployeeSessionEntity::class.java)
                    .buildMetadata()
                    .buildSessionFactory()
                    .use(test)
            } finally {
                StandardServiceRegistryBuilder.destroy(registry)
            }
        }
    }

    private val createdAt = Instant.parse("2026-01-02T10:00:00Z")
    private val checkedAt = createdAt.plusSeconds(60)
    private val defaultExpiresAt = createdAt.plusSeconds(600)
}
