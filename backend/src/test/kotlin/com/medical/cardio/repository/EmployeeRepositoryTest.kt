package com.medical.cardio.repository

import com.medical.cardio.entity.EmployeeEntity
import com.medical.cardio.entity.EmployeePermission
import com.medical.cardio.entity.Role
import com.medical.cardio.support.PostgresTestContainer
import org.flywaydb.core.Flyway
import org.hibernate.boot.MetadataSources
import org.hibernate.boot.registry.StandardServiceRegistryBuilder
import org.hibernate.cfg.AvailableSettings
import org.junit.jupiter.api.Test
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmployeeRepositoryTest {
    @Test
    fun `repository saves employees and reads their assigned permissions`() {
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
                    .buildMetadata()
                    .buildSessionFactory()
                    .use { sessionFactory ->
                        sessionFactory.inTransaction { session ->
                            val repository = JpaRepositoryFactory(session)
                                .getRepository(EmployeeRepository::class.java)
                            val login = "doctor@example.invalid"
                            val saved = repository.saveAndFlush(
                                EmployeeEntity(
                                    displayName = "Test Employee",
                                    login = login,
                                    passwordHash = "unused-test-hash",
                                    role = Role.SUPER_ADMIN,
                                ),
                            )
                            val createdAt = assertNotNull(saved.createdAt)
                            assertTrue(saved.id > 0)
                            session.clear()

                            val found = assertNotNull(repository.findByLogin(login))
                            assertEquals(saved.id, found.id)
                            assertEquals("Test Employee", found.displayName)
                            assertEquals(Role.SUPER_ADMIN, found.role)
                            assertEquals(createdAt, found.createdAt)
                            assertTrue(found.permissions.isEmpty())
                            assertNull(repository.findByLogin("missing@example.invalid"))

                            val doctorLogin = "permissions@example.invalid"
                            val initialPermissions = setOf(EmployeePermission.VIEW_MODELS, EmployeePermission.RETRAIN_MODELS)
                            repository.saveAndFlush(
                                EmployeeEntity(
                                    displayName = "Test Doctor",
                                    login = doctorLogin,
                                    passwordHash = "unused-test-hash",
                                    permissions = initialPermissions.toMutableSet(),
                                ),
                            )
                            session.clear()

                            val doctor = assertNotNull(repository.findByLogin(doctorLogin))
                            assertEquals(initialPermissions, doctor.permissions)

                            doctor.permissions.clear()
                            doctor.permissions.add(EmployeePermission.VIEW_PATIENTS)
                            session.flush()
                            session.clear()

                            val updated = assertNotNull(repository.findByLogin(doctorLogin))
                            assertEquals(setOf(EmployeePermission.VIEW_PATIENTS), updated.permissions)
                        }
                    }
            } finally {
                StandardServiceRegistryBuilder.destroy(registry)
            }
        }
    }
}
