package com.medical.cardio.repository

import com.medical.cardio.support.PostgresTestContainer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.SQLException
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DatabaseSchemaV2MigrationTest {
    @Test
    fun `schema upgrade keeps existing examinations active and enforces data constraints`() {
        PostgresTestContainer().use { postgres ->
            val jdbc = JdbcTemplate(postgres.dataSource)
            val initial = Flyway.configure()
                .dataSource(postgres.dataSource)
                .locations("classpath:db/migration")
                .target("2")
                .load()
            assertEquals(2, initial.migrate().migrationsExecuted)
            jdbc.update("INSERT INTO employees (display_name, login, password_hash) VALUES ('Doctor', 'fixture', 'unused')")
            val flyway = Flyway.configure().dataSource(postgres.dataSource).load()
            assertEquals(
                16L,
                jdbc.queryForObject(
                    """
                    SELECT count(*) FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                        AND table_name <> 'flyway_schema_history'
                    """.trimIndent(),
                    Long::class.java,
                ),
            )

            jdbc.update(
                """
                INSERT INTO patient_imports (imported_by, file_name, template_version, file_sha256)
                VALUES (1, 'first.csv', 1, repeat('a', 64)), (1, 'second.csv', 1, repeat('b', 64))
                """.trimIndent(),
            )
            jdbc.update(
                """
                INSERT INTO patients (patient_code, import_id, file_patient_key, created_by)
                VALUES ('P-001', 1, 'A', 1), ('P-002', 2, 'A', 1)
                """.trimIndent(),
            )
            val insertExamination = """
                INSERT INTO examinations (patient_id, import_id, file_row, observed_from, observed_to, recorded_by)
                VALUES (?, ?, ?, DATE '2020-01-10', DATE '2020-01-10', 1)
            """.trimIndent()
            assertEquals(1, jdbc.update(insertExamination, 1L, 1L, 2))
            assertEquals(1, jdbc.update(insertExamination, 1L, null, null))
            assertEquals(1, flyway.migrate().migrationsExecuted)
            assertEquals("3", flyway.info().current().version.toString())
            flyway.validate()
            assertEquals(0, flyway.migrate().migrationsExecuted)
            assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM active_examinations", Long::class.javaObjectType))
            assertEquals(0L, jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' AND column_name LIKE 'duplicate_of_%'",
                Long::class.javaObjectType,
            ))

            val wrongImport = assertFailsWith<DataIntegrityViolationException> {
                jdbc.update(insertExamination, 1L, 2L, 2)
            }
            assertEquals("23503", (wrongImport.mostSpecificCause as SQLException).sqlState)

            val invalidWeight = assertFailsWith<DataIntegrityViolationException> {
                jdbc.update("UPDATE examinations SET weight_kg = 'NaN'::NUMERIC WHERE file_row = 2")
            }
            assertEquals("23514", (invalidWeight.mostSpecificCause as SQLException).sqlState)

            val invalidRun = assertFailsWith<DataIntegrityViolationException> {
                jdbc.update(
                    """
                    INSERT INTO training_runs (id, requested_by, requested_at, status, finished_at)
                    VALUES (?, 1, TIMESTAMPTZ '2026-01-02 10:00+00', 'CANCELLED', TIMESTAMPTZ '2026-01-02 09:59+00')
                    """.trimIndent(),
                    UUID.randomUUID(),
                )
            }
            assertEquals("23514", (invalidRun.mostSpecificCause as SQLException).sqlState)
        }
    }
}
