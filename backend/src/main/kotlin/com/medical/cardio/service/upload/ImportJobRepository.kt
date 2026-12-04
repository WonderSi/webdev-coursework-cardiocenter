package com.medical.cardio.service.upload

import com.fasterxml.jackson.databind.ObjectMapper
import com.medical.cardio.dto.PatientImportJobResponse
import com.medical.cardio.dto.PatientImportReport
import com.medical.cardio.dto.PatientImportStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

@Repository
internal class ImportJobRepository(private val jdbc: JdbcTemplate, private val json: ObjectMapper) {
    @Transactional
    fun enqueue(job: ImportJob, key: String?): PatientImportJobResponse {
        jdbc.query("SELECT pg_advisory_xact_lock(48321, 1)", RowMapper { _, _ -> })
        if (key != null) {
            val existing = jdbc.query(
                "SELECT * FROM patient_import_jobs WHERE requested_by = ? AND idempotency_key = ?",
                RowMapper { row, _ -> row.toJob() to row.toResponse() }, job.owner, key,
            ).singleOrNull()
            if (existing != null) {
                val original = existing.first
                if (original.hash != job.hash || original.format != job.format || original.encoding != job.encoding) {
                    throw ImportFileException("IMPORT_KEY_CONFLICT", "Этот ключ уже использован для другого файла или параметров.")
                }
                return existing.second
            }
        }
        if (jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM patient_imports WHERE file_sha256 = ?)", Boolean::class.java, job.hash) == true) {
            throw ImportFileException("IMPORT_DUPLICATE", "Этот файл уже импортирован.")
        }
        val pending = jdbc.queryForObject("SELECT count(*) FROM patient_import_jobs WHERE status IN ('QUEUED', 'RUNNING')", Long::class.java)
        if (checkNotNull(pending) >= ImportLimits.QUEUE_SIZE) {
            throw ImportFileException("IMPORT_QUEUE_FULL", "Очередь импорта заполнена. Повторите загрузку позже.")
        }
        jdbc.update(
            """
            INSERT INTO patient_import_jobs
                (id, requested_by, file_name, file_sha256, file_format, csv_encoding, idempotency_key)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            job.id, job.owner, job.name, job.hash, job.format.name, job.encoding.name, key,
        )
        return PatientImportJobResponse(job.id, PatientImportStatus.QUEUED)
    }

    fun get(id: UUID, owner: Long, admin: Boolean): PatientImportJobResponse? = jdbc.query(
        "SELECT * FROM patient_import_jobs WHERE id = ? AND (requested_by = ? OR ?)",
        RowMapper { row, _ -> row.toResponse() }, id, owner, admin,
    ).singleOrNull()

    fun claim(): ImportJob? = jdbc.query(
        """
        WITH candidate AS (
            SELECT id FROM patient_import_jobs
            WHERE attempts < ? AND (
                (status = 'QUEUED' AND available_at <= now()) OR
                (status = 'RUNNING' AND lease_until <= now())
            )
            ORDER BY created_at, id
            LIMIT 1 FOR UPDATE SKIP LOCKED
        )
        UPDATE patient_import_jobs job
        SET status = 'RUNNING', attempts = attempts + 1,
            lease_until = now() + interval '10 minutes', claim_token = ?
        FROM candidate WHERE job.id = candidate.id
        RETURNING job.*
        """.trimIndent(),
        RowMapper { row, _ -> row.toJob() }, ImportLimits.ATTEMPTS, UUID.randomUUID(),
    ).singleOrNull()

    fun lockClaim(job: ImportJob): Boolean = jdbc.query(
        """
        SELECT id FROM patient_import_jobs
        WHERE id = ? AND claim_token = ? AND status = 'RUNNING' AND lease_until > now()
        FOR UPDATE
        """.trimIndent(),
        RowMapper { row, _ -> row.getObject("id", UUID::class.java) }, job.id, job.claimToken,
    ).isNotEmpty()

    fun finish(job: ImportJob, report: PatientImportReport, importId: Long? = null): Boolean = jdbc.update(
        """
        UPDATE patient_import_jobs
        SET status = ?, report = ?::jsonb, import_id = ?, finished_at = now(), lease_until = NULL, claim_token = NULL
        WHERE id = ? AND status = 'RUNNING' AND claim_token = ?
        """.trimIndent(),
        if (importId == null) "FAILED" else "SUCCEEDED", json.writeValueAsString(report), importId, job.id, job.claimToken,
    ) == 1

    fun retry(job: ImportJob) {
        jdbc.update(
            """
            UPDATE patient_import_jobs
            SET status = 'QUEUED', available_at = now() + interval '30 seconds', lease_until = NULL, claim_token = NULL
            WHERE id = ? AND status = 'RUNNING' AND claim_token = ?
            """.trimIndent(), job.id, job.claimToken,
        )
    }

    fun expireExhausted(report: PatientImportReport) {
        jdbc.update(
            """
            UPDATE patient_import_jobs SET status = 'FAILED', finished_at = now(), report = ?::jsonb,
                lease_until = NULL, claim_token = NULL
            WHERE status = 'RUNNING' AND lease_until <= now() AND attempts >= ?
            """.trimIndent(), json.writeValueAsString(report), ImportLimits.ATTEMPTS,
        )
    }

    fun isActive(id: UUID): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM patient_import_jobs WHERE id = ? AND status IN ('QUEUED', 'RUNNING'))",
        Boolean::class.java, id,
    ) == true

    private fun ResultSet.toResponse() = PatientImportJobResponse(
        jobId = getObject("id", UUID::class.java),
        status = PatientImportStatus.valueOf(getString("status")),
        importId = getObject("import_id", java.lang.Long::class.java)?.toLong(),
        report = getString("report")?.let { json.readValue(it, PatientImportReport::class.java) },
    )

    private fun ResultSet.toJob() = ImportJob(
        getObject("id", UUID::class.java), getLong("requested_by"), getString("file_name"), getString("file_sha256"),
        ImportFormat.valueOf(getString("file_format")), ImportEncoding.valueOf(getString("csv_encoding")),
        getObject("claim_token", UUID::class.java), getInt("attempts"),
    )
}

internal data class ImportJob(
    val id: UUID,
    val owner: Long,
    val name: String,
    val hash: String,
    val format: ImportFormat,
    val encoding: ImportEncoding,
    val claimToken: UUID? = null,
    val attempts: Int = 0,
)
